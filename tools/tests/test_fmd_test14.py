"""Future Magic Deck Test 14: audit fixes in the guest scripts (A07-A10) and the Box64 fallback review."""
import importlib.machinery
import importlib.util
import os
import shutil
import signal
import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest import mock

BIN = Path(__file__).resolve().parents[1] / "linuxfs/overlay/usr/local/bin"


def load(name, alias):
    loader = importlib.machinery.SourceFileLoader(alias, str(BIN / name))
    spec = importlib.util.spec_from_loader(loader.name, loader)
    module = importlib.util.module_from_spec(spec)
    loader.exec_module(module)
    return module


fex = load("droiddeck-fex", "fmd_fex_t14")
compat = load("droiddeck-steam-compat", "fmd_steam_compat_t14")


class StopIsNotACrashTest(unittest.TestCase):
    def test_stop_signals_are_not_early_failures(self):
        for sig in (signal.SIGTERM, signal.SIGINT, signal.SIGHUP, signal.SIGKILL):
            self.assertFalse(fex.is_early_failure(-int(sig), True), sig)
            self.assertFalse(fex.is_early_failure(128 + int(sig), True), sig)
        self.assertTrue(fex.is_early_failure(-int(signal.SIGSEGV), True))
        self.assertTrue(fex.is_early_failure(1, True))
        self.assertFalse(fex.is_early_failure(1, False))
        self.assertFalse(fex.is_early_failure(0, True))

    def test_a_forwarded_stop_is_not_early(self):
        proc = subprocess.Popen(["sleep", "30"])
        self.addCleanup(lambda: proc.poll() is None and proc.kill())
        handler = {}

        def fake_signal(sig, fn):
            handler.setdefault(sig, fn)
            return signal.SIG_DFL

        with mock.patch.object(fex.signal, "signal", side_effect=fake_signal):
            with mock.patch.object(fex, "wait_early", side_effect=lambda p, s: (handler[signal.SIGTERM](signal.SIGTERM, None), (p.wait(), True))[1]):
                code, early = fex.watch_emu(proc, 5)
        self.assertEqual(code, -signal.SIGTERM)
        self.assertFalse(early)


class Box64MissingTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        patcher = mock.patch.object(fex, "EMU_MEMORY", os.path.join(tmp.name, "emu-choice.json"))
        patcher.start()
        self.addCleanup(patcher.stop)

    def test_remembered_box64_without_box64_goes_back_to_fex(self):
        fex.remember_emu("220", fex.EMU_BOX64, "fex-early-crash")
        env = {"SteamAppId": "220"}
        with mock.patch.object(fex, "ensure_box64", return_value=None), \
                mock.patch.object(fex, "resolve", return_value="/game/x.exe"), \
                mock.patch.object(fex, "needs_fex", return_value=True), \
                mock.patch.object(fex, "prepare", return_value=None), \
                mock.patch.object(fex, "say"):
            self.assertEqual(fex.launch(["/game/x.exe"], env, "on"), 126)
        self.assertEqual(fex.remembered_emu("220"), fex.EMU_FEX)


class RootfsPruneLocalesTest(unittest.TestCase):
    def tree(self, *paths):
        root = Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, root, True)
        for p in paths:
            f = root / p
            f.parent.mkdir(parents=True, exist_ok=True)
            f.write_text("x")
        return root

    def run_prune(self, root, *extra):
        subprocess.run(["sh", str(BIN / "droiddeck-rootfs-prune"), "--root", str(root), *extra], check=True)

    def test_archive_and_localedef_sources_stay(self):
        root = self.tree("usr/lib/locale/locale-archive", "usr/lib/locale/fr_FR.utf8/LC_CTYPE",
                         "usr/share/i18n/locales/i18n", "usr/share/i18n/locales/translit_combining",
                         "usr/share/i18n/locales/iso14651_t1_common", "usr/share/i18n/locales/en_GB",
                         "usr/share/i18n/locales/ar_SA", "usr/share/i18n/locales/fr_FR")
        self.run_prune(root)
        self.assertTrue((root / "usr/lib/locale/locale-archive").exists())
        self.assertFalse((root / "usr/lib/locale/fr_FR.utf8").exists())
        for kept in ("i18n", "translit_combining", "iso14651_t1_common", "en_GB", "ar_SA"):
            self.assertTrue((root / "usr/share/i18n/locales" / kept).exists(), kept)
        self.assertFalse((root / "usr/share/i18n/locales/fr_FR").exists())

    def test_archive_goes_when_both_locales_are_compiled(self):
        root = self.tree("usr/lib/locale/locale-archive", "usr/lib/locale/en_US.utf8/LC_CTYPE", "usr/lib/locale/ar_AE.utf8/LC_CTYPE")
        self.run_prune(root)
        self.assertFalse((root / "usr/lib/locale/locale-archive").exists())
        self.assertTrue((root / "usr/lib/locale/en_US.utf8/LC_CTYPE").exists())

    def test_links_inside_removed_folders_are_not_followed(self):
        outside = Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, outside, True)
        (outside / "keep.txt").write_text("x")
        root = self.tree("usr/share/doc/pkg/README")
        os.symlink(outside, root / "usr/share/doc/pkg/link")
        self.run_prune(root)
        self.assertTrue((outside / "keep.txt").exists())
        self.assertFalse((root / "usr/share/doc/pkg").exists())


class Box64InstallTest(unittest.TestCase):
    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.tmp, True)
        (self.tmp / "src").mkdir()
        (self.tmp / "src/box64").write_text("#!/bin/sh\n")
        self.pack = self.tmp / "box64.tar"
        subprocess.run(["tar", "-C", str(self.tmp / "src"), "-cf", str(self.pack), "box64"], check=True)
        self.env = dict(os.environ, HOME=str(self.tmp), DROIDDECK_BOX64_PACK=str(self.pack),
                        DROIDDECK_BOX64_HOME=str(self.tmp / "dest"), PATH="/usr/bin:/bin")

    def run_install(self, **extra):
        return subprocess.run(["sh", str(BIN / "droiddeck-box64-install")], env=dict(self.env, **extra),
                              capture_output=True, text=True)

    def test_a_wrong_checksum_installs_nothing(self):
        out = self.run_install(DROIDDECK_BOX64_SHA256="0" * 64)
        self.assertNotEqual(out.returncode, 0)
        self.assertFalse((self.tmp / "dest/box64").exists())

    def test_a_matching_checksum_installs_without_leftovers(self):
        import hashlib
        digest = hashlib.sha256(self.pack.read_bytes()).hexdigest()
        out = self.run_install(DROIDDECK_BOX64_SHA256=digest)
        self.assertEqual(out.returncode, 0, out.stderr)
        self.assertTrue(os.access(self.tmp / "dest/box64", os.X_OK))
        self.assertFalse((self.tmp / "dest/.box64.partial").exists())


class SteamUiA11yTest(unittest.TestCase):
    def test_rescans_are_coalesced_and_chimes_limited(self):
        js = compat.A11Y_JS
        self.assertIn("new MutationObserver(queueTick)", js)
        self.assertIn("RESCAN_MS = 150", js)
        self.assertIn("TOAST_GAP_MS = 1500", js)
        self.assertEqual(js.count("new (window.AudioContext"), 1)
        self.assertIn("tick(true)", js)

    @unittest.skipUnless(shutil.which("node"), "node not installed")
    def test_script_parses(self):
        src = Path(tempfile.mkdtemp()) / "a11y.js"
        self.addCleanup(shutil.rmtree, src.parent, True)
        src.write_text("const f = () => " + compat.A11Y_JS.strip() + ";\n")
        out = subprocess.run(["node", "--check", str(src)], capture_output=True, text=True)
        self.assertEqual(out.returncode, 0, out.stderr)


if __name__ == "__main__":
    unittest.main()

"""Future Magic Deck Test 11: Box64 fallback choice in droiddeck-fex and the rootfs prune script."""
import importlib.machinery
import importlib.util
import os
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


fex = load("droiddeck-fex", "fmd_fex_t11")


class EmuChoiceTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        patcher = mock.patch.object(fex, "EMU_MEMORY", os.path.join(tmp.name, "emu-choice.json"))
        patcher.start()
        self.addCleanup(patcher.stop)

    def test_fex_is_primary(self):
        self.assertEqual(fex.choose_emu({"SteamAppId": "220"}), ("fex", "auto"))

    def test_pinned_choice_wins(self):
        self.assertEqual(fex.choose_emu({"DROIDDECK_EMU": "Box64"}), ("box64", "box64"))
        self.assertEqual(fex.choose_emu({"DROIDDECK_EMU": "qemu"}), ("fex", "auto"))

    def test_fallback_is_remembered_per_game(self):
        fex.remember_emu("220", "box64", "fex-early-crash")
        self.assertEqual(fex.choose_emu({"SteamAppId": "220"}), ("box64", "auto"))
        self.assertEqual(fex.choose_emu({"SteamAppId": "440"}), ("fex", "auto"))
        fex.remember_emu("220", "box64", "again", announced=True)
        fex.remember_emu("220", "box64", "again")
        self.assertTrue(fex.load_emu_memory()["apps"]["220"]["announced"])

    def test_early_failure(self):
        self.assertFalse(fex.is_early_failure(1, False))
        self.assertTrue(fex.is_early_failure(None, True))
        self.assertTrue(fex.is_early_failure(-11, True))
        self.assertFalse(fex.is_early_failure(0, True))

    def test_bad_app_ids_are_ignored(self):
        self.assertIsNone(fex.emu_app_id({"SteamAppId": "0", "SteamGameId": "abc"}))
        self.assertEqual(fex.emu_app_id({"SteamGameId": "570"}), "570")

    def test_announcement_is_arabic_for_arabic(self):
        self.assertNotEqual(fex.fallback_announcement("ar_AE.UTF-8"), fex.fallback_announcement("en_US.UTF-8"))


class RootfsPruneScriptTest(unittest.TestCase):
    def test_prunes_once_and_keeps_speech(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            for rel in ("usr/share/locale/fr/LC_MESSAGES/a.mo", "usr/share/locale/ar/LC_MESSAGES/a.mo",
                        "usr/share/doc/x/README", "usr/share/orca/x.py", "usr/share/fonts/a.ttf"):
                (root / rel).parent.mkdir(parents=True, exist_ok=True)
                (root / rel).write_text("x")
            subprocess.run(["sh", str(BIN / "droiddeck-rootfs-prune"), "--root", tmp], check=True, capture_output=True)
            self.assertFalse((root / "usr/share/locale/fr").exists())
            self.assertTrue((root / "usr/share/locale/ar/LC_MESSAGES/a.mo").is_file())
            self.assertTrue((root / "usr/share/orca/x.py").is_file())
            self.assertTrue((root / "usr/share/fonts/a.ttf").is_file())
            self.assertEqual((root / "usr/share/droiddeck/prune-version").read_text().strip(), "1")

    def test_version_flag(self):
        out = subprocess.run(["sh", str(BIN / "droiddeck-rootfs-prune"), "--version"], capture_output=True, text=True)
        self.assertEqual(out.stdout.strip(), "1")


if __name__ == "__main__":
    unittest.main()

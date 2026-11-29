"""Future Magic Deck Test 15: Gaming Mode polish (reader gate, spoken notes, restart-loop guard)."""
import importlib.machinery
import importlib.util
import os
import subprocess
import tempfile
import time
import unittest
from pathlib import Path

TOOLS = Path(__file__).resolve().parents[1]
LOCAL_BIN = TOOLS / "linuxfs/overlay/usr/local/bin"
NOTE = LOCAL_BIN / "droiddeck-unsupported-note"
SESSION = (LOCAL_BIN / "droiddeck-session").read_text()
READER = LOCAL_BIN / "droiddeck-screenreader"
REPO = TOOLS.parent
STRINGS_EN = (REPO / "app/src/main/res/values/strings.xml").read_text(encoding="utf-8")
STRINGS_AR = (REPO / "app/src/main/res/values-ar/strings.xml").read_text(encoding="utf-8")


def helpers():
    start = SESSION.index("dd_gaming_restart_log()")
    end = SESSION.index("\n}\n", SESSION.index("dd_gaming_restarts()")) + 3
    return SESSION[start:end]


class UnsupportedNoteTest(unittest.TestCase):
    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp())
        self.bin = self.tmp / "bin"
        self.bin.mkdir()
        self.log = self.tmp / "gdbus.log"
        gdbus = self.bin / "gdbus"
        gdbus.write_text('#!/bin/sh\nprintf "%s\\n" "$*" >> "$GDBUS_LOG"\nsleep "${GDBUS_SLEEP:-0}"\n')
        gdbus.chmod(0o755)
        self.run_dir = self.tmp / "run"
        self.run_dir.mkdir()

    def note(self, feature, **env):
        full = dict(os.environ, PATH="%s:/usr/bin:/bin" % self.bin, GDBUS_LOG=str(self.log),
                    XDG_RUNTIME_DIR=str(self.run_dir), LANG="C.UTF-8")
        full.pop("LANGUAGE", None)
        full.pop("DD_STEAM_LANGUAGE", None)
        full.update(env)
        start = time.monotonic()
        result = subprocess.run(["sh", str(NOTE), feature], env=full, capture_output=True, text=True)
        self.assertEqual(result.returncode, 0)
        return time.monotonic() - start

    def spoken(self):
        for _ in range(50):
            if self.log.exists():
                break
            time.sleep(0.05)
        return self.log.read_text(encoding="utf-8") if self.log.exists() else ""

    def test_arabic_from_the_steam_language_in_a_steam_session(self):
        # Steam sessions run with LANG=C.UTF-8; the app language arrives as DD_STEAM_LANGUAGE.
        self.note("bios-update", DD_STEAM_LANGUAGE="arabic")
        text = self.spoken()
        self.assertIn("بايوس", text)
        self.assertIn("--timeout 2", text)

    def test_english_names_the_feature(self):
        self.note("fan-power", DD_STEAM_LANGUAGE="english")
        self.assertIn("fan or power limit", self.spoken())

    def test_each_feature_speaks_once(self):
        self.note("dock-update")
        self.note("dock-update")
        self.note("os-update")
        lines = [line for line in self.spoken().splitlines() if line]
        time.sleep(0.2)
        lines = [line for line in self.log.read_text(encoding="utf-8").splitlines() if line]
        self.assertEqual(len(lines), 2)

    def test_a_paused_reader_does_not_hold_steam(self):
        took = self.note("os-update", GDBUS_SLEEP="5")
        self.assertLess(took, 2.0)

    def test_odd_feature_names_are_not_used_as_paths(self):
        self.note("../../etc")
        self.assertTrue((self.run_dir / "droiddeck-unsupported/feature").exists())
        self.assertFalse((self.tmp / "etc").exists())


class RestartGuardTest(unittest.TestCase):
    def run_helpers(self, home, script, **env):
        full = dict(os.environ, HOME=home, PATH="/usr/bin:/bin")
        full.update(env)
        return subprocess.run(["bash", "-c", helpers() + "\n" + script], env=full,
                              capture_output=True, text=True, check=True).stdout.strip()

    def test_the_restart_log_stays_small(self):
        with tempfile.TemporaryDirectory() as home:
            out = self.run_helpers(home, "for i in $(seq 1 25); do dd_note_gaming_restart; done; "
                                         "wc -l < \"$(dd_gaming_restart_log)\"; dd_gaming_restarts",
                                   DD_STEAM_GAMING_MODE="1")
            lines, count = out.split()
            self.assertLessEqual(int(lines), 10)
            self.assertGreaterEqual(int(count), 3)

    def test_turning_gaming_mode_off_clears_the_steamos_environment(self):
        with tempfile.TemporaryDirectory() as home:
            out = self.run_helpers(home, "export STEAM_ENABLE_VOLUME_HANDLER=1 SRT_URLOPEN_PREFER_STEAM=1; "
                                         "dd_gaming_mode_off; echo \"$DD_STEAM_GAMING_MODE:${STEAM_ENABLE_VOLUME_HANDLER:-unset}:"
                                         "${SRT_URLOPEN_PREFER_STEAM:-unset}\"; dd_note_gaming_restart; "
                                         "[ -f \"$(dd_gaming_restart_log)\" ] && echo logged || echo quiet",
                                   DD_STEAM_GAMING_MODE="1")
            self.assertEqual(out.splitlines(), ["0:unset:unset", "quiet"])

    def test_both_guard_paths_turn_it_off(self):
        self.assertEqual(SESSION.count("\n            dd_gaming_mode_off\n"), 1)
        reboot = SESSION[SESSION.index('if [ -e "$STEAMOS_STEAM_REBOOT_SENTINEL" ]'):]
        reboot = reboot[:reboot.index("continue")]
        self.assertIn("dd_gaming_mode_off", reboot)

    def test_settings_text_matches_what_is_stubbed(self):
        self.assertNotIn("speaker settings", STRINGS_EN)
        self.assertNotIn("والسماعات، وستيم", STRINGS_AR)
        self.assertIn("3 times in 2 minutes", STRINGS_EN)


def load_reader():
    try:
        import gi  # noqa: F401
        gi.require_version("Gio", "2.0")
    except (ImportError, ValueError):
        return None
    loader = importlib.machinery.SourceFileLoader("fmd_reader_t15", str(READER))
    spec = importlib.util.spec_from_loader(loader.name, loader)
    module = importlib.util.module_from_spec(spec)
    loader.exec_module(module)
    return module


READER_MODULE = load_reader()


@unittest.skipUnless(READER_MODULE, "needs PyGObject")
class ReaderGateTest(unittest.TestCase):
    def gate(self, props):
        tmp = Path(tempfile.mkdtemp())
        xprop = tmp / "xprop"
        body = "".join('echo \'%s(CARDINAL) = %s\'\n' % (k, v) for k, v in props.items())
        for name in ("STEAM_INPUT_FOCUS", "STEAM_OVERLAY_FOCUSED", "STEAM_OVERLAY"):
            if name not in props:
                body += "echo '%s:  not found.'\n" % name
        xprop.write_text("#!/bin/sh\n" + body)
        xprop.chmod(0o755)
        service = READER_MODULE.Service.__new__(READER_MODULE.Service)
        old = dict(os.environ)
        os.environ.update(FMD_SR_XPROP=str(xprop), DISPLAY=":9")
        try:
            return service.reading_allowed()
        finally:
            os.environ.clear()
            os.environ.update(old)

    def test_big_picture_is_read(self):
        self.assertTrue(self.gate({"GAMESCOPE_FOCUSED_APP": "769", "GAMESCOPE_FOCUSED_APP_GFX": "769"}))

    def test_quick_access_over_a_game_is_read(self):
        # Steam takes input focus for its overlay; the game stays the base (GFX) app.
        self.assertTrue(self.gate({"GAMESCOPE_FOCUSED_APP": "769", "GAMESCOPE_FOCUSED_APP_GFX": "1245620"}))

    def test_a_focused_game_is_quiet(self):
        self.assertFalse(self.gate({"GAMESCOPE_FOCUSED_APP": "1245620", "GAMESCOPE_FOCUSED_APP_GFX": "1245620"}))

    def test_no_focused_app_reads(self):
        self.assertTrue(self.gate({}))


if __name__ == "__main__":
    unittest.main()

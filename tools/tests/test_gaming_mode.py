"""Future Magic Deck Test 14: optional Steam Gaming Mode, SteamOS helper stubs, desktop reader and Return icon."""
import os
import re
import subprocess
import tempfile
import time
import unittest
from pathlib import Path

TOOLS = Path(__file__).resolve().parents[1]
LOCAL_BIN = TOOLS / "linuxfs/overlay/usr/local/bin"
USR_BIN = TOOLS / "linuxfs/overlay/usr/bin"
SESSION = (LOCAL_BIN / "droiddeck-session").read_text()
DESKTOP = (TOOLS / "linuxfs/desktop/droiddeck-desktop").read_text()


def helpers():
    start = SESSION.index("dd_gaming_restart_log()")
    end = SESSION.index("\n}\n", SESSION.index("dd_gaming_restarts()")) + 3
    return SESSION[start:end]


class SessionBlockTest(unittest.TestCase):
    def test_gaming_mode_is_opt_in(self):
        block = SESSION[SESSION.index("optional Steam Gaming Mode (app setting"):SESSION.index("Gaming Mode Tensor tuning")]
        self.assertIn('if [ "${DD_STEAM_GAMING_MODE:-0}" = 1 ]; then', block)
        self.assertIn("_dd_ui+=(-steampal)", block)
        self.assertEqual(SESSION.count("_dd_ui+=(-steampal)"), 1)

    def test_tensor_tuning_needs_both_switches(self):
        start = SESSION.index('if [ "${DD_STEAM_GAMING_TENSOR:-0}" = 1 ]')
        self.assertLess(SESSION.index('if [ "${DD_STEAM_GAMING_MODE:-0}" = 1 ]'), start)
        block = SESSION[start:start + 600]
        self.assertIn("STEAM_GAMESCOPE_HDR_SUPPORTED=0", block)
        self.assertIn("-cef-disable-gpu-compositing", block)

    def run_helpers(self, home, script):
        return subprocess.run(["bash", "-c", helpers() + "\n" + script], env=dict(os.environ, HOME=home),
                              capture_output=True, text=True, check=True).stdout.strip()

    def test_restart_guard_counts_recent_restarts_only(self):
        with tempfile.TemporaryDirectory() as home:
            self.assertEqual(self.run_helpers(home, "dd_gaming_restarts"), "0")
            self.assertEqual(self.run_helpers(home, "dd_note_gaming_restart; dd_gaming_restarts"), "0")  # mode off: not noted
            out = self.run_helpers(home, "export DD_STEAM_GAMING_MODE=1; dd_note_gaming_restart; dd_note_gaming_restart; dd_gaming_restarts")
            self.assertEqual(out, "2")
            log = Path(home) / ".cache/droiddeck/gaming-restarts"
            now = int(time.time())
            log.write_text("%d\n%d\n%d\nnot-a-number\n%d\n" % (now - 500, now - 10, now - 5, now + 9999))
            self.assertEqual(self.run_helpers(home, "dd_gaming_restarts"), "2")

    def test_restart_loop_drops_gaming_mode(self):
        block = SESSION[SESSION.index("dd_note_gaming_restart\n"):]
        block = block[:block.index("continue")]
        self.assertIn('[ "$_a" = -steampal ] || _dd_keep+=("$_a")', block)

    def test_scripts_parse(self):
        subprocess.run(["bash", "-n", str(LOCAL_BIN / "droiddeck-session")], check=True)
        subprocess.run(["bash", "-n", str(TOOLS / "linuxfs/desktop/droiddeck-desktop")], check=True)
        for name in ("droiddeck-desktop-reader", "droiddeck-unsupported-note"):
            subprocess.run(["sh", "-n", str(LOCAL_BIN / name)], check=True)


class StubsTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.calls = Path(self.tmp.name) / "calls"
        fake = Path(self.tmp.name) / "note"
        fake.write_text("#!/bin/sh\necho \"$1\" >> %s\n" % self.calls)
        fake.chmod(0o755)
        self.fake = fake

    def run_stub(self, name, *args, gaming=True):
        text = (USR_BIN / name).read_text().replace("/usr/local/bin/droiddeck-unsupported-note", str(self.fake))
        env = dict(os.environ, DD_STEAM_GAMING_MODE="1" if gaming else "0")
        return subprocess.run(["sh", "-c", text, name, *args], env=env).returncode

    def noted(self):
        return self.calls.read_text().split() if self.calls.exists() else []

    def test_checks_are_silent(self):
        self.assertEqual(self.run_stub("steamos-update", "check"), 7)
        self.assertEqual(self.run_stub("steamos-update", "--supports-duplicate-detection"), 0)
        self.assertEqual(self.run_stub("jupiter-biosupdate", "--check-only"), 0)
        self.assertEqual(self.run_stub("steamos-polkit-helpers/jupiter-dock-updater", "--check"), 7)
        self.assertEqual(self.noted(), [])

    def test_applies_say_so_in_gaming_mode_only(self):
        self.assertEqual(self.run_stub("steamos-update"), 7)
        self.assertEqual(self.run_stub("jupiter-biosupdate"), 0)
        self.assertEqual(self.run_stub("steamos-polkit-helpers/jupiter-dock-updater"), 0)
        self.assertEqual(self.run_stub("steamos-polkit-helpers/steamos-priv-write", "/sys/class/hwmon/hwmon5/fan1_target"), 0)
        self.assertEqual(self.run_stub("steamos-polkit-helpers/steamos-priv-write", "/sys/class/backlight/x/brightness"), 0)
        self.assertEqual(self.noted(), ["os-update", "bios-update", "dock-update", "fan-power"])
        self.run_stub("steamos-update", gaming=False)
        self.assertEqual(len(self.noted()), 4)

    def test_note_speaks_once_per_feature(self):
        run = Path(self.tmp.name) / "run"
        run.mkdir()
        env = dict(os.environ, XDG_RUNTIME_DIR=str(run), PATH="/usr/bin:/bin")
        for _ in range(3):
            out = subprocess.run(["sh", str(LOCAL_BIN / "droiddeck-unsupported-note"), "bios-update"], env=env,
                                 capture_output=True, text=True)
            self.assertEqual(out.returncode, 0)
        self.assertTrue((run / "droiddeck-unsupported/bios-update").exists())
        subprocess.run(["sh", str(LOCAL_BIN / "droiddeck-unsupported-note"), "../../etc"], env=env, capture_output=True)
        self.assertTrue((run / "droiddeck-unsupported/feature").exists())


class DesktopTest(unittest.TestCase):
    def test_reader_needs_a_session_bus(self):
        env = {k: v for k, v in os.environ.items() if k != "DBUS_SESSION_BUS_ADDRESS"}
        out = subprocess.run(["sh", str(LOCAL_BIN / "droiddeck-desktop-reader")], env=env, capture_output=True, text=True)
        self.assertEqual(out.returncode, 0)
        self.assertIn("no session bus", out.stderr)

    def test_reader_runs_the_screen_reader_service(self):
        with tempfile.TemporaryDirectory() as tmp:
            fake = Path(tmp) / "reader"
            fake.write_text("#!/bin/sh\necho \"desktop=$FMD_SR_DESKTOP\"\n")
            fake.chmod(0o755)
            env = dict(os.environ, DBUS_SESSION_BUS_ADDRESS="unix:path=/nowhere", FMD_DESKTOP_READER=str(fake))
            out = subprocess.run(["sh", str(LOCAL_BIN / "droiddeck-desktop-reader")], env=env, capture_output=True, text=True)
            self.assertEqual(out.stdout.strip(), "desktop=1")

    def test_desktop_autostarts_the_reader(self):
        self.assertIn("droiddeck-desktop-reader.desktop", DESKTOP)
        self.assertLess(DESKTOP.index("droiddeck-desktop-reader.desktop"), DESKTOP.index("startplasma-wayland"))

    def test_return_icon_has_an_arabic_name(self):
        for path in (TOOLS / "desktop-kde/overlay/usr/share/applications/droiddeck-return-gaming.desktop",
                     TOOLS / "ubuntu/overlay-desktop/usr/share/applications/droiddeck-return-gaming.desktop"):
            text = path.read_text()
            self.assertRegex(text, re.compile(r"^Name\[ar\]=.+$", re.M))
            self.assertIn("org.kde.Shutdown.logout", text)

    def test_new_scripts_are_shipped(self):
        files = (TOOLS.parent / "app/src/main/java/com/droiddeck/launcher/session/SessionFiles.kt").read_text()
        for name in ("droiddeck-desktop-reader", "droiddeck-unsupported-note"):
            self.assertIn('"usr/local/bin/%s" to "usr/local/bin/%s"' % (name, name), files)
            self.assertTrue(os.access(LOCAL_BIN / name, os.X_OK))


if __name__ == "__main__":
    unittest.main()

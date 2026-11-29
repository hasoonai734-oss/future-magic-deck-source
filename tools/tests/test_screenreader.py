"""Future Magic Deck: droiddeck-screenreader against a private session bus, with a fake Orca."""
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import time
import unittest

try:
    import gi
    gi.require_version("Gio", "2.0")
    from gi.repository import Gio, GLib
except ImportError:
    Gio = GLib = None

SCRIPT = Path(__file__).resolve().parents[1] / "linuxfs/overlay/usr/local/bin/droiddeck-screenreader"
NAME = "com.steampowered.SteamOSManager1"
PATH = "/com/steampowered/SteamOSManager1"
SR0 = NAME + ".ScreenReader0"
SR1 = NAME + ".ScreenReader1"

FAKE_ORCA = """#!/bin/sh
trap 'echo reload >> "$LOG"' USR1
trap 'echo hush >> "$LOG"' USR2
trap 'echo stop >> "$LOG"; exit 0' TERM
echo "start $*" >> "$LOG"
while :; do sleep 0.1; done
"""


@unittest.skipUnless(Gio and shutil.which("dbus-daemon"), "needs PyGObject and dbus-daemon")
class ScreenReaderServiceTest(unittest.TestCase):
    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp())
        self.home = self.tmp / "home"
        self.home.mkdir()
        self.log = self.tmp / "orca.log"
        orca = self.tmp / "orca"
        orca.write_text(FAKE_ORCA)
        orca.chmod(0o755)
        # Test 21: "stop talking" is a speech-dispatcher cancel (spd-say -C), not SIGUSR2 to Orca.
        spdsay = self.tmp / "spd-say"
        spdsay.write_text('#!/bin/sh\necho "hush $*" >> "$LOG"\n')
        spdsay.chmod(0o755)
        self.bus = subprocess.Popen(["dbus-daemon", "--session", "--nofork", "--print-address"],
                                    stdout=subprocess.PIPE, text=True)
        address = self.bus.stdout.readline().strip()
        env = dict(os.environ, DBUS_SESSION_BUS_ADDRESS=address, FMD_SR_HOME=str(self.home),
                   FMD_SR_ORCA=str(orca), FMD_SR_SPEECHD="/bin/true", FMD_SR_SPDSAY=str(spdsay), LOG=str(self.log),
                   XDG_DATA_HOME=str(self.home / ".local/share"), XDG_CONFIG_HOME=str(self.home / ".config"),
                   PATH="/usr/bin:/bin")
        self.service = subprocess.Popen([sys.executable, str(SCRIPT)], env=env, stderr=subprocess.DEVNULL)
        self.conn = Gio.DBusConnection.new_for_address_sync(
            address, Gio.DBusConnectionFlags.AUTHENTICATION_CLIENT | Gio.DBusConnectionFlags.MESSAGE_BUS_CONNECTION, None, None)
        for _ in range(100):
            if self.owner():
                break
            time.sleep(0.05)
        self.assertTrue(self.owner(), "service did not own its name")

    def tearDown(self):
        self.service.terminate()
        self.service.wait(5)
        self.bus.terminate()
        self.bus.wait(5)
        self.bus.stdout.close()
        shutil.rmtree(self.tmp, ignore_errors=True)

    def owner(self):
        try:
            self.conn.call_sync("org.freedesktop.DBus", "/org/freedesktop/DBus", "org.freedesktop.DBus", "GetNameOwner",
                                GLib.Variant("(s)", (NAME,)), None, Gio.DBusCallFlags.NONE, 500, None)
            return True
        except GLib.Error:
            return False

    def call(self, iface, method, args=None, signature=None):
        return self.conn.call_sync(NAME, PATH, iface, method, args, None, Gio.DBusCallFlags.NONE, 3000, None).unpack()

    def get(self, iface, prop):
        return self.call("org.freedesktop.DBus.Properties", "Get", GLib.Variant("(ss)", (iface, prop)))[0]

    def set(self, iface, prop, value):
        return self.call("org.freedesktop.DBus.Properties", "Set", GLib.Variant("(ssv)", (iface, prop, value)))

    def wait_for(self, predicate, timeout=4.0):
        end = time.time() + timeout
        while time.time() < end:
            if predicate():
                return True
            time.sleep(0.05)
        return False

    def orca_log(self):
        return self.log.read_text().split("\n") if self.log.exists() else []

    def test_exposes_steamos_manager_interfaces_with_defaults(self):
        props = self.call("org.freedesktop.DBus.Properties", "GetAll", GLib.Variant("(s)", (SR0,)))[0]
        self.assertEqual(props["Enabled"], False)
        self.assertEqual(props["Rate"], 50.0)
        self.assertEqual(props["Pitch"], 5.0)
        self.assertEqual(props["Volume"], 10.0)
        self.assertEqual(props["Mode"], 0)
        self.assertIn("ar", props["VoiceLocales"])
        self.assertEqual(self.get(SR1, "Mode"), "browse")
        self.assertEqual(self.get(SR1, "VoiceLocale"), "ar")
        self.assertTrue(self.call(SR1, "GetVoicesForLocale", GLib.Variant("(s)", ("ar",)))[0])

    def test_enable_from_steam_starts_orca_and_writes_settings(self):
        self.set(SR0, "Enabled", GLib.Variant("b", True))
        self.assertTrue(self.wait_for(lambda: any(l.startswith("start") for l in self.orca_log())))
        self.set(SR0, "Rate", GLib.Variant("d", 70.0))
        settings = json.loads((self.home / ".local/share/orca/user-settings.conf").read_text())
        self.assertTrue(settings["general"]["enableSpeech"])
        self.assertEqual(settings["profiles"]["default"]["voices"]["default"]["rate"], 70.0)
        # Test 21: upstream Orca does not reload on SIGUSR1, so new settings restart it (stop, then a second start).
        self.assertTrue(self.wait_for(lambda: sum(l.startswith("start") for l in self.orca_log()) >= 2))
        self.assertIn("stop", self.orca_log())
        self.assertNotIn("reload", self.orca_log())
        speechd = (self.home / ".config/speech-dispatcher/speechd.conf").read_text()
        self.assertIn('DefaultLanguage "ar"', speechd)
        self.assertIn('AudioOutputMethod "pulse"', speechd)
        self.call(SR0, "TriggerAction", GLib.Variant("(ut)", (0, 0)))
        self.assertTrue(self.wait_for(lambda: "hush -C" in self.orca_log()))
        state = json.loads((self.home / ".config/futuremagic-deck/screenreader-state.json").read_text())
        self.assertTrue(state["enabled"])
        self.assertEqual(state["source"], "steam")
        stops = self.orca_log().count("stop")
        self.set(SR0, "Enabled", GLib.Variant("b", False))
        self.assertTrue(self.wait_for(lambda: self.orca_log().count("stop") > stops))

    def test_rejects_out_of_range_values(self):
        with self.assertRaises(GLib.Error):
            self.set(SR0, "Rate", GLib.Variant("d", 150.0))
        with self.assertRaises(GLib.Error):
            self.call(SR0, "TriggerAction", GLib.Variant("(ut)", (42, 0)))
        self.assertEqual(self.get(SR0, "Rate"), 50.0)

    def test_app_request_file_applies_live(self):
        request = self.home / ".config/futuremagic-deck/screenreader.json"
        request.parent.mkdir(parents=True, exist_ok=True)
        request.write_text(json.dumps({"enabled": True, "rate": 35, "pitch": 6, "volume": 8, "locale": "ar"}))
        self.assertTrue(self.wait_for(lambda: self.get(SR0, "Enabled") is True))
        self.assertEqual(self.get(SR0, "Rate"), 35.0)
        self.assertEqual(self.get(SR0, "Pitch"), 6.0)
        self.assertTrue(self.wait_for(lambda: any(l.startswith("start") for l in self.orca_log())))
        request.write_text(json.dumps({"enabled": False}))
        self.assertTrue(self.wait_for(lambda: self.get(SR0, "Enabled") is False))


if __name__ == "__main__":
    unittest.main()

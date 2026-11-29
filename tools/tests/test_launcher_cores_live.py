"""droiddeck-launcher-cores against real processes (Test 22: Python original and Rust port)."""
import json
import os
import signal
import subprocess
import tempfile
import time
import unittest
from pathlib import Path

import fmd_impl

COMMAND = fmd_impl.command("droiddeck-launcher-cores")
HELPER = "C:\\Program Files\\Rockstar Games\\Social Club\\SocialClubHelper.exe"
LAUNCHER = "C:\\Program Files\\Rockstar Games\\Launcher\\Launcher.exe"


def spawn(argv0):
    return subprocess.Popen(["bash", "-c", 'exec -a "$0" sleep 60', argv0])


def wait_for(predicate, timeout=8):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        if predicate():
            return True
        time.sleep(0.05)
    return False


@unittest.skipUnless(len(os.sched_getaffinity(0)) > 1, "needs more than one CPU")
class LauncherCoresLive(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.focus = Path(self.tmp.name) / "focus.json"
        self.helper = spawn(HELPER)
        self.launcher = spawn(LAUNCHER)
        self.game = spawn("S:\\steamapps\\common\\Game\\game.exe")
        for p in (self.helper, self.launcher, self.game):
            self.addCleanup(p.wait)
            self.addCleanup(p.kill)
        self.own = os.sched_getaffinity(0)
        time.sleep(0.1)

    def write_focus(self, pid, app=1234):
        self.focus.write_text(json.dumps({"focusedApp": app, "focusedWindow": 5,
                                          "focusableWindows": [{"window": 4, "pid": 1}, {"window": 5.0, "pid": pid}]}))
        stamp = time.time_ns() + 1_000_000
        os.utime(self.focus, ns=(stamp, stamp))

    def test_helper_is_held_on_one_core_and_released(self):
        self.write_focus(self.game.pid)
        proc = subprocess.Popen(COMMAND + [str(self.focus)], stdout=subprocess.PIPE, text=True)
        self.addCleanup(proc.stdout.close)
        line = proc.stdout.readline().strip()
        self.assertRegex(line, r"^droiddeck-launcher-cores: 1 SocialClubHelper process\(es\) on core \d+ at nice 19 while the launcher is hidden$")
        core = int(line.split(" on core ")[1].split()[0])
        self.assertEqual(os.sched_getaffinity(self.helper.pid), {core})
        self.assertEqual(os.getpriority(os.PRIO_PROCESS, self.helper.pid), 19)
        self.assertEqual(os.sched_getaffinity(self.game.pid), self.own)
        self.write_focus(self.launcher.pid)
        self.assertEqual(proc.stdout.readline().strip(), "droiddeck-launcher-cores: released: the launcher has focus")
        self.assertEqual(os.sched_getaffinity(self.helper.pid), self.own)
        proc.send_signal(signal.SIGTERM)
        self.assertEqual(proc.wait(10), 0)

    def test_termination_releases(self):
        self.write_focus(self.game.pid)
        proc = subprocess.Popen(COMMAND + [str(self.focus)], stdout=subprocess.PIPE, text=True)
        self.addCleanup(proc.stdout.close)
        self.assertIn("SocialClubHelper", proc.stdout.readline())
        self.assertEqual(len(os.sched_getaffinity(self.helper.pid)), 1)
        proc.send_signal(signal.SIGINT)
        self.assertEqual(proc.wait(10), 0)
        self.assertEqual(os.sched_getaffinity(self.helper.pid), self.own)

    def test_steam_client_focus_does_not_hold(self):
        self.write_focus(self.game.pid, app=769)
        proc = subprocess.Popen(COMMAND + [str(self.focus)], stdout=subprocess.PIPE, text=True)
        self.addCleanup(proc.stdout.close)
        time.sleep(0.6)
        self.assertEqual(os.sched_getaffinity(self.helper.pid), self.own)
        proc.send_signal(signal.SIGHUP)
        self.assertEqual(proc.wait(10), 0)
        self.assertEqual(proc.stdout.read(), "")

    def test_usage(self):
        for args in ([], ["a", "b"]):
            out = subprocess.run(COMMAND + args, capture_output=True, text=True)
            self.assertEqual((out.returncode, out.stderr), (2, "usage: droiddeck-launcher-cores <agent focus.json>\n"))

    def test_non_iterable_window_list_is_a_crash(self):
        self.focus.write_text('{"focusableWindows": 5}')
        out = subprocess.run(COMMAND + [str(self.focus)], capture_output=True, text=True, timeout=10)
        self.assertEqual(out.returncode, 1)
        self.assertTrue(out.stderr.strip().endswith("TypeError: 'int' object is not iterable"), out.stderr)


if __name__ == "__main__":
    unittest.main()

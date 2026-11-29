"""droiddeck-gpu-window on a real X server (Xvfb): compositing advertised, child status and signals.
Runs the Python original, or the Rust port with FMD_TOOLS (Test 22). Skipped without Xvfb."""
import os
import shutil
import signal
import subprocess
import sys
import time
import unittest

import fmd_impl

WINDOW = fmd_impl.command("droiddeck-gpu-window")
PROBE = r"""
import ctypes as c, os, sys
x = c.CDLL('libX11.so.6')
x.XOpenDisplay.restype = c.c_void_p; x.XOpenDisplay.argtypes = [c.c_char_p]
d = x.XOpenDisplay(None)
x.XInternAtom.restype = c.c_ulong; x.XInternAtom.argtypes = [c.c_void_p, c.c_char_p, c.c_int]
x.XGetSelectionOwner.restype = c.c_ulong; x.XGetSelectionOwner.argtypes = [c.c_void_p, c.c_ulong]
owner = x.XGetSelectionOwner(d, x.XInternAtom(d, b'_NET_WM_CM_S0', 0))
import subprocess
supported = subprocess.run(['xprop', '-root', '_NET_SUPPORTED'], capture_output=True, text=True).stdout.strip()
print(supported.replace(' ', ''))
print('owner', bool(owner), os.environ.get('GTK_CSD'), os.environ.get('SDL_VIDEODRIVER'), os.environ.get('MESA_VK_WSI_DEBUG'))
sys.stdout.flush()
"""


@unittest.skipUnless(shutil.which("Xvfb") and shutil.which("xprop"), "needs Xvfb and xprop")
class GpuWindowX11(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.display = ":%d" % (90 + os.getpid() % 500)
        cls.xvfb = subprocess.Popen(["Xvfb", cls.display, "-nolisten", "tcp"], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        for _ in range(100):
            if subprocess.run(["xprop", "-display", cls.display, "-root"], capture_output=True).returncode == 0:
                break
            time.sleep(0.05)

    @classmethod
    def tearDownClass(cls):
        cls.xvfb.terminate()
        cls.xvfb.wait(5)

    def env(self, **extra):
        env = {k: v for k, v in os.environ.items() if k not in ("GTK_CSD", "SDL_VIDEODRIVER", "MESA_VK_WSI_DEBUG", "DD_GPU_CHILD_WSI")}
        env.update(DISPLAY=self.display, **extra)
        return env

    def test_compositing_is_advertised_while_the_child_runs(self):
        out = subprocess.run(WINDOW + [sys.executable, "-c", PROBE], env=self.env(DD_GPU_CHILD_WSI="force"),
                             capture_output=True, text=True, timeout=20)
        self.assertEqual(out.returncode, 0, out.stderr)
        self.assertEqual(out.stdout.split(), ["_NET_SUPPORTED(ATOM)=_GTK_FRAME_EXTENTS", "owner", "True", "1", "x11", "force"])

    def test_child_status_is_returned(self):
        for code in (0, 3, 255):
            with self.subTest(code=code):
                out = subprocess.run(WINDOW + [sys.executable, "-c", "import sys; sys.exit(%d)" % code], env=self.env(), timeout=20)
                self.assertEqual(out.returncode, code)

    def test_signals_reach_the_child(self):
        proc = subprocess.Popen(WINDOW + [sys.executable, "-c", "import signal, time\nsignal.signal(signal.SIGTERM, signal.SIG_DFL)\nprint('up', flush=True)\ntime.sleep(30)"],
                                env=self.env(), stdout=subprocess.PIPE, text=True)
        self.assertEqual(proc.stdout.readline().strip(), "up")
        proc.send_signal(signal.SIGTERM)
        self.assertEqual(proc.wait(10), 128 + signal.SIGTERM)
        proc.stdout.close()


if __name__ == "__main__":
    unittest.main()

"""Test 22: droiddeck-steam-ui-scale and droiddeck-steam-shaders as the session runs them, so the
same cases check the Python originals and the Rust ports (FMD_TOOLS=...)."""
import os
import subprocess
import tempfile
import unittest
from pathlib import Path

import fmd_impl


def run(name, *args):
    return subprocess.run(fmd_impl.command(name) + [str(a) for a in args], capture_output=True, text=True)


class SteamConfigCli(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name) / "Steam"
        self.config = self.root / "config/config.vdf"

    def test_fresh_client_gets_every_seed_once(self):
        res = run("droiddeck-steam-ui-scale", self.root, 1920, 1080)
        self.assertEqual(0, res.returncode, res.stderr)
        self.assertEqual("== steam: initial handheld UI scale 1.992\n== steam: native resolution on the session display\n"
                         "== steam: no screensaver over a running game\n== steam: bouncing logo screensaver\n", res.stdout)
        text = self.config.read_text()
        self.assertIn('\n\t"ScaleFactor" "1.992235065"\n', text)
        self.assertIn('"EnableSteamNativeExternalResolution"\t\t"1"', text)
        self.assertEqual(0o600, self.config.stat().st_mode & 0o777)
        for marker in ("ui-scale", "native-resolution", "screensaver", "screensaver-choice"):
            self.assertEqual("1\n", (self.config.parent / f"droiddeck-{marker}-initialized").read_text())
        again = run("droiddeck-steam-ui-scale", self.root, 1280, 720)
        self.assertEqual(("", 0), (again.stdout, again.returncode))
        self.assertEqual(text, self.config.read_text())

    def test_bad_size_and_bad_config_report_and_keep_the_file(self):
        res = run("droiddeck-steam-ui-scale", self.root, "wide", 720)
        self.assertEqual(1, res.returncode)
        self.assertIn("== steam: left UI scale unchanged: invalid literal for int() with base 10: 'wide'\n", res.stderr)
        self.config.write_text('"InstallConfigStore" {')
        for marker in self.config.parent.glob("droiddeck-*"):
            marker.unlink()
        res = run("droiddeck-steam-ui-scale", self.root, 1280, 720)
        self.assertEqual(1, res.returncode)
        self.assertEqual('"InstallConfigStore" {', self.config.read_text())
        self.assertIn("left UI scale unchanged: unclosed config block", res.stderr)

    def test_shaders_switch_in_place(self):
        self.config.parent.mkdir(parents=True)
        self.config.write_text('"InstallConfigStore"\n{\n\t"Software"\n\t{\n\t\t"Valve"\n\t\t{\n\t\t\t"Steam"\n\t\t\t{\n'
                               '\t\t\t\t"ShaderCacheManager"\n\t\t\t\t{\n\t\t\t\t\t"DisableShaderCache"\t\t"1"\n\t\t\t\t}\n\t\t\t}\n\t\t}\n\t}\n}\n')
        res = run("droiddeck-steam-shaders", "1", self.root, Path(self.temp.name) / "missing")
        self.assertEqual((0, f"== steam: shader pre-caching on in {self.root}\n"), (res.returncode, res.stdout))
        self.assertIn('"DisableShaderCache"\t\t"0"', self.config.read_text())
        self.assertEqual(("", 0), (run("droiddeck-steam-shaders", "1", self.root).stdout, 0))
        self.assertEqual(2, run("droiddeck-steam-shaders", "2", self.root).returncode)


if __name__ == "__main__":
    unittest.main()

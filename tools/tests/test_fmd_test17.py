"""Future Magic Deck Test 17 (Audit 2): rootfs prune with --root /, and agent focus answers under fuzzing."""
import importlib.machinery
import importlib.util
import random
import re
import subprocess
import unittest
from pathlib import Path
from unittest import mock

ROOT = Path(__file__).resolve().parents[2]
BIN = ROOT / "tools/linuxfs/overlay/usr/local/bin"
ASSETS = ROOT / "app/src/main/assets/linuxfs/usr/local/bin"
loader = importlib.machinery.SourceFileLoader("fmd_agent_t17", str(BIN / "droiddeck-agent"))
spec = importlib.util.spec_from_loader(loader.name, loader)
agent = importlib.util.module_from_spec(spec)
loader.exec_module(agent)


def in_root_function():
    text = (BIN / "droiddeck-rootfs-prune").read_text()
    match = re.search(r"^in_root\(\) \{\n.*?^\}\n", text, re.S | re.M)
    assert match, "in_root not found"
    return match.group(0)


def in_root(root, path):
    script = in_root_function() + 'ROOT=$1\nif in_root "$2"; then echo yes; else echo no; fi\n'
    out = subprocess.run(["sh", "-c", script, "sh", root, path], capture_output=True, text=True, check=True)
    return out.stdout.strip() == "yes"


class RootfsPruneRootTest(unittest.TestCase):
    def test_root_slash_covers_every_absolute_path(self):
        for path in ("/usr/share/doc/foo", "/usr/share/locale/fr", "/var/cache/x"):
            self.assertTrue(in_root("/", path), path)
        self.assertFalse(in_root("/", ""))
        self.assertFalse(in_root("/", "relative/path"))

    def test_other_roots_stay_confined(self):
        self.assertTrue(in_root("/tmp/rootfs", "/tmp/rootfs/usr/share/doc"))
        self.assertTrue(in_root("/tmp/rootfs", "/tmp/rootfs"))
        self.assertFalse(in_root("/tmp/rootfs", "/tmp/rootfs2/usr"))
        self.assertFalse(in_root("/tmp/rootfs", "/usr/share/doc"))

    def test_shipped_copy_matches_overlay(self):
        self.assertEqual((BIN / "droiddeck-rootfs-prune").read_bytes(), (ASSETS / "droiddeck-rootfs-prune").read_bytes())


class SteamFocusFuzzTest(unittest.TestCase):
    def test_random_answers_are_always_bounded_and_typed(self):
        rnd = random.Random(17)
        pool = [None, True, False, 0, 3.5, "", "x" * 1000, "1-0-1", "مرحبا", [], {}, {"a": 1}]
        for _ in range(2000):
            value = {k: rnd.choice(pool) for k in ("name", "role", "value", "checked", "selected", "extra") if rnd.random() < 0.8}
            if rnd.random() < 0.1:
                value = rnd.choice(pool)
            with mock.patch.object(agent, "cdp_eval", return_value={"value": value}):
                out = agent.steam_focus(Path("/x"))
            focus = out["focus"]
            if focus is None:
                self.assertNotIsInstance(value, dict)
                continue
            self.assertEqual(set(focus), {"name", "role", "value", "checked", "selected"})
            self.assertLessEqual(len(focus["name"]), 300)
            self.assertLessEqual(len(focus["role"]), 40)
            self.assertLessEqual(len(focus["value"]), 120)
            self.assertIn(focus["checked"], (None, True, False))
            self.assertIsInstance(focus["selected"], bool)

    def test_missing_result_is_no_focus(self):
        with mock.patch.object(agent, "cdp_eval", return_value={}):
            self.assertEqual(agent.steam_focus(Path("/x")), {"focus": None})


if __name__ == "__main__":
    unittest.main()

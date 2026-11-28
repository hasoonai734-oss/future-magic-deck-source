"""Future Magic Deck Test 9: Arabic fonts in Steam and Arabic typed text reaching Steam's fields."""
import importlib.machinery
import importlib.util
import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest import mock

BIN = Path(__file__).resolve().parents[1] / "linuxfs/overlay/usr/local/bin"
loader = importlib.machinery.SourceFileLoader("fmd_agent_t9", str(BIN / "droiddeck-agent"))
spec = importlib.util.spec_from_loader(loader.name, loader)
agent = importlib.util.module_from_spec(spec)
loader.exec_module(agent)


class ArabicFontRulesTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        (self.root / "usr/share/fontconfig/conf.default").mkdir(parents=True)

    def run_fonts(self):
        subprocess.run(["bash", str(BIN / "droiddeck-fonts"), str(self.root)], check=True, capture_output=True)

    def test_generics_prefer_arabic_ui_faces_after_dejavu(self):
        self.run_fonts()
        owned = (self.root / "etc/fonts/conf.d/65-droiddeck-default-fonts.conf").read_text()
        self.assertIn("<family>sans-serif</family><prefer><family>DejaVu Sans</family><family>Noto Sans Arabic UI</family>", owned)
        self.assertIn("<family>serif</family><prefer><family>DejaVu Serif</family><family>Noto Naskh Arabic</family>", owned)

    def test_dejavu_loses_the_arabic_script_at_scan(self):
        self.run_fonts()
        rule = (self.root / "etc/fonts/conf.d/64-droiddeck-arabic.conf").read_text()
        self.assertIn("<string>DejaVu</string>", rule)
        self.assertIn("<int>0x0600</int><int>0x06FF</int>", rule)
        self.assertIn("<string>ar</string>", rule)

    def test_rules_are_rewritten_only_when_changed(self):
        self.run_fonts()
        conf = self.root / "etc/fonts/conf.d/64-droiddeck-arabic.conf"
        before = conf.stat().st_mtime_ns
        self.run_fonts()
        self.assertEqual(before, conf.stat().st_mtime_ns)


class TypeTextTest(unittest.TestCase):
    def test_rejects_empty_nul_and_oversized_text(self):
        for bad in ["", "a\0b", "x" * (agent.TYPE_TEXT_LIMIT + 1), None, 5]:
            with self.assertRaises(agent.AgentError):
                agent.type_text("/tmp", {"text": bad})

    def test_inserts_into_the_focused_steam_field(self):
        with mock.patch.object(agent, "cdp_eval", return_value={"value": "inserted"}) as cdp:
            self.assertEqual({"via": "steam", "length": 5}, agent.type_text("/tmp", {"text": "مرحبا"}))
        self.assertIn(agent.json.dumps("مرحبا"), cdp.call_args[0][1])

    def test_falls_back_to_xdotool_without_a_steam_field(self):
        done = subprocess.CompletedProcess([], 0)
        with mock.patch.object(agent, "cdp_eval", return_value={"value": "none"}), \
                mock.patch.object(agent.shutil, "which", return_value="/usr/bin/xdotool"), \
                mock.patch.dict(agent.os.environ, {"DISPLAY": ":0"}), \
                mock.patch.object(agent.subprocess, "run", return_value=done) as run:
            self.assertEqual("xdotool", agent.type_text("/tmp", {"text": "سلام"})["via"])
        self.assertEqual(["/usr/bin/xdotool", "type", "--clearmodifiers", "--delay", "12", "--", "سلام"], run.call_args[0][0])

    def test_no_target_is_reported(self):
        with mock.patch.object(agent, "cdp_eval", side_effect=agent.AgentError("X", "y")), \
                mock.patch.object(agent.shutil, "which", return_value=None):
            with self.assertRaises(agent.AgentError) as e:
                agent.type_text("/tmp", {"text": "ا"})
        self.assertEqual("NO_TEXT_TARGET", e.exception.code)


if __name__ == "__main__":
    unittest.main()

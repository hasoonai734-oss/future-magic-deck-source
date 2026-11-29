"""Future Magic Deck Test 16: Steam's focused item for Android screen readers, and setup that never hangs at 50%."""
import importlib.machinery
import importlib.util
import re
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest import mock

ROOT = Path(__file__).resolve().parents[2]
BIN = ROOT / "tools/linuxfs/overlay/usr/local/bin"
ASSETS = ROOT / "app/src/main/assets/linuxfs/usr/local/bin"
loader = importlib.machinery.SourceFileLoader("fmd_agent_t16", str(BIN / "droiddeck-agent"))
spec = importlib.util.spec_from_loader(loader.name, loader)
agent = importlib.util.module_from_spec(spec)
loader.exec_module(agent)


class SteamFocusTest(unittest.TestCase):
    def test_handle_routes_steam_focus_to_big_picture(self):
        with mock.patch.object(agent, "cdp_eval", return_value={"value": {"name": "المكتبة", "role": "button", "value": "",
                                                                           "checked": None, "selected": True}}) as ev:
            out = agent.handle(Path("/nonexistent"), {"kind": "steam-focus", "timeout": 2})
        self.assertEqual(out, {"focus": {"name": "المكتبة", "role": "button", "value": "", "checked": None, "selected": True}})
        self.assertEqual(ev.call_args.kwargs["target"], "Steam Big Picture Mode")
        self.assertFalse(ev.call_args.kwargs["await_promise"])
        self.assertEqual(ev.call_args.kwargs["timeout"], 2.0)

    def test_nothing_focused_or_odd_answers_are_safe(self):
        for value in (None, "1-0-1-0-2", 5, []):
            with mock.patch.object(agent, "cdp_eval", return_value={"value": value}):
                self.assertEqual(agent.steam_focus(Path("/x")), {"focus": None})
        with mock.patch.object(agent, "cdp_eval", return_value={"value": {"name": "x" * 900, "role": 3, "checked": "yes"}}):
            out = agent.steam_focus(Path("/x"))["focus"]
        self.assertEqual(len(out["name"]), 300)
        self.assertEqual(out["role"], "")
        self.assertIsNone(out["checked"])
        self.assertFalse(out["selected"])

    def test_script_reads_accessible_names_not_positions(self):
        js = agent.STEAM_FOCUS_JS
        for needle in ("aria-label", "aria-labelledby", "alt", "title", "innerText", "aria-valuetext", "aria-hidden"):
            self.assertIn(needle, js)
        self.assertNotRegex(js, r"join\(['\"]-['\"]\)")

    def test_invalid_timeout_is_refused(self):
        with self.assertRaises(agent.AgentError):
            agent.handle(Path("/x"), {"kind": "steam-focus", "timeout": -1})

    @unittest.skipUnless(shutil.which("node"), "node not installed")
    def test_script_against_a_tiny_dom(self):
        dom = r"""
        const el = (tag, attrs, text, parent) => ({tagName: tag, getAttribute: (n) => (attrs[n] ?? null), innerText: text || "",
            parentElement: parent || null, labels: null, querySelector: () => null, type: attrs.type, value: attrs.value});
        const cases = [
          el("DIV", {"role": "button", "aria-label": "  المتجر  "}, "ignored"),
          el("DIV", {"tabindex": "0"}, "Library\n  Home"),
          el("DIV", {"role": "slider", "aria-valuetext": "40%"}, ""),
          el("DIV", {"role": "presentation"}, ""),
        ];
        const out = [];
        for (const c of cases) { globalThis.document = {activeElement: c, body: {}, documentElement: {}, getElementById: () => null};
          out.push(eval(SCRIPT)); }
        console.log(JSON.stringify(out));
        """
        with tempfile.NamedTemporaryFile("w", suffix=".js", delete=False) as f:
            f.write("const SCRIPT = %s;\n%s" % (__import__("json").dumps(agent.STEAM_FOCUS_JS), dom))
        res = subprocess.run(["node", f.name], capture_output=True, text=True, timeout=20)
        Path(f.name).unlink()
        self.assertEqual(res.returncode, 0, res.stderr)
        out = __import__("json").loads(res.stdout)
        self.assertEqual(out[0]["name"], "المتجر")
        self.assertEqual(out[0]["role"], "button")
        self.assertEqual(out[1]["name"], "Library Home")
        self.assertEqual(out[2]["value"], "40%")
        self.assertEqual(out[3]["name"], "")
        self.assertEqual(out[3]["role"], "presentation")

    def test_overlay_and_assets_agree(self):
        self.assertEqual((BIN / "droiddeck-agent").read_bytes(), (ASSETS / "droiddeck-agent").read_bytes())


class SourceChecksTest(unittest.TestCase):
    def read(self, rel):
        return (ROOT / "app/src/main/java/com/droiddeck/launcher" / rel).read_text()

    def test_session_surface_is_never_unlabeled(self):
        src = self.read("SessionActivity.kt")
        self.assertNotIn("surfaceView.contentDescription = null", src)
        self.assertIn("R.string.steam_surface_label", src)
        self.assertIn("steamFocusReader?.start()", src)
        self.assertIn("steamFocusReader?.stop()", src)
        self.assertIn("steamFocusReader?.shutdown()", src)

    def test_install_recommended_finishes_its_step(self):
        src = self.read("ui/CompatLayersPage.kt")
        self.assertIn("Onboarding.finish(Onboarding.Step.PROTON); Onboarding.recheck(context)", src)
        self.assertIn("dropFinished(", self.read("session/Onboarding.kt"))

    def test_setup_button_is_announced_and_can_start_when_stalled(self):
        src = self.read("ui/SteamHome.kt")
        self.assertIn("A11yCues.announce(view, stalledAnnouncement ?: buttonText)", src)
        self.assertIn("enabled = limitBlocks || stalledStep != null", src)
        self.assertIn("giveUpStuckSteam()", src)


if __name__ == "__main__":
    unittest.main()

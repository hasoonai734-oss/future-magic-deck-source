"""Test 19: Jieshuo read tree indexes ("1-0-0-1-2") on the Steam screens. Agent side: the Steam focus never carries
a machine code as a name, and an open Steam menu / Quick Access window is read instead of the main window."""
import importlib.machinery
import importlib.util
import re
import unittest
from pathlib import Path
from unittest import mock

ROOT = Path(__file__).resolve().parents[2]
BIN = ROOT / "tools/linuxfs/overlay/usr/local/bin"
ASSETS = ROOT / "app/src/main/assets/linuxfs/usr/local/bin"
loader = importlib.machinery.SourceFileLoader("fmd_agent_t19", str(BIN / "droiddeck-agent"))
spec = importlib.util.spec_from_loader(loader.name, loader)
agent = importlib.util.module_from_spec(spec)
loader.exec_module(agent)

ITEM = {"name": "المكتبة", "role": "button", "value": "", "checked": None, "selected": False, "focused": True}


def targets(*titles):
    return [{"title": t, "webSocketDebuggerUrl": "ws://x/%d" % i} for i, t in enumerate(titles)]


class SteamFocusCodesTest(unittest.TestCase):
    def test_code_names_and_values_are_dropped(self):
        for code in ("1-0-0-1-2", "1-0-1-0-2", " 3.2.1 ", "12_4", "0/1/2", "1:0:2"):
            answer = dict(ITEM, name=code, value=code)
            with mock.patch.object(agent, "cdp_targets", return_value=[]), \
                    mock.patch.object(agent, "cdp_eval", return_value={"value": answer}):
                focus = agent.steam_focus(Path("/x"))["focus"]
            self.assertEqual(focus["name"], "", code)
            self.assertEqual(focus["value"], "", code)
            self.assertEqual(focus["role"], "button")

    def test_real_names_are_kept(self):
        for name in ("المكتبة", "Library", "Steam 2", "0.1-test19", "Play 1-0"):
            with mock.patch.object(agent, "cdp_targets", return_value=[]), \
                    mock.patch.object(agent, "cdp_eval", return_value={"value": dict(ITEM, name=name)}):
                self.assertEqual(agent.steam_focus(Path("/x"))["focus"]["name"], name)

    def test_output_keys_unchanged(self):
        with mock.patch.object(agent, "cdp_targets", return_value=[]), \
                mock.patch.object(agent, "cdp_eval", return_value={"value": ITEM}):
            self.assertEqual(set(agent.steam_focus(Path("/x"))["focus"]), {"name", "role", "value", "checked", "selected"})

    def test_agent_code_pattern_matches_the_app(self):
        # Same shape as SteamFocusLabel.CODE in the app (Kotlin) and focus.rs (Rust).
        kotlin = (ROOT / "app/src/main/java/com/droiddeck/launcher/a11y/SteamFocusLabel.kt").read_text()
        self.assertIn('Regex("^[0-9]+([-_.:/ ][0-9]+)+$")', kotlin)
        for s in ("1-0-0-1-2", "3.2", "a-1", "1-", "12 4"):
            self.assertEqual(bool(agent.STEAM_FOCUS_CODE.match(s)), bool(re.match(r"^[0-9]+([-_.:/ ][0-9]+)+$", s.strip())), s)


class SteamMenuFocusTest(unittest.TestCase):
    def test_focused_quick_access_window_wins(self):
        menu = dict(ITEM, name="الإشعارات")
        calls = []

        def ev(agent_dir, js, target=None, **kw):
            calls.append(target)
            return {"value": menu if target == "QuickAccess" else ITEM}
        with mock.patch.object(agent, "cdp_targets", return_value=targets("Steam Big Picture Mode", "QuickAccess_uid0")), \
                mock.patch.object(agent, "cdp_eval", side_effect=ev):
            focus = agent.steam_focus(Path("/x"))["focus"]
        self.assertEqual(focus["name"], "الإشعارات")
        self.assertEqual(calls, ["QuickAccess"])

    def test_unfocused_menu_falls_back_to_big_picture(self):
        def ev(agent_dir, js, target=None, **kw):
            return {"value": dict(ITEM, name="menu", focused=False) if target == "MainMenu" else ITEM}
        with mock.patch.object(agent, "cdp_targets", return_value=targets("Steam Big Picture Mode", "MainMenu_uid0")), \
                mock.patch.object(agent, "cdp_eval", side_effect=ev):
            self.assertEqual(agent.steam_focus(Path("/x"))["focus"]["name"], "المكتبة")

    def test_menu_errors_and_missing_targets_are_safe(self):
        def ev(agent_dir, js, target=None, **kw):
            if target != "Steam Big Picture Mode":
                raise agent.AgentError("NO_TARGET", "gone")
            return {"value": ITEM}
        with mock.patch.object(agent, "cdp_targets", return_value=targets("MainMenu_uid0", "QuickAccess_uid0")), \
                mock.patch.object(agent, "cdp_eval", side_effect=ev):
            self.assertEqual(agent.steam_focus(Path("/x"))["focus"]["name"], "المكتبة")
        with mock.patch.object(agent, "cdp_targets", side_effect=OSError("no devtools")), \
                mock.patch.object(agent, "cdp_eval", return_value={"value": ITEM}):
            self.assertEqual(agent.steam_focus(Path("/x"))["focus"]["name"], "المكتبة")

    def test_script_reports_window_focus(self):
        self.assertIn("document.hasFocus", agent.STEAM_FOCUS_JS)

    def test_shipped_copy_matches_overlay(self):
        self.assertEqual((BIN / "droiddeck-agent").read_bytes(), (ASSETS / "droiddeck-agent").read_bytes())


class AppScrubSourcesTest(unittest.TestCase):
    """Static checks on the app: the known unnamed nodes of the Steam screens stay fixed."""
    SRC = ROOT / "app/src/main/java/com/droiddeck/launcher"

    def test_drawer_corner_is_named(self):
        src = (self.SRC / "ui/DrawerEntryHint.kt").read_text()
        body = src[src.index("fun DrawerCornerTap"):]
        self.assertIn("contentDescription = name", body)
        self.assertIn("onClick", body)

    def test_scrubber_is_installed_for_every_window(self):
        self.assertIn("A11yScrub.install(activity)", (self.SRC / "App.kt").read_text())
        self.assertGreaterEqual((self.SRC / "ui/FocusGlide.kt").read_text().count("A11yScrubWindow()"), 2)

    def test_session_overlay_host_is_not_an_unnamed_stop(self):
        src = (self.SRC / "SessionActivity.kt").read_text()
        body = src[src.index("private fun createSessionOverlay"):][:600]
        self.assertIn("IMPORTANT_FOR_ACCESSIBILITY_NO", body)


if __name__ == "__main__":
    unittest.main()

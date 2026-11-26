package com.droiddeck.launcher.a11y

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.text.TextRange
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import com.droiddeck.launcher.ui.AboutSettingsGroup
import com.droiddeck.launcher.ui.DroidDeckTheme
import com.droiddeck.launcher.ui.PowerStartupSettingsGroup
import com.droiddeck.launcher.ui.ScreenReaderSettingsGroup
import com.droiddeck.launcher.ui.SteamSignInDialog
import com.droiddeck.launcher.ui.ValueSlider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class AccessibilityComposeTest {
    @get:Rule val rule = createComposeRule()

    private fun theme(content: @Composable () -> Unit) {
        rule.setContent { DroidDeckTheme { content() } }
    }

    /** A node that exposes an interactive action a screen-reader user can act on. */
    private val interactive = SemanticsMatcher("interactive (click/toggle/slider/text)") { n ->
        n.config.contains(SemanticsActions.OnClick) ||
            n.config.contains(SemanticsProperties.ToggleableState) ||
            n.config.contains(SemanticsActions.SetProgress) ||
            n.config.contains(SemanticsActions.SetText)
    }

    /** True when a node carries a spoken name the screen reader can announce. */
    private fun labelled(n: androidx.compose.ui.semantics.SemanticsNode): Boolean {
        val cd = n.config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull()?.takeIf { it.isNotBlank() }
        val txt = n.config.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text }?.takeIf { it.isNotBlank() }
        val edit = n.config.getOrNull(SemanticsProperties.EditableText)?.text
        // An editable field is "named" by its label text merged in, or its own editable text.
        return cd != null || txt != null || edit != null
    }

    private fun assertAllInteractiveLabelled(screen: String) {
        rule.waitForIdle()
        val nodes = rule.onAllNodes(interactive, useUnmergedTree = false).fetchSemanticsNodes()
        assertTrue("$screen: expected at least one interactive node", nodes.isNotEmpty())
        val offenders = nodes.filterNot { labelled(it) }.map { n ->
            "node#${n.id} actions=${n.config.filter { it.key.name.startsWith("") }.map { it.key.name }}"
        }
        assertTrue("$screen: ${offenders.size} unlabelled interactive node(s): $offenders", offenders.isEmpty())
    }

    // ---- Settings screens ----

    @Test fun screenReaderSettings_allControlsLabelled() {
        theme { Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) { ScreenReaderSettingsGroup() } }
        assertAllInteractiveLabelled("ScreenReader settings")
    }

    @Test fun powerStartupSettings_allControlsLabelled() {
        theme { Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) { PowerStartupSettingsGroup() } }
        assertAllInteractiveLabelled("Power/startup settings")
    }

    @Test fun aboutSettings_allControlsLabelled() {
        theme { Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) { AboutSettingsGroup() } }
        rule.waitForIdle()
        // About has text content; just assert it renders a version line and no unlabelled controls.
        val nodes = rule.onAllNodes(interactive, useUnmergedTree = false).fetchSemanticsNodes()
        assertTrue("About: unlabelled control present", nodes.all { labelled(it) })
    }

    // ---- Steam sign-in dialog ----

    @Test fun steamSignIn_fieldsAreLabelled() {
        theme { SteamSignInDialog(onClose = {}) }
        rule.waitForIdle()
        rule.onNodeWithText("Steam username").assertIsDisplayed()
        rule.onNodeWithText("Password").assertIsDisplayed()
    }

    @Test fun steamSignIn_usernameKeepsCursorOnMidEdit() {
        theme { SteamSignInDialog(onClose = {}) }
        rule.waitForIdle()
        val field = rule.onNodeWithText("Steam username")
        field.performTextInput("steamuser")
        // place caret between "steam" and "user" (index 5) and type a digit
        field.performTextInputSelection(TextRange(5))
        field.performTextInput("1")
        rule.waitForIdle()
        val edited = rule.onNodeWithText("Steam username").fetchSemanticsNode()
            .config.getOrNull(SemanticsProperties.EditableText)?.text
        // If the cursor had jumped to start/end, the result would be "1steamuser" or "steamuser1".
        assertEquals("cursor/selection not preserved on mid-string edit", "steam1user", edited)
    }

    // ---- Duplicate focus stop check on a toggle row ----

    @Test fun powerSettings_switchesLabelledWithStateAndNoDuplicateFocus() {
        theme { Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) { PowerStartupSettingsGroup() } }
        rule.waitForIdle()
        // Switches expose Role.Switch + a state description + a name; and each switch must be a
        // single focus stop (no inner, separately-clickable descendant = the duplicate-focus bug).
        val switches = rule.onAllNodes(
            SemanticsMatcher("role=Switch") { it.config.getOrNull(SemanticsProperties.Role) == Role.Switch },
            useUnmergedTree = true,
        ).fetchSemanticsNodes()
        assertTrue("expected switch rows in Power settings", switches.isNotEmpty())
        switches.forEach { sw ->
            assertTrue("switch missing accessible name", labelled(sw))
            assertTrue("switch missing on/off state", sw.config.getOrNull(SemanticsProperties.StateDescription)?.isNotBlank() == true)
            val nestedClickable = sw.children.any { it.config.contains(SemanticsActions.OnClick) }
            assertTrue("switch has a duplicate inner clickable focus stop", !nestedClickable)
        }
    }

    // ---- Slider exposes range + name (ValueSlider is the launcher's custom slider) ----

    @Test fun valueSlider_hasRangeStateAndName() {
        theme {
            var v by remember { mutableStateOf(40) }
            ValueSlider(value = v, range = 0..100, step = 5, enabled = true, label = "Brightness",
                format = { "$it%" }, onChange = { v = it })
        }
        rule.waitForIdle()
        val node = rule.onAllNodes(
            SemanticsMatcher("has progress range") { it.config.contains(SemanticsProperties.ProgressBarRangeInfo) },
            useUnmergedTree = true,
        ).fetchSemanticsNodes()
        assertTrue("slider must expose a progress range", node.isNotEmpty())
        val sl = node.first()
        val range = sl.config.getOrNull(SemanticsProperties.ProgressBarRangeInfo)
        assertEquals("range start", 0f, range!!.range.start, 0f)
        assertEquals("range end", 100f, range.range.endInclusive, 0f)
        assertTrue("slider must be named", labelled(sl))
        assertTrue("slider must be adjustable (SetProgress)", sl.config.contains(SemanticsActions.SetProgress))
    }
}

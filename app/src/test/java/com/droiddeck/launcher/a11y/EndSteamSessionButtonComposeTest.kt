package com.droiddeck.launcher.a11y

import android.app.Application
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.droiddeck.launcher.session.SessionService
import com.droiddeck.launcher.session.SessionState
import com.droiddeck.launcher.ui.DroidDeckTheme
import com.droiddeck.launcher.ui.END_STEAM_SESSION_TAG
import com.droiddeck.launcher.ui.EndSteamSessionButton
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The home-screen "End Steam session" button: hidden without a session, labelled, focusable, no codes. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class EndSteamSessionButtonComposeTest {
    @get:Rule val rule = createComposeRule()
    private val wasRunning = SessionState.running
    private val wasMode = SessionState.mode

    @After fun restore() { SessionState.running = wasRunning; SessionState.mode = wasMode }

    private fun config() = rule.onNodeWithTag(END_STEAM_SESSION_TAG, useUnmergedTree = false).fetchSemanticsNode().config

    @Test fun appearsWhenTheSessionStarts_andGoesWhenItEnds() {
        SessionState.mode = SessionService.MODE_STEAM
        SessionState.running = false
        rule.setContent { DroidDeckTheme { EndSteamSessionButton(onEnd = {}) } }
        rule.waitForIdle()
        rule.onNodeWithTag(END_STEAM_SESSION_TAG).assertDoesNotExist()
        SessionState.running = true
        rule.waitForIdle()
        rule.onNodeWithTag(END_STEAM_SESSION_TAG).assertIsDisplayed()
        SessionState.running = false
        rule.waitForIdle()
        rule.onNodeWithTag(END_STEAM_SESSION_TAG).assertDoesNotExist()
    }

    private fun showRunning(onEnd: () -> Unit) {
        rule.setContent { DroidDeckTheme { EndSteamSessionButton(visible = true, onEnd = onEnd) } }
        rule.waitForIdle()
    }

    @Test fun english_labelledButton_thatEnds() {
        var ended = 0
        showRunning { ended++ }
        val c = config()
        assertEquals("End Steam session", c.getOrNull(SemanticsProperties.ContentDescription)?.joinToString())
        assertEquals(Role.Button, c.getOrNull(SemanticsProperties.Role))
        assertNotNull("clickable for the screen reader", c.getOrNull(SemanticsActions.OnClick))
        assertTrue("focusable", c.getOrNull(SemanticsProperties.Focused) != null || c.contains(SemanticsActions.RequestFocus))
        assertFalse(A11yScrub.isMachineCode("End Steam session"))
        rule.onNodeWithTag(END_STEAM_SESSION_TAG).performClick()
        rule.waitForIdle()
        assertEquals(1, ended)
    }

    @Test @Config(qualifiers = "ar")
    fun arabic_label() {
        showRunning {}
        val label = config().getOrNull(SemanticsProperties.ContentDescription)?.joinToString()
        assertEquals("إنهاء جلسة ستيم", label)
        assertFalse(A11yScrub.isMachineCode(label!!))
    }
}

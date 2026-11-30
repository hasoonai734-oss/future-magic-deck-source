package com.droiddeck.launcher.ui

import android.app.Activity
import android.app.AlertDialog
import android.app.Application
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import com.droiddeck.launcher.R
import com.droiddeck.launcher.a11y.A11yScrub
import com.droiddeck.launcher.gpu.FrameGen
import com.droiddeck.launcher.gpu.Lossless
import com.droiddeck.launcher.input.SecondScreenMode
import com.droiddeck.launcher.session.SessionService
import com.droiddeck.launcher.session.SessionState
import com.droiddeck.launcher.session.SteamSessionEnd
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * Test 24 (Hussain, t166u): "إنهاء الجلسة" / "End session" inside the session screen over Steam —
 * the first item of the session menu and, with Jieshuo on, a named quick-access button in the corner.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w800dp-h600dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SessionEndInSessionTest {
    @get:Rule val compose = createRobolectricComposeRule()
    private val context get() = RuntimeEnvironment.getApplication()
    private var running = false
    private var mode = SessionService.MODE_STEAM
    private var download = false

    @Before fun save() { running = SessionState.running; mode = SessionState.mode; download = SessionState.steamDownloadActive }

    @After fun restore() {
        SessionState.running = running; SessionState.mode = mode; SessionState.steamDownloadActive = download
        SessionState.endAnnouncePending = false; SessionState.endAnnounceSteam = true; SessionState.stopRequested = false
    }

    private fun drawer(onEnd: (() -> Unit)?) {
        compose.setContent { DroidDeckTheme { SessionDrawer(true, SessionDrawerPage.CONTROLLER, false, {}, actions(onEnd)) } }
        compose.waitForIdle()
    }

    private fun SemanticsNodeInteraction.config() = fetchSemanticsNode().config

    @Test fun menu_startsWithALabelledEndSessionButton() {
        drawer {}
        val item = compose.onNodeWithTag(DRAWER_END_SESSION_TAG)
        item.assertExists()
        val c = item.config()
        assertEquals("End session", c.getOrNull(SemanticsProperties.ContentDescription)?.joinToString())
        assertEquals(Role.Button, c.getOrNull(SemanticsProperties.Role))
        assertNotNull(c.getOrNull(SemanticsActions.OnClick))
        assertFalse(A11yScrub.isMachineCode("End session"))
    }

    @Test fun menu_endSessionComesBeforeEveryOtherControl() {
        drawer {}
        val end = compose.onNodeWithTag(DRAWER_END_SESSION_TAG).fetchSemanticsNode()
        val buttons = hasClickAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.Role)
        val close = compose.onNode(hasContentDescription(context.getString(R.string.common_close)) and buttons).fetchSemanticsNode()
        val stop = compose.onNodeWithTag("drawer-stop").fetchSemanticsNode()
        assertTrue("End session sits above the header", end.boundsInRoot.bottom <= close.boundsInRoot.top + 1f)
        assertTrue(end.boundsInRoot.bottom <= stop.boundsInRoot.top + 1f)
        val endIndex = end.config.getOrNull(SemanticsProperties.TraversalIndex) ?: 0f
        val closeIndex = close.config.getOrNull(SemanticsProperties.TraversalIndex) ?: 0f
        assertTrue("traversal index puts it first", endIndex < closeIndex)
        // First button in the drawer's semantics order (the full-screen tap-outside scrim has no role).
        val clickables = compose.onAllNodes(buttons).fetchSemanticsNodes()
        assertEquals(end.id, clickables.first().id)
    }

    @Test fun menu_endSessionInvokesTheShutdownCallback() {
        var calls = 0
        drawer { calls++ }
        compose.onNodeWithTag(DRAWER_END_SESSION_TAG).performClick()
        compose.waitForIdle()
        assertEquals(1, calls)
    }

    @Test fun menu_withoutTheCallback_hasNoItem() {
        drawer(null)
        compose.onNodeWithTag(DRAWER_END_SESSION_TAG).assertDoesNotExist()
    }

    @Test fun quickAccess_onlyWithAScreenReader_endFirst_thenMenu() {
        var ended = 0
        var menus = 0
        compose.setContent { DroidDeckTheme { SessionQuickAccess(visible = true, onEnd = { ended++ }, onMenu = { menus++ }) } }
        compose.waitForIdle()
        val end = compose.onNodeWithTag(QUICK_END_SESSION_TAG).fetchSemanticsNode()
        val menu = compose.onNodeWithTag(QUICK_SESSION_MENU_TAG).fetchSemanticsNode()
        assertEquals("End session", end.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString())
        assertEquals(context.getString(R.string.drawer_handle), menu.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString())
        assertEquals(Role.Button, end.config.getOrNull(SemanticsProperties.Role))
        assertTrue((end.config.getOrNull(SemanticsProperties.TraversalIndex) ?: 0f) <
            (menu.config.getOrNull(SemanticsProperties.TraversalIndex) ?: 0f))
        assertTrue("top corner", end.boundsInRoot.top < 100f)
        compose.onNodeWithTag(QUICK_END_SESSION_TAG).performClick()
        compose.onNodeWithTag(QUICK_SESSION_MENU_TAG).performClick()
        compose.waitForIdle()
        assertEquals(1, ended)
        assertEquals(1, menus)
    }

    @Test fun quickAccess_hiddenWithoutAScreenReader() {
        compose.setContent { DroidDeckTheme { SessionQuickAccess(visible = false, onEnd = {}, onMenu = {}) } }
        compose.onNodeWithTag(QUICK_END_SESSION_TAG).assertDoesNotExist()
        compose.onNodeWithTag(QUICK_SESSION_MENU_TAG).assertDoesNotExist()
    }

    @Test @Config(qualifiers = "ar-w800dp-h600dp")
    fun arabicLabels() {
        compose.setContent { DroidDeckTheme { SessionQuickAccess(visible = true, onEnd = {}, onMenu = {}) } }
        compose.waitForIdle()
        assertEquals("إنهاء الجلسة", compose.onNodeWithTag(QUICK_END_SESSION_TAG).config().getOrNull(SemanticsProperties.ContentDescription)?.joinToString())
        assertEquals("تم إنهاء الجلسة", context.getString(R.string.session_ended))
        assertEquals("تم إنهاء جلسة ستيم", context.getString(R.string.steam_session_ended))
    }

    @Test fun confirmThenEnd_idleSession_requestsTheStopAtOnce() {
        SessionState.running = true
        SessionState.mode = SessionService.MODE_STEAM
        SessionState.steamDownloadActive = false
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        if (SteamSessionEnd.currentConfirmation() != SteamSessionEnd.Confirm.NONE) return
        var ended = false
        assertNull(SteamSessionEnd.confirmThenEnd(activity, onEnded = { ended = true }))
        assertTrue(ended)
        assertEquals(SessionService.ACTION_STOP, shadowOf(context as Application).nextStartedService?.action)
        assertTrue(SessionState.endAnnouncePending)
        assertTrue(SessionState.endAnnounceSteam)
    }

    @Test fun confirmThenEnd_download_asksThenEnds() {
        SessionState.running = true
        SessionState.mode = SessionService.MODE_STEAM
        SessionState.steamDownloadActive = true
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        var ended = false
        val dialog = SteamSessionEnd.confirmThenEnd(activity, onEnded = { ended = true })
        assertNotNull(dialog)
        assertNull("nothing stops before the user confirms", shadowOf(context as Application).nextStartedService)
        dialog!!.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        ShadowLooper.idleMainLooper()
        assertTrue(ended)
        assertEquals(SessionService.ACTION_STOP, shadowOf(context as Application).nextStartedService?.action)
    }

    @Test fun confirmThenEnd_cancelKeepsPlaying() {
        SessionState.running = true
        SessionState.mode = SessionService.MODE_STEAM
        SessionState.steamDownloadActive = true
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        var cancelled = false
        val dialog = SteamSessionEnd.confirmThenEnd(activity, onEnded = { error("ended") }, onCancelled = { cancelled = true })
        dialog!!.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
        ShadowLooper.idleMainLooper()
        assertTrue(cancelled)
        assertNull(shadowOf(context as Application).nextStartedService)
        assertFalse(SessionState.endAnnouncePending)
    }

    @Test fun desktopSession_announcesPlainSessionEnded() {
        SessionState.running = true
        SessionState.mode = SessionService.MODE_DESKTOP
        SteamSessionEnd.requestStop(context)
        assertFalse(SessionState.endAnnounceSteam)
        assertEquals(R.string.session_ended, SteamSessionEnd.endedMessage(false))
        assertEquals(R.string.steam_session_ended, SteamSessionEnd.endedMessage(true))
    }

    private fun actions(onEnd: (() -> Unit)?) =
        DrawerActions(steam = true, desktop = false, isHomeApp = false, androidApps = emptyList(), hudOn = false,
            frameGen = FrameGen.Mode.OFF, lossless = Lossless.State.NONE, oscMode = "never",
            suspendPolicy = "auto", backActionsInverted = false,
            touchMode = "auto", touchAuto = "touchpad", pen = null, onPen = { _, _ -> }, fexPreset = "default",
            secondScreenMode = SecondScreenMode.NONE, secondScreenDisplays = emptyList(), selectedSecondScreenDisplay = 1,
            onHud = {}, onFrameGenPick = {}, onImportLossless = {}, onKeyboard = {}, onHardwareKeyboard = {},
            onSteamMenu = null, onQam = null, onOsc = {}, onSuspendPolicy = {}, onBackActionsInverted = {},
            onTouch = {}, onFexPreset = {}, onSecondScreenMode = {}, onSecondScreenDisplay = {},
            onLaunchAndroidApp = { _, _ -> }, onBackground = {}, onShareLogs = {}, onStop = {}, onEndSession = onEnd, onClose = {})
}

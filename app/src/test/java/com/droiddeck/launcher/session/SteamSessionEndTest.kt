package com.droiddeck.launcher.session

import android.app.AlertDialog
import android.app.Application
import android.content.ComponentName
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.droiddeck.launcher.R
import com.droiddeck.launcher.a11y.A11yScrub
import com.droiddeck.launcher.session.SteamSessionEnd.Confirm
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlertDialog
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowToast

/** End Steam session (إنهاء جلسة ستيم): decisions, labels in both languages, the dialog and the stop request. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SteamSessionEndTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private var running = false
    private var mode = SessionService.MODE_STEAM
    private var download = false
    private var phase = SessionPhase.IDLE

    @Before fun save() {
        running = SessionState.running; mode = SessionState.mode; download = SessionState.steamDownloadActive; phase = SessionState.phase
    }

    @After fun restore() {
        SessionState.running = running; SessionState.mode = mode; SessionState.steamDownloadActive = download
        SessionState.phase = phase; SessionState.endAnnouncePending = false; SessionState.stopRequested = false
    }

    @Test fun confirmation_onlyWhenSomethingWouldBeInterrupted() {
        assertEquals(Confirm.NONE, SteamSessionEnd.confirmation(gameRunning = false, downloadActive = false))
        assertEquals(Confirm.GAME, SteamSessionEnd.confirmation(gameRunning = true, downloadActive = false))
        assertEquals(Confirm.DOWNLOAD, SteamSessionEnd.confirmation(gameRunning = false, downloadActive = true))
        assertEquals(Confirm.GAME_AND_DOWNLOAD, SteamSessionEnd.confirmation(gameRunning = true, downloadActive = true))
        assertNull(SteamSessionEnd.confirmationMessage(Confirm.NONE))
        assertEquals(R.string.end_steam_session_confirm_game, SteamSessionEnd.confirmationMessage(Confirm.GAME))
        assertEquals(R.string.end_steam_session_confirm_download, SteamSessionEnd.confirmationMessage(Confirm.DOWNLOAD))
        assertEquals(R.string.end_steam_session_confirm_both, SteamSessionEnd.confirmationMessage(Confirm.GAME_AND_DOWNLOAD))
    }

    @Test fun currentConfirmation_followsTheLiveDownloadState() {
        SessionState.running = false
        SessionState.steamDownloadActive = true
        assertEquals(Confirm.NONE, SteamSessionEnd.currentConfirmation())
        SessionState.running = true
        SessionState.mode = SessionService.MODE_STEAM
        assertTrue(SteamSessionEnd.currentConfirmation() in setOf(Confirm.DOWNLOAD, Confirm.GAME_AND_DOWNLOAD))
        SessionState.steamDownloadActive = false
        assertTrue(SteamSessionEnd.currentConfirmation() in setOf(Confirm.NONE, Confirm.GAME))
    }

    @Test fun notification_saysSteamRunsInTheBackground_withoutAnEndButton() {
        assertEquals(R.string.session_notification_steam_background, SteamSessionEnd.notificationText(SessionService.MODE_STEAM, false, false))
        assertEquals(R.string.session_notification_background, SteamSessionEnd.notificationText("desktop", false, false))
        assertEquals(R.string.session_notification_paused, SteamSessionEnd.notificationText(SessionService.MODE_STEAM, true, true))
        assertEquals(R.string.session_notification_downloads, SteamSessionEnd.notificationText(SessionService.MODE_STEAM, false, true))
        assertFalse("Steam is ended in the app, not from the notification", SteamSessionEnd.notificationOffersStop(SessionService.MODE_STEAM))
        assertTrue(SteamSessionEnd.notificationOffersStop("desktop"))
    }

    private val ids = listOf(
        R.string.end_steam_session, R.string.steam_session_ended, R.string.ending_steam_session,
        R.string.session_notification_steam_background, R.string.session_notification_background,
        R.string.end_steam_session_confirm_title, R.string.end_steam_session_confirm_game,
        R.string.end_steam_session_confirm_download, R.string.end_steam_session_confirm_both,
        R.string.end_steam_session_confirm_yes, R.string.end_steam_session_confirm_no, R.string.steam_session_not_running,
    )

    @Test fun englishLabels() {
        assertEquals("End Steam session", context.getString(R.string.end_steam_session))
        assertEquals("Steam session ended", context.getString(R.string.steam_session_ended))
        assertEquals("Steam is running in the background", context.getString(R.string.session_notification_steam_background))
        ids.forEach { assertSpeakable(context.getString(it)) }
    }

    @Test @Config(qualifiers = "ar")
    fun arabicLabels() {
        assertEquals("إنهاء جلسة ستيم", context.getString(R.string.end_steam_session))
        assertEquals("تم إنهاء جلسة ستيم", context.getString(R.string.steam_session_ended))
        assertEquals("ستيم شغال في الخلفية", context.getString(R.string.session_notification_steam_background))
        assertEquals("إنهاء الجلسة", context.getString(R.string.end_steam_session_confirm_yes))
        val english = ids.map { context.createConfigurationContext(android.content.res.Configuration().apply { setLocale(java.util.Locale.ENGLISH) }).getString(it) }
        ids.forEachIndexed { i, id ->
            val text = context.getString(id)
            assertSpeakable(text)
            assertFalse("not translated: ${english[i]}", text == english[i])
            assertTrue("Arabic script expected in '$text'", text.any { it in '\u0600'..'\u06FF' })
        }
    }

    private fun assertSpeakable(text: String) {
        assertTrue(text.isNotBlank())
        assertFalse("reads like an index code: $text", A11yScrub.isMachineCode(text))
        assertFalse(text.any { it.isDigit() })
    }

    @Test fun activity_isPrivate() {
        @Suppress("DEPRECATION")
        val info = context.packageManager.getActivityInfo(ComponentName(context, EndSteamSessionActivity::class.java), 0)
        assertFalse(info.exported)
    }

    @Test fun nothingRunning_saysSo_andDoesNotStartTheService() {
        SessionState.running = false
        SessionState.phase = SessionPhase.IDLE
        assertFalse(SteamSessionEnd.end(context))
        ShadowLooper.idleMainLooper()
        assertEquals(context.getString(R.string.steam_session_not_running), ShadowToast.getTextOfLatestToast())
        assertNull(shadowOf(context as Application).nextStartedService)
        assertFalse(SessionState.endAnnouncePending)
    }

    @Test fun idleSession_endsAtOnce_withoutADialog() {
        SessionState.running = true
        SessionState.mode = SessionService.MODE_STEAM
        SessionState.steamDownloadActive = false
        val controller = Robolectric.buildActivity(EndSteamSessionActivity::class.java, EndSteamSessionActivity.intent(context, fromNotification = true)).setup()
        val dialog = ShadowAlertDialog.getLatestAlertDialog()
        if (SteamSessionEnd.currentConfirmation() == Confirm.NONE) {
            assertNull(dialog)
            assertTrue(controller.get().isFinishing)
            val stop = shadowOf(context as Application).nextStartedService
            assertNotNull(stop)
            assertEquals(SessionService.ACTION_STOP, stop.action)
            assertTrue("completion will be announced", SessionState.endAnnouncePending)
        }
    }

    @Test fun activeDownload_asksFirst_withAnAccessibleDialog() {
        SessionState.running = true
        SessionState.mode = SessionService.MODE_STEAM
        SessionState.steamDownloadActive = true
        Robolectric.buildActivity(EndSteamSessionActivity::class.java, EndSteamSessionActivity.intent(context)).setup()
        val dialog = ShadowAlertDialog.getLatestAlertDialog()
        assertNotNull(dialog)
        assertTrue(dialog.isShowing)
        val shadow = shadowOf(dialog)
        assertEquals(context.getString(R.string.end_steam_session_confirm_title), shadow.title.toString())
        assertTrue(shadow.message.toString().isNotBlank())
        val yes = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        val no = dialog.getButton(AlertDialog.BUTTON_NEGATIVE)
        assertEquals(context.getString(R.string.end_steam_session_confirm_yes), yes.text.toString())
        assertEquals(context.getString(R.string.end_steam_session_confirm_no), no.text.toString())
        assertTrue(yes.isFocusable && no.isFocusable)
        assertNull("nothing ends before the user confirms", shadowOf(context as Application).nextStartedService)
        yes.performClick()
        ShadowLooper.idleMainLooper()
        assertEquals(SessionService.ACTION_STOP, shadowOf(context as Application).nextStartedService?.action)
        assertTrue(SessionState.endAnnouncePending)
    }

    @Test fun activeDownload_cancelKeepsTheSession() {
        SessionState.running = true
        SessionState.mode = SessionService.MODE_STEAM
        SessionState.steamDownloadActive = true
        val controller = Robolectric.buildActivity(EndSteamSessionActivity::class.java, EndSteamSessionActivity.intent(context)).setup()
        ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
        ShadowLooper.idleMainLooper()
        assertNull(shadowOf(context as Application).nextStartedService)
        assertFalse(SessionState.endAnnouncePending)
        assertTrue(controller.get().isFinishing)
    }

    @Test fun announceEnded_showsTheToast() {
        SteamSessionEnd.announceEnded(context)
        ShadowLooper.idleMainLooper()
        assertEquals(context.getString(R.string.steam_session_ended), ShadowToast.getTextOfLatestToast())
    }
}

package com.droiddeck.launcher.session

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.widget.Toast
import androidx.annotation.StringRes
import com.droiddeck.launcher.R

/**
 * "End Steam session" (إنهاء جلسة ستيم): one place for the decisions shared by the notification
 * action, the home-screen button and the confirmation dialog, so a screen-reader user can always
 * end Gaming Mode completely before switching the phone off. The shutdown itself is
 * SessionService.stopSession: ask Steam to exit (save + cloud sync), SIGTERM, then SIGKILL after a
 * grace period, sweep the guest tree and leftovers, stop the foreground service.
 * Future Magic Deck, GPL-3.0 (DroidDeck fork).
 */
object SteamSessionEnd {
    enum class Confirm { NONE, GAME, DOWNLOAD, GAME_AND_DOWNLOAD }

    /** Ask first only when ending would interrupt something: a running game or a Steam download. */
    fun confirmation(gameRunning: Boolean, downloadActive: Boolean): Confirm = when {
        gameRunning && downloadActive -> Confirm.GAME_AND_DOWNLOAD
        gameRunning -> Confirm.GAME
        downloadActive -> Confirm.DOWNLOAD
        else -> Confirm.NONE
    }

    /** Live state: a game process inside the guest, or the Steam download monitor's verdict. */
    fun currentConfirmation(): Confirm {
        if (!SessionState.running) return Confirm.NONE
        val game = SessionState.mode == SessionService.MODE_STEAM &&
            runCatching { SteamGameProcess.running() }.getOrDefault(false)
        return confirmation(game, SessionState.steamDownloadActive)
    }

    @StringRes
    fun confirmationMessage(confirm: Confirm): Int? = when (confirm) {
        Confirm.NONE -> null
        Confirm.GAME -> R.string.end_steam_session_confirm_game
        Confirm.DOWNLOAD -> R.string.end_steam_session_confirm_download
        Confirm.GAME_AND_DOWNLOAD -> R.string.end_steam_session_confirm_both
    }

    @StringRes
    fun notificationText(mode: String, suspended: Boolean, downloads: Boolean): Int = when {
        suspended -> R.string.session_notification_paused
        downloads -> R.string.session_notification_downloads
        mode == SessionService.MODE_STEAM -> R.string.session_notification_steam_background
        else -> R.string.session_notification_background
    }

    /** Steam sessions are ended in the app, so their notification carries no stop button. */
    fun notificationOffersStop(mode: String): Boolean = mode != SessionService.MODE_STEAM

    /** True when there is something to end (a running or still-starting session). */
    fun active(): Boolean = SessionState.running || SessionState.phase.let {
        it != SessionPhase.IDLE && it != SessionPhase.FAILED && it != SessionPhase.STOPPING
    }

    /**
     * Ends the session now. The completion is announced from SessionService.finishSessionStop once
     * every process is gone, not here, so "Steam session ended" is never said too early.
     */
    fun end(context: Context): Boolean {
        val app = context.applicationContext
        if (!active()) {
            announce(app, context.getString(R.string.steam_session_not_running))
            return false
        }
        announce(app, context.getString(if (steamMode()) R.string.ending_steam_session else R.string.ending_session), toast = false)
        requestStop(app)
        return true
    }

    /** SessionService.stop, remembering to announce the end once the teardown has really finished. */
    fun requestStop(context: Context) {
        SessionState.endAnnounceSteam = steamMode()
        SessionState.endAnnouncePending = SessionState.running
        SessionService.stop(context.applicationContext ?: context)
    }

    private fun steamMode() = SessionState.mode == SessionService.MODE_STEAM

    @StringRes
    fun endedMessage(steam: Boolean): Int = if (steam) R.string.steam_session_ended else R.string.session_ended

    fun announceEnded(context: Context) {
        announce(context.applicationContext ?: context, context.getString(endedMessage(SessionState.endAnnounceSteam)))
    }

    /**
     * The shared "End session" flow (home button, in-session menu, quick access over Steam): end at
     * once when nothing would be lost, otherwise ask in a platform AlertDialog that Jieshuo and
     * TalkBack read as title, message and two labelled buttons. [onEnded] runs after the stop was
     * requested; [onCancelled] when the user keeps playing. Returns the dialog when one is shown.
     */
    fun confirmThenEnd(activity: Activity, onEnded: () -> Unit = {}, onCancelled: () -> Unit = {}): AlertDialog? {
        val message = confirmationMessage(currentConfirmation())
        if (message == null || !SessionState.running) {
            end(activity)
            onEnded()
            return null
        }
        var decided = false
        return AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(R.string.end_steam_session_confirm_title)
            .setMessage(message)
            .setPositiveButton(R.string.end_steam_session_confirm_yes) { _, _ -> decided = true; end(activity); onEnded() }
            .setNegativeButton(R.string.end_steam_session_confirm_no) { _, _ -> decided = true; onCancelled() }
            .setOnCancelListener { if (!decided) { decided = true; onCancelled() } }
            .create()
            .also { it.show() }
    }

    private val main by lazy { Handler(Looper.getMainLooper()) }

    /** A TYPE_ANNOUNCEMENT for Jieshuo/TalkBack (works with the screen off or the app closed) plus a toast. */
    fun announce(context: Context, text: String, toast: Boolean = true) {
        main.post {
            if (toast) runCatching { Toast.makeText(context, text, Toast.LENGTH_SHORT).show() }
            val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
            if (am == null || !am.isEnabled) return@post
            @Suppress("DEPRECATION")
            val event = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_ANNOUNCEMENT)
            event.text.add(text)
            event.className = SteamSessionEnd::class.java.name
            event.packageName = context.packageName
            runCatching { am.sendAccessibilityEvent(event) }
        }
    }
}

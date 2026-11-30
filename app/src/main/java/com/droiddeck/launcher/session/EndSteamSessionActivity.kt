package com.droiddeck.launcher.session

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.WindowManager
import com.droiddeck.launcher.R

/**
 * Invisible host for "End Steam session" from the notification or the home screen. With nothing
 * to lose it ends the session at once; with a game or a Steam download active it shows a plain
 * platform AlertDialog first (focusable title, message and two labelled buttons, read naturally
 * by Jieshuo and TalkBack, RTL in Arabic). Shown over the lock screen so the notification action
 * works before the phone is switched off. Future Magic Deck, GPL-3.0 (DroidDeck fork).
 */
class EndSteamSessionActivity : Activity() {
    private var dialog: AlertDialog? = null

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase)
        com.droiddeck.launcher.core.AppLanguage.applyTo(this, newBase)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 27) setShowWhenLocked(true)
        else @Suppress("DEPRECATION") window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
        Log.i(TAG, "end Steam session requested from ${if (intent.getBooleanExtra(EXTRA_FROM_NOTIFICATION, false)) "the notification" else "the app"}")
        val message = SteamSessionEnd.confirmationMessage(SteamSessionEnd.currentConfirmation())
        if (message == null || !SessionState.running) {
            SteamSessionEnd.end(this)
            finish()
            return
        }
        dialog = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(R.string.end_steam_session_confirm_title)
            .setMessage(message)
            .setPositiveButton(R.string.end_steam_session_confirm_yes) { _, _ -> SteamSessionEnd.end(this) }
            .setNegativeButton(R.string.end_steam_session_confirm_no, null)
            .setOnDismissListener { finish() }
            .create()
            .also { it.show() }
    }

    override fun onDestroy() {
        dialog?.setOnDismissListener(null)
        dialog?.dismiss()
        dialog = null
        super.onDestroy()
    }

    companion object {
        private const val TAG = "EndSteamSession"
        const val EXTRA_FROM_NOTIFICATION = "com.futuremagic.deck.extra.END_FROM_NOTIFICATION"

        fun intent(context: Context, fromNotification: Boolean = false): Intent =
            Intent(context, EndSteamSessionActivity::class.java)
                .putExtra(EXTRA_FROM_NOTIFICATION, fromNotification)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
    }
}

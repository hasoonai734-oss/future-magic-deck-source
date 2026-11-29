package com.droiddeck.launcher.a11y

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager

/**
 * Future Magic Deck: short audio and haptic cues for events a blind player must not miss
 * (session ready, session ended, errors). They play even when the screen reader is busy or
 * ducked, and they use the accessibility volume stream when a screen reader is on.
 */
object A11yCues {
    private const val TAG = "A11yCues"

    enum class Cue(val tone: Int, val toneMs: Int, val pattern: LongArray) {
        STARTING(ToneGenerator.TONE_PROP_BEEP, 80, longArrayOf(0, 30)),
        READY(ToneGenerator.TONE_PROP_ACK, 160, longArrayOf(0, 40, 60, 40)),
        ENDED(ToneGenerator.TONE_PROP_PROMPT, 200, longArrayOf(0, 80)),
        ERROR(ToneGenerator.TONE_SUP_ERROR, 350, longArrayOf(0, 120, 80, 120, 80, 120)),
        TOGGLE_ON(ToneGenerator.TONE_PROP_BEEP2, 90, longArrayOf(0, 25)),
        TOGGLE_OFF(ToneGenerator.TONE_PROP_NACK, 90, longArrayOf(0, 25)),
    }

    private val main = Handler(Looper.getMainLooper())

    fun screenReaderOn(context: Context): Boolean {
        val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager ?: return false
        return am.isEnabled && am.isTouchExplorationEnabled
    }

    fun play(context: Context, cue: Cue) {
        val app = context.applicationContext
        try {
            val stream = if (screenReaderOn(app)) AudioManager.STREAM_ACCESSIBILITY else AudioManager.STREAM_NOTIFICATION
            val tone = ToneGenerator(stream, 80)
            tone.startTone(cue.tone, cue.toneMs)
            main.postDelayed({ tone.release() }, cue.toneMs + 150L)
        } catch (e: RuntimeException) {
            Log.w(TAG, "tone unavailable: ${e.message}")
        }
        vibrate(app, cue.pattern)
    }

    private fun vibrate(context: Context, pattern: LongArray) {
        val vibrator = if (Build.VERSION.SDK_INT >= 31)
            (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
        else @Suppress("DEPRECATION") (context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator)
        if (vibrator?.hasVibrator() != true) return
        runCatching { vibrator.vibrate(VibrationEffect.createWaveform(pattern, -1)) }
    }

    /**
     * Speaks [text] through whichever screen reader is running (TalkBack, Jieshuo, …). On API 33+
     * announceForAccessibility is deprecated in favour of live regions, which Compose screens use;
     * this path is for View-based screens and events that have no on-screen text.
     */
    fun announce(view: View?, text: CharSequence) {
        if (view == null || text.isEmpty() || A11yScrub.isMachineCode(text)) return
        val context = view.context
        val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager ?: return
        if (!am.isEnabled) return
        main.post {
            @Suppress("DEPRECATION")
            val event = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_ANNOUNCEMENT)
            event.text.add(text)
            event.className = view.javaClass.name
            event.packageName = context.packageName
            runCatching { view.parent?.requestSendAccessibilityEvent(view, event) ?: am.sendAccessibilityEvent(event) }
        }
    }
}

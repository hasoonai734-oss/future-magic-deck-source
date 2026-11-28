package com.droiddeck.launcher.a11y

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import com.droiddeck.launcher.R
import com.droiddeck.launcher.input.PadState
import com.droiddeck.launcher.session.SessionPrefs

/**
 * Future Magic Deck: Steam Deck style menu sounds for the player's own pad presses (move, back, select,
 * Guide, QAM), so the on-screen pad's reader can stay quiet instead of saying every button name over Orca.
 * Driven from the first pad slot's state changes; on by default (Settings → Power & startup).
 */
object PadSoundCues {
    enum class Cue { MOVE, BACK, SELECT, MENU, QAM, TOAST }

    data class Snapshot(
        val a: Boolean = false,
        val b: Boolean = false,
        val guide: Boolean = false,
        val qam: Boolean = false,
        val hatX: Int = 0,
        val hatY: Int = 0,
        val leftOut: Boolean = false,
    ) {
        companion object {
            private const val STICK_OUT = 0.55f * 0.55f

            fun of(state: PadState) = Snapshot(state.isDown(BUTTON_A), state.isDown(BUTTON_B), state.isDown(BUTTON_GUIDE),
                state.isDown(BUTTON_QAM), state.hatX(), state.hatY(), out(state.leftX, state.leftY))

            fun out(x: Float, y: Float): Boolean = x * x + y * y >= STICK_OUT
        }
    }

    private const val BUTTON_A = 0
    private const val BUTTON_B = 1
    private const val BUTTON_GUIDE = 12
    private const val BUTTON_QAM = 13
    private const val VOLUME = 0.7f

    private val lock = Any()
    private var pool: SoundPool? = null
    private val ids = mutableMapOf<Cue, Int>()
    private var last = Snapshot()
    private var appContext: Context? = null
    private var enabled = true

    @JvmStatic
    fun install(context: Context) {
        val app = context.applicationContext
        synchronized(lock) {
            appContext = app
            enabled = SessionPrefs.steamNavSounds(app)
            if (pool != null) return
            val sounds = SoundPool.Builder().setMaxStreams(2).setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build(),
            ).build()
            ids[Cue.MOVE] = sounds.load(app, R.raw.nav_move, 1)
            ids[Cue.BACK] = sounds.load(app, R.raw.nav_back, 1)
            ids[Cue.SELECT] = sounds.load(app, R.raw.nav_select, 1)
            ids[Cue.MENU] = sounds.load(app, R.raw.nav_menu, 1)
            ids[Cue.QAM] = sounds.load(app, R.raw.nav_qam, 1)
            ids[Cue.TOAST] = sounds.load(app, R.raw.nav_toast, 1)
            pool = sounds
            last = Snapshot()
        }
    }

    @JvmStatic
    fun setEnabled(on: Boolean) {
        synchronized(lock) { enabled = on }
    }

    @JvmStatic
    fun resetForTests() {
        synchronized(lock) {
            last = Snapshot()
            enabled = true
        }
    }

    /** Called by the fake-input writer after each frame of the first pad. */
    @JvmStatic
    fun onPadState(state: PadState) {
        val next = Snapshot.of(state)
        val cues: List<Cue>
        val sounds: SoundPool?
        val loaded: Map<Cue, Int>
        synchronized(lock) {
            cues = if (enabled) cuesFrom(last, next) else emptyList()
            last = next
            sounds = pool
            loaded = ids.toMap()
        }
        if (sounds == null) return
        for (cue in cues) {
            val id = loaded[cue] ?: continue
            if (id != 0) sounds.play(id, VOLUME, VOLUME, 1, 0, 1f)
        }
    }

    /** QAM wins alone; otherwise Guide, B, A in that order, then one move cue for a new D-pad or stick push. */
    fun cuesFrom(prev: Snapshot, next: Snapshot): List<Cue> {
        if (prev == next) return emptyList()
        val cues = ArrayList<Cue>(3)
        if (next.qam && !prev.qam) return listOf(Cue.QAM)
        if (next.guide && !prev.guide) cues += Cue.MENU
        if (next.b && !prev.b) cues += Cue.BACK
        if (next.a && !prev.a) cues += Cue.SELECT
        val hatHeld = next.hatX != 0 || next.hatY != 0
        val hatMoved = next.hatX != prev.hatX || next.hatY != prev.hatY
        if (hatHeld && hatMoved) cues += Cue.MOVE
        else if (next.leftOut && !prev.leftOut) cues += Cue.MOVE
        return cues
    }
}

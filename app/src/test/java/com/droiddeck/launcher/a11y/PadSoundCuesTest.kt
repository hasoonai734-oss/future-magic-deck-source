package com.droiddeck.launcher.a11y

import com.droiddeck.launcher.a11y.PadSoundCues.Cue
import com.droiddeck.launcher.a11y.PadSoundCues.Snapshot
import com.droiddeck.launcher.input.PadState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PadSoundCuesTest {
    private val idle = Snapshot()

    @Test fun unchangedStateIsSilent() = assertEquals(emptyList<Cue>(), PadSoundCues.cuesFrom(idle, idle))

    @Test fun pressesPlayOnTheEdgeOnly() {
        assertEquals(listOf(Cue.SELECT), PadSoundCues.cuesFrom(idle, Snapshot(a = true)))
        assertEquals(emptyList<Cue>(), PadSoundCues.cuesFrom(Snapshot(a = true), Snapshot(a = true, leftOut = false)))
        assertEquals(listOf(Cue.BACK), PadSoundCues.cuesFrom(idle, Snapshot(b = true)))
        assertEquals(listOf(Cue.MENU), PadSoundCues.cuesFrom(idle, Snapshot(guide = true)))
    }

    @Test fun qamWinsAlone() =
        assertEquals(listOf(Cue.QAM), PadSoundCues.cuesFrom(idle, Snapshot(a = true, qam = true, hatX = 1)))

    @Test fun dpadMovesOncePerDirection() {
        assertEquals(listOf(Cue.MOVE), PadSoundCues.cuesFrom(idle, Snapshot(hatY = 1)))
        assertEquals(emptyList<Cue>(), PadSoundCues.cuesFrom(Snapshot(hatY = 1), Snapshot(hatY = 0)))
        assertEquals(listOf(Cue.MOVE), PadSoundCues.cuesFrom(Snapshot(hatY = 1), Snapshot(hatX = 1)))
    }

    @Test fun stickPushMovesOnce() {
        assertEquals(listOf(Cue.MOVE), PadSoundCues.cuesFrom(idle, Snapshot(leftOut = true)))
        assertEquals(emptyList<Cue>(), PadSoundCues.cuesFrom(Snapshot(leftOut = true), Snapshot(leftOut = true, b = false)))
    }

    @Test fun stickThresholdIsAboutHalfway() {
        assertFalse(Snapshot.out(0.5f, 0f))
        assertTrue(Snapshot.out(0.56f, 0f))
        assertTrue(Snapshot.out(0.4f, -0.4f))
    }

    @Test fun snapshotReadsThePad() {
        val pad = PadState().apply { press(0, true); press(13, true); down = true; leftX = 0.9f }
        assertEquals(Snapshot(a = true, qam = true, hatY = 1, leftOut = true), Snapshot.of(pad))
    }
}

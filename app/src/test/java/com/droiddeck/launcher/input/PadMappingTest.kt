package com.droiddeck.launcher.input

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-logic checks of the gamepad state model and the documented Android->Linux evdev mapping
 * that PadBridge/FakeInputWriter emit into gamescope/Steam. The uinput emission itself needs the
 * native sdnative lib + mmap ring (Linux runtime) and is verified separately by code trace.
 */
class PadMappingTest {

    @Test fun padStateBitsAndHat() {
        val p = PadState()
        assertFalse(p.isDown(PadState.A))
        p.press(PadState.A, true); p.press(PadState.GUIDE, true)
        assertTrue(p.isDown(PadState.A)); assertTrue(p.isDown(PadState.GUIDE))
        assertFalse(p.isDown(PadState.B))
        p.press(PadState.A, false); assertFalse(p.isDown(PadState.A))
        // hat encoding used for ABS_HAT0X/Y
        p.right = true; assertEquals(1, p.hatX()); p.left = true; assertEquals(0, p.hatX())
        p.left = false; p.right = false; p.up = true; assertEquals(-1, p.hatY())
        p.down = true; assertEquals(0, p.hatY())
    }

    @Test fun padStateMergeKeepsStrongestStickAndButtons() {
        val a = PadState().apply { press(PadState.A, true); leftX = 0.2f; leftY = 0.2f; leftTrigger = 0.3f }
        val b = PadState().apply { press(PadState.B, true); leftX = 0.9f; leftY = 0.0f; leftTrigger = 0.7f }
        a.merge(b)
        assertTrue(a.isDown(PadState.A)); assertTrue(a.isDown(PadState.B))
        assertEquals(0.9f, a.leftX, 0f)           // stronger stick wins
        assertEquals(0.7f, a.leftTrigger, 0f)     // stronger trigger wins
    }

    /**
     * PadState button indices are the contract the writer turns into Linux evdev codes
     * (FakeInputWriter.BUTTON_MAP[index] -> BTN_*). Pin them so a reorder is caught.
     *
     * Documented emitted mapping (verified by code trace; uinput layer needs the Linux runtime):
     *   A=0->BTN_A 0x130, B=1->BTN_B 0x131, X=2->BTN_X 0x133, Y=3->BTN_Y 0x134,
     *   LB=4->BTN_TL 0x136, RB=5->BTN_TR 0x137, SELECT=6->BTN_SELECT 0x13A, START=7->BTN_START 0x13B,
     *   L3=8->BTN_THUMBL 0x13D, R3=9->BTN_THUMBR 0x13E, GUIDE=12->BTN_MODE 0x13C (Steam button).
     *   Left stick->ABS_X/ABS_Y, right stick->ABS_RX/ABS_RY, L2->ABS_BRAKE(0x0A), R2->ABS_GAS(0x09),
     *   DPAD->ABS_HAT0X/ABS_HAT0Y.
     */
    @Test fun padStateButtonIndicesAreStable() {
        assertEquals(0, PadState.A); assertEquals(1, PadState.B)
        assertEquals(2, PadState.X); assertEquals(3, PadState.Y)
        assertEquals(4, PadState.LB); assertEquals(5, PadState.RB)
        assertEquals(6, PadState.SELECT); assertEquals(7, PadState.START)
        assertEquals(8, PadState.L3); assertEquals(9, PadState.R3)
        assertEquals(12, PadState.GUIDE); assertEquals(13, PadState.QAM)
    }
}

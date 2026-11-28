package com.droiddeck.launcher.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ThermalPolicyTest {
    @Test fun steamMenusAreBigPictureOrNothing() {
        assertTrue(ThermalPolicy.steamUiFocused(null))
        assertTrue(ThermalPolicy.steamUiFocused(0))
        assertTrue(ThermalPolicy.steamUiFocused(769))
        assertFalse(ThermalPolicy.steamUiFocused(1245620))
    }

    @Test fun lowestCapWins() {
        assertEquals(0, ThermalPolicy.extraCap(false, 60, 0, false, 0))
        assertEquals(60, ThermalPolicy.extraCap(true, 60, 0, false, 0))
        assertEquals(30, ThermalPolicy.extraCap(true, 60, 0, true, 0))
        assertEquals(45, ThermalPolicy.extraCap(false, 60, 2, false, 45))
        assertEquals(30, ThermalPolicy.extraCap(false, 0, 3, false, 45))
        assertEquals(0, ThermalPolicy.combine())
    }

    @Test fun boostOnlyWhenNothingHoldsBack() {
        assertTrue(ThermalPolicy.boostAllowed(false, 1, false, 0))
        assertFalse(ThermalPolicy.boostAllowed(true, 0, false, 0))
        assertFalse(ThermalPolicy.boostAllowed(false, 2, false, 0))
        assertFalse(ThermalPolicy.boostAllowed(false, 0, true, 0))
        assertFalse(ThermalPolicy.boostAllowed(false, 0, false, 1))
    }

    @Test fun pacingUsesEvenShares() {
        assertEquals(60, ThermalPolicy.evenShare(120f, 60))
        assertEquals(40, ThermalPolicy.evenShare(120f, 45))
        assertEquals(30, ThermalPolicy.evenShare(120f, 30))
        assertEquals(0, ThermalPolicy.evenShare(60f, 60))
        assertEquals(45, ThermalPolicy.pacingLimit(45, 60, 120f))
        assertEquals(60, ThermalPolicy.pacingLimit(0, 60, 120f))
        assertEquals(90, ThermalPolicy.pacingLimit(90, 0, 120f))
    }
}

class SmartThermalControllerTest {
    @Test fun stepsDownWhenHotAndAnnouncesOnce() {
        val c = SmartThermalController()
        assertEquals(SmartThermalController.Notice.THROTTLED, c.update(0, 41f, null, 0))
        assertEquals(60, c.cap)
        assertEquals(SmartThermalController.Notice.NONE, c.update(5_000, 41f, null, 0))
        assertEquals(60, c.cap)
        c.update(20_000, 41f, null, 0); assertEquals(45, c.cap)
        c.update(40_000, 41f, null, 0); assertEquals(30, c.cap)
        c.update(60_000, 41f, null, 0); assertEquals(30, c.cap)
    }

    @Test fun recoversBelowCoolAfterAMinute() {
        val c = SmartThermalController()
        c.update(0, 40f, null, 0)
        c.update(10_000, 38f, null, 0); assertEquals(60, c.cap) // between 37 and 40: hold
        c.update(20_000, 36.5f, null, 0)
        c.update(70_000, 36.5f, null, 0); assertEquals(60, c.cap)
        c.update(80_000, 36.5f, null, 0); assertEquals(0, c.cap)
    }

    @Test fun headroomAndStatusCountAsHot() {
        assertEquals(SmartThermalController.Notice.THROTTLED, SmartThermalController().update(0, null, 0.9f, 0))
        assertEquals(SmartThermalController.Notice.THROTTLED, SmartThermalController().update(0, null, null, 2))
        val noData = SmartThermalController(); noData.update(0, null, null, 0); assertEquals(0, noData.cap)
    }

    @Test fun batteryReadingsAreSanityChecked() {
        assertEquals(36.5f, SmartThermalController.batteryCelsius(365)!!, 0.001f)
        assertNull(SmartThermalController.batteryCelsius(Int.MIN_VALUE))
        assertNull(SmartThermalController.batteryCelsius(1000))
        assertNull(SmartThermalController.headroomOrNull(Float.NaN))
        assertNull(SmartThermalController.headroomOrNull(-1f))
    }
}

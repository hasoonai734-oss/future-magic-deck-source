package com.droiddeck.launcher.session

import com.droiddeck.launcher.gpu.DeviceMode
import com.droiddeck.launcher.runtime.DesktopSwitch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Test 14: optional Steam Gaming Mode, its Tensor tuning, and the desktop download prompt. */
class GamingModeTest {
    @Test fun offChangesNothing() {
        for (mode in DeviceMode.entries) {
            val plan = GamingMode.plan(false, mode)
            assertEquals(GamingMode.Plan.OFF, plan)
            assertTrue(plan.env.isEmpty())
            assertTrue(plan.hdrAllowed)
            assertFalse(plan.forceSmartThermal)
            assertEquals(0, plan.fpsCap)
        }
    }

    @Test fun snapdragonGetsGamingModeWithoutTensorTuning() {
        val plan = GamingMode.plan(true, DeviceMode.SNAPDRAGON)
        assertEquals(listOf("DD_STEAM_GAMING_MODE=1"), plan.env)
        assertFalse(plan.tensorTuning)
        assertTrue(plan.hdrAllowed)
        assertFalse(plan.forceSmartThermal)
        assertEquals(0, plan.fpsCap)
    }

    @Test fun tensorGetsSixtyFpsNoHdrAndSmartThermal() {
        val plan = GamingMode.plan(true, DeviceMode.TENSOR)
        assertEquals(listOf("DD_STEAM_GAMING_MODE=1", "DD_STEAM_GAMING_TENSOR=1"), plan.env)
        assertTrue(plan.tensorTuning)
        assertFalse(plan.hdrAllowed)
        assertTrue(plan.forceSmartThermal)
        assertEquals(60, plan.fpsCap)
    }

    @Test fun tensorCapTakesTheTighterLimit() {
        val tensor = GamingMode.plan(true, DeviceMode.TENSOR)
        assertEquals(60, GamingMode.tensorCap(0, tensor))
        assertEquals(45, GamingMode.tensorCap(45, tensor))
        assertEquals(60, GamingMode.tensorCap(90, tensor))
        assertEquals(0, GamingMode.tensorCap(0, GamingMode.Plan.OFF))
        assertEquals(60, GamingMode.tensorCap(60, GamingMode.Plan.OFF))
    }

    @Test fun desktopDownloadIsAskedOnceAndNeverForARepair() {
        assertTrue(DesktopSwitch.needsPrompt(needDesktop = true, repair = false, confirmed = false))
        assertFalse(DesktopSwitch.needsPrompt(needDesktop = true, repair = false, confirmed = true))
        assertFalse(DesktopSwitch.needsPrompt(needDesktop = true, repair = true, confirmed = false))
        assertFalse(DesktopSwitch.needsPrompt(needDesktop = false, repair = false, confirmed = false))
    }
}

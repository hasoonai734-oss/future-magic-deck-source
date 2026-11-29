package com.droiddeck.launcher.session

import com.droiddeck.launcher.gpu.DeviceMode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** Test 15: a running session keeps the Gaming Mode plan it started with. */
@RunWith(RobolectricTestRunner::class)
class GamingModeSessionTest {
    private val context get() = RuntimeEnvironment.getApplication()

    @After fun tearDown() = GamingMode.endSession()

    @Test fun aChangedSettingWaitsForTheNextSession() {
        SessionPrefs.setSteamGamingMode(context, true)
        SessionPrefs.setDeviceMode(context, DeviceMode.TENSOR)
        val started = GamingMode.beginSession(true, GamingMode.plan(context))
        assertEquals(60, started.fpsCap)
        SessionPrefs.setSteamGamingMode(context, false)
        SessionPrefs.setDeviceMode(context, DeviceMode.SNAPDRAGON)
        assertEquals(started, GamingMode.current(context))
        assertTrue(GamingMode.smartThermal(context))
        GamingMode.endSession()
        assertEquals(GamingMode.Plan.OFF, GamingMode.current(context))
        assertFalse(GamingMode.smartThermal(context))
    }

    @Test fun nonSteamSessionsRunWithoutGamingMode() {
        SessionPrefs.setSteamGamingMode(context, true)
        SessionPrefs.setDeviceMode(context, DeviceMode.TENSOR)
        val plan = GamingMode.beginSession(false, GamingMode.plan(context))
        assertEquals(GamingMode.Plan.OFF, plan)
        assertEquals(GamingMode.Plan.OFF, GamingMode.current(context))
        assertTrue(GamingMode.current(context).hdrAllowed)
    }

    @Test fun noSessionMeansThePlanFromSettings() {
        assertNull(GamingMode.sessionPlan)
        SessionPrefs.setSteamGamingMode(context, true)
        SessionPrefs.setDeviceMode(context, DeviceMode.SNAPDRAGON)
        assertEquals(GamingMode.plan(true, DeviceMode.SNAPDRAGON), GamingMode.current(context))
    }
}

package com.droiddeck.launcher.gpu

import com.droiddeck.launcher.session.SessionPrefs
import com.droiddeck.launcher.session.ThermalPolicy
import androidx.test.core.app.ApplicationProvider
import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Future Magic Deck Test 13: Tensor device mode (opt-in, never automatic). */
@RunWith(RobolectricTestRunner::class)
class TensorModeTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test fun modeParsesAndDefaultsToSnapdragon() {
        assertEquals(DeviceMode.SNAPDRAGON, DeviceMode.DEFAULT)
        assertEquals(DeviceMode.TENSOR, DeviceMode.parse(" Tensor "))
        assertEquals(DeviceMode.SNAPDRAGON, DeviceMode.parse(null))
        assertEquals(DeviceMode.SNAPDRAGON, DeviceMode.parse("exynos"))
    }

    @Test fun probeFindsTensorGenerationsFromSocDeviceOrFingerprint() {
        assertEquals(TensorGeneration.G1_MALI_G78, DeviceModeProbe.generation(soc = "GS101"))
        assertEquals(TensorGeneration.G1_MALI_G78, DeviceModeProbe.generation(device = "oriole"))
        assertEquals(TensorGeneration.G4_MALI_G715, DeviceModeProbe.generation(fingerprint = "google/tokay/tokay:15/AP4A/123:user/release-keys"))
        assertEquals(TensorGeneration.G5_PVR_DXT, DeviceModeProbe.generation(device = "frankel"))
        assertEquals(TensorGeneration.UNKNOWN, DeviceModeProbe.generation(hardware = "qcom", manufacturer = "Samsung"))
    }

    @Test fun recommendationIsOnlyASuggestion() {
        assertEquals(DeviceMode.TENSOR, DeviceModeProbe.recommended(soc = "gs201"))
        assertEquals(DeviceMode.SNAPDRAGON, DeviceModeProbe.recommended(hardware = "qcom", board = "kalama"))
        assertNull(DeviceModeProbe.recommended(hardware = "mt6985", manufacturer = "Xiaomi"))
        // Nothing switches by itself: the saved mode stays the default after probing.
        DeviceModeProbe.fromBuild()
        assertEquals(DeviceMode.SNAPDRAGON, SessionPrefs.deviceMode(context))
    }

    @Test fun snapdragonModeChangesNothing() {
        val plan = TensorMitigations.plan(DeviceMode.SNAPDRAGON, TensorGeneration.G4_MALI_G715, 4096, 8, 12000)
        assertEquals(TensorMitigations.TensorPlan.INACTIVE, plan)
        assertTrue(TensorMitigations.environment(plan).isEmpty())
        assertEquals("", SessionPrefs.effectiveGameCpus(context))
        assertFalse(SessionPrefs.tensorPlan(context).active)
    }

    @Test fun tensorPlanCapsCachesAndNeverPicksTurnip() {
        val plan = TensorMitigations.plan(DeviceMode.TENSOR, TensorGeneration.G4_MALI_G715, 4096, 8, 8000)
        assertTrue(plan.active)
        assertEquals(TensorMitigations.THERMAL_GAME_CAP, plan.thermalGameCap)
        assertEquals(TensorMitigations.SHADER_CACHE_8GB, plan.environment["MESA_SHADER_CACHE_MAX_SIZE"])
        assertEquals("4,5,6,7", plan.gameCpus)
        assertFalse(plan.preferBox64)
        for (gen in TensorGeneration.entries) {
            assertTrue(TensorMitigations.driverChain(gen).none { TensorMitigations.isTurnipKey(it) })
        }
        assertEquals(listOf<String?>(null), TensorMitigations.driverChain(TensorGeneration.G5_PVR_DXT))
        assertTrue(TensorMitigations.isTurnipKey("nad:turnip-25"))
        assertFalse(TensorMitigations.isTurnipKey(DriverPairs.NAD_MALI_KBASE))
    }

    @Test fun sixteenKilobytePagesPreferBox64() {
        val plan = TensorMitigations.plan(DeviceMode.TENSOR, TensorGeneration.G5_PVR_DXT, 16384, 8, 16000)
        assertEquals(TensorMitigations.PageSizeCheck.WARN_16K, plan.pageSize)
        assertTrue(plan.preferBox64)
        assertEquals(com.droiddeck.launcher.core.GameEnvironment.EMU_BOX64, plan.environment[com.droiddeck.launcher.core.GameEnvironment.EMU])
        assertTrue(plan.dxvkConfig.contains("d3d9.forceSingleSample = True"))
    }

    @Test fun theUsersValuesAlwaysWin() {
        val merged = TensorMitigations.underlay(mapOf("PULSE_LATENCY_MSEC" to "30", "OTHER" to "x"), mapOf("PULSE_LATENCY_MSEC" to "60", "NEW" to "1"))
        assertEquals("30", merged["PULSE_LATENCY_MSEC"])
        assertEquals("1", merged["NEW"])
        assertEquals("dxvk.hud = fps; dxvk.numCompilerThreads = 2", TensorMitigations.mergeDxvk("dxvk.hud = fps", "dxvk.numCompilerThreads = 2"))
        assertEquals("dxvk.numCompilerThreads = 4", TensorMitigations.mergeDxvk("dxvk.numCompilerThreads = 4", "dxvk.numCompilerThreads = 2"))
    }

    @Test fun tensorCapJoinsTheOtherHeatCaps() {
        assertEquals(60, ThermalPolicy.extraCap(false, 60, 0, false, 0, 60))
        assertEquals(30, ThermalPolicy.extraCap(false, 60, 0, true, 0, 60))
        assertEquals(0, ThermalPolicy.extraCap(false, 60, 0, false, 0))
    }

    @Test fun tensorModeUsesPerformanceCoresUnlessThePlayerChoseSome() {
        SessionPrefs.setDeviceMode(context, DeviceMode.TENSOR)
        assertTrue(SessionPrefs.tensorPlan(context).active)
        assertEquals(DeviceMode.TENSOR, SessionPrefs.deviceMode(context))
        SessionPrefs.setDeviceMode(context, DeviceMode.SNAPDRAGON)
        assertFalse(SessionPrefs.tensorPlan(context).active)
    }

    @Test fun socNamesKnowTensor() {
        assertEquals("Google Tensor G4", SocNames.name("GS401", ""))
    }
}

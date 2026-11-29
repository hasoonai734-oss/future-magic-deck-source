package com.droiddeck.launcher.gpu

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Future Magic Deck Test 20: Tensor G5/G6 (PowerVR DXT / CXTP) are told apart from Tensor Mali by SoC, GPU
 * renderer string and Vulkan vendor 0x1010; the values come from vulkan.gpuinfo.org reports #51806 and #53788.
 */
class TensorPowerVrTest {
    private val g5Vulkan = mapOf("vendor_id" to "0x1010", "device_id" to "0x71061212",
        "device" to "PowerVR D-Series DXT-48-1536 MC1", "driver_version" to "1.662.3024")
    private val g6Vulkan = mapOf("vendor_id" to "0x1010", "device_id" to "0x70061042",
        "device" to "PowerVR C-Series CXTP-48-1536 MC1", "driver_version" to "1.677.310")

    @Test fun vulkanIdsFromGpuinfoPickTheGeneration() {
        assertEquals(TensorGeneration.G5_PVR_DXT, DeviceModeProbe.vulkanGeneration("0x1010", "0x71061212", ""))
        assertEquals(TensorGeneration.G6_PVR_CXTP, DeviceModeProbe.vulkanGeneration("0x1010", "0x70061042", ""))
        assertEquals(TensorGeneration.G6_PVR_CXTP, DeviceModeProbe.vulkanGeneration("4112", "1879445570", null))
        // Renderer string alone (GLES / Vulkan device name) when the ID is new.
        assertEquals(TensorGeneration.G5_PVR_DXT, DeviceModeProbe.vulkanGeneration("0x1010", "0x7", "PowerVR D-Series DXT-48-1536 MC1"))
        assertEquals(TensorGeneration.G6_PVR_CXTP, DeviceModeProbe.vulkanGeneration("0x1010", "0x7", "PowerVR C-Series CXTP-48-1536 MC1"))
        assertEquals(TensorGeneration.PVR_UNKNOWN, DeviceModeProbe.vulkanGeneration("0x1010", "0x7", "PowerVR B-Series BXM-8-256"))
        assertEquals(TensorGeneration.MALI_UNKNOWN, DeviceModeProbe.vulkanGeneration("0x13b5", "0x92020010", "Mali-G715"))
        // Qualcomm and other vendors say nothing, so the Build answer stands (Snapdragon unchanged).
        assertNull(DeviceModeProbe.vulkanGeneration("0x5143", "0x43050a01", "Adreno (TM) 750"))
        assertNull(DeviceModeProbe.vulkanGeneration("", "", ""))
    }

    @Test fun malibuIsNotReadAsMali() {
        assertEquals(TensorGeneration.G6_PVR_CXTP, DeviceModeProbe.generation(board = "malibu", manufacturer = "Google"))
        assertEquals(TensorGeneration.G6_PVR_CXTP, DeviceModeProbe.generation(hardware = "malibu", gpuName = "PowerVR C-Series CXTP-48-1536 MC1"))
        // Unknown Google board with a PowerVR renderer: never Mali.
        val gen = DeviceModeProbe.generation(board = "malibuplus", manufacturer = "Google", gpuName = "PowerVR C-Series CXTP-48-1536 MC1")
        assertEquals(TensorGeneration.G6_PVR_CXTP, gen)
        assertFalse(TensorMitigations.isMali(DeviceModeProbe.generation(board = "malibuplus", manufacturer = "Google")))
    }

    @Test fun rendererStringsWithoutCodenames() {
        assertEquals(TensorGeneration.G5_PVR_DXT, DeviceModeProbe.generation(manufacturer = "Google", gpuName = "PowerVR D-Series DXT-48-1536 MC1"))
        assertEquals(TensorGeneration.G6_PVR_CXTP, DeviceModeProbe.generation(manufacturer = "Google", gpuName = "PowerVR C-Series CXTP-48-1536 MC1"))
        assertEquals(TensorGeneration.MALI_UNKNOWN, DeviceModeProbe.generation(manufacturer = "Google", gpuName = "Mali-G715"))
    }

    @Test fun theVulkanGpuWinsOverAMisleadingBuildName() {
        // A Mali-era codename but the driver is PowerVR CXTP: PowerVR path.
        assertEquals(TensorGeneration.G6_PVR_CXTP, DeviceModeProbe.generation(device = "tokay", manufacturer = "Google",
            vulkanVendorId = "0x1010", vulkanDeviceId = "0x70061042"))
        // A G5 board token but the Vulkan GPU is Arm: Mali path.
        assertEquals(TensorGeneration.MALI_UNKNOWN, DeviceModeProbe.generation(soc = "GS501", manufacturer = "Google",
            vulkanVendorId = "0x13B5", vulkanDeviceId = "0x1"))
        // Agreement keeps the precise Build generation.
        assertEquals(TensorGeneration.G3_MALI_G715, DeviceModeProbe.generation(device = "shiba", manufacturer = "Google",
            vulkanVendorId = "0x13B5", vulkanDeviceId = "0x1", vulkanDeviceName = "Mali-G715"))
        assertEquals(TensorGeneration.G5_PVR_DXT, DeviceModeProbe.generation(device = "frankel", manufacturer = "Google",
            vulkanVendorId = "0x1010", vulkanDeviceId = "0x9", vulkanDeviceName = "PowerVR Rogue"))
    }

    @Test fun nonGooglePowerVrAndSnapdragonAreUnchanged() {
        // MediaTek phone with a PowerVR GPU is not a Tensor.
        assertEquals(TensorGeneration.UNKNOWN, DeviceModeProbe.generation(hardware = "mt6765", manufacturer = "Xiaomi",
            vulkanVendorId = "0x1010", vulkanDeviceId = "0x22102054", vulkanDeviceName = "PowerVR Rogue GE8320"))
        assertEquals(TensorGeneration.UNKNOWN, DeviceModeProbe.generation(hardware = "qcom", board = "kalama", manufacturer = "samsung",
            vulkanVendorId = "0x5143", vulkanDeviceId = "0x43050a01", vulkanDeviceName = "Adreno (TM) 740"))
        assertEquals(DeviceMode.SNAPDRAGON, DeviceModeProbe.recommended(hardware = "qcom", board = "kalama", manufacturer = "samsung",
            vulkanVendorId = "0x5143", vulkanDeviceId = "0x43050a01", vulkanDeviceName = "Adreno (TM) 740"))
        assertEquals(DeviceMode.TENSOR, DeviceModeProbe.recommended(manufacturer = "Google", vulkanVendorId = "0x1010",
            vulkanDeviceId = "0x71061212"))
    }

    @Test fun pvrPlanKeepsBcDecodeNoDxrAndConservativeLevels() {
        for (gen in listOf(TensorGeneration.G5_PVR_DXT, TensorGeneration.G6_PVR_CXTP)) {
            val plan = TensorMitigations.plan(DeviceMode.TENSOR, gen, 4096L, 8, 12_000, 36, g6Vulkan.getValue("driver_version"))
            assertEquals(listOf<String?>(null), TensorMitigations.driverChain(gen))
            assertEquals("nodxr,single_queue", plan.environment["VKD3D_CONFIG"])
            assertEquals("11_0", plan.environment["VKD3D_FEATURE_LEVEL"])
            assertTrue(plan.dxvkConfig.contains("d3d11.maxFeatureLevel = 11_0"))
            assertTrue(plan.applied.any { it.id == "pvr-bc-decode" && it.source.contains("gpuinfo") })
            assertTrue(plan.unfixed.any { it.id == "pvr-missing-features" })
            // Speculative items are never applied.
            assertTrue(plan.applied.none { it.speculative })
            assertTrue(plan.unfixed.any { it.id == "pvr-d3d11-11_1" && it.speculative && !it.fixedInMode })
            assertTrue(plan.unfixed.none { it.id == "pvr-old-driver" })
        }
    }

    @Test fun oldPowerVrDriversAreFlagged() {
        assertTrue(TensorMitigations.pvrDriverOutdated("1.602.400"))
        assertTrue(TensorMitigations.pvrDriverOutdated("1.634.2906"))
        assertFalse(TensorMitigations.pvrDriverOutdated("1.662.3024"))
        assertFalse(TensorMitigations.pvrDriverOutdated("1.677.310"))
        assertFalse(TensorMitigations.pvrDriverOutdated(""))
        assertFalse(TensorMitigations.pvrDriverOutdated("26.1@6967606"))
        val plan = TensorMitigations.plan(DeviceMode.TENSOR, TensorGeneration.G5_PVR_DXT, 4096L, 8, 12_000, 36, "1.602.400")
        assertTrue(plan.unfixed.any { it.id == "pvr-old-driver" && it.summary.contains("1.602.400") })
    }

    @Test fun maliAndSnapdragonPlansAreUnchanged() {
        val mali = TensorMitigations.plan(DeviceMode.TENSOR, TensorGeneration.G3_MALI_G715, 4096L, 9, 8000, 35, "1.602.400")
        assertEquals("11_1", mali.environment["VKD3D_FEATURE_LEVEL"])
        assertEquals("6_2", mali.environment["VKD3D_SHADER_MODEL"])
        assertTrue(mali.applied.none { it.id.startsWith("pvr-") })
        assertTrue(mali.unfixed.none { it.id.startsWith("pvr-") })
        assertEquals(TensorMitigations.TensorPlan.INACTIVE,
            TensorMitigations.plan(DeviceMode.SNAPDRAGON, TensorGeneration.G5_PVR_DXT, 4096L, 8, 12_000, 36, "1.602.400"))
    }

    @Test fun userVisibleNamesSayFutureMagicDeck() {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle").isFile || File(it, "settings.gradle.kts").isFile }
        val en = File(root, "app/src/main/res/values/strings.xml").readText()
        val ar = File(root, "app/src/main/res/values-ar/strings.xml").readText()
        val visible = Regex("<string name=\"([^\"]+)\">([^<]*)</string>")
        for (text in listOf(en, ar)) {
            val bad = visible.findAll(text).filter { "DroidDeck" in it.groupValues[2] && it.groupValues[1] != "about_attribution" }.toList()
            assertTrue("user-visible DroidDeck: " + bad.map { it.groupValues[1] }, bad.isEmpty())
        }
        assertTrue(en.contains("Based on DroidDeck, GPL-3.0"))
        assertTrue(ar.contains("مبني على DroidDeck"))
        assertTrue(ar.contains("فيوتشر ماجيك ديك"))
        val java = File(root, "app/src/main/java/com/droiddeck/launcher")
        val checks = mapOf(
            "stores/xbox/XboxNativePlayerActivity.kt" to "The stream ended while Future Magic Deck was in the background",
            "session/BootMovieLibrary.kt" to "Future Magic Deck · 30 fps",
            "session/SessionTerminal.kt" to "Future Magic Deck Linux shell",
            "core/WirelessAdbFix.kt" to "pairingCode, \"Future Magic Deck\"",
            "gpu/DeviceInfo.kt" to "Drivers Future Magic Deck uses",
            "ui/UpdatesPage.kt" to "append(\"Future Magic Deck \")",
        )
        for ((file, expected) in checks) assertTrue(file, File(java, file).readText().contains(expected))
    }
}

/** Test 20: [DeviceModeProbe.fromDevice] reads Build, so it runs under Robolectric. */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class TensorPowerVrProbeTest {
    private val g5Vulkan = mapOf("vendor_id" to "0x1010", "device_id" to "0x71061212",
        "device" to "PowerVR D-Series DXT-48-1536 MC1", "driver_version" to "1.662.3024")

    @Test fun fromDeviceUsesTheProbedVulkanMapOnlyWhenPresent() {
        assertTrue(DeviceModeProbe.fromDevice(vulkan = null) === DeviceModeProbe.fromBuild())
        assertTrue(DeviceModeProbe.fromDevice(vulkan = mapOf("error" to "no Vulkan loader")) === DeviceModeProbe.fromBuild())
        // Robolectric's Build is not a Google phone, so the Vulkan GPU alone does not make it Tensor.
        val probe = DeviceModeProbe.fromDevice(vulkan = g5Vulkan)
        assertTrue(probe.generation == TensorGeneration.UNKNOWN || probe.generation == TensorGeneration.G5_PVR_DXT)
        assertTrue(DeviceModeProbe.fromDevice(vulkan = g5Vulkan) === probe)
    }

}

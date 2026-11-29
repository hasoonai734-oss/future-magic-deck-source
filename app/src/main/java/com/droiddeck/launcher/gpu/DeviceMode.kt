package com.droiddeck.launcher.gpu

import android.os.Build

/**
 * Future Magic Deck device profile. This is not a separate app or product flavor.
 * Snapdragon mode is the default and keeps the current Adreno/Turnip path unchanged.
 * Tensor mode is an opt-in experimental profile for Google Pixel phones. It is never
 * applied automatically; [DeviceModeProbe.recommended] is a suggestion only.
 */
enum class DeviceMode(val key: String) {
    SNAPDRAGON("snapdragon"),
    TENSOR("tensor");

    companion object {
        val DEFAULT = SNAPDRAGON

        fun parse(raw: String?): DeviceMode =
            entries.firstOrNull { it.key.equals(raw?.trim(), ignoreCase = true) } ?: DEFAULT
    }
}

/** Known Tensor generations, used to pick drivers, affinity and DXVK/VKD3D limits. */
enum class TensorGeneration {
    G1_MALI_G78,
    G2_MALI_G710,
    G3_MALI_G715,
    G4_MALI_G715,
    G5_PVR_DXT,
    G6_PVR_CXTP,
    MALI_UNKNOWN,
    PVR_UNKNOWN,
    UNKNOWN,
}

object DeviceModeProbe {
    // Board/hardware codenames and SoC model numbers. Pixel 5 and earlier are Snapdragon and must
    // not match. "zuma" is checked after "zumapro".
    private val TENSOR_SOC = listOf(
        "gs101" to TensorGeneration.G1_MALI_G78,
        "s5p9845" to TensorGeneration.G1_MALI_G78,
        "whitechapel" to TensorGeneration.G1_MALI_G78,
        "gs201" to TensorGeneration.G2_MALI_G710,
        "s5p9855" to TensorGeneration.G2_MALI_G710,
        "cloudripper" to TensorGeneration.G2_MALI_G710,
        "gs301" to TensorGeneration.G3_MALI_G715,
        "s5p9865" to TensorGeneration.G3_MALI_G715,
        "gs401" to TensorGeneration.G4_MALI_G715,
        "s5p9875" to TensorGeneration.G4_MALI_G715,
        "zumapro" to TensorGeneration.G4_MALI_G715,
        "zuma" to TensorGeneration.G3_MALI_G715,
        "gs501" to TensorGeneration.G5_PVR_DXT,
        "laguna" to TensorGeneration.G5_PVR_DXT,
        "gs601" to TensorGeneration.G6_PVR_CXTP,
        "malibu" to TensorGeneration.G6_PVR_CXTP,
    )

    // Device / product names for Tensor Pixels. Earlier Snapdragon Pixels (redfin, barbet, …) are omitted.
    private val TENSOR_DEVICES = mapOf(
        // Pixel 6 / 6 Pro / 6a — Tensor G1, Mali-G78
        "oriole" to TensorGeneration.G1_MALI_G78,
        "raven" to TensorGeneration.G1_MALI_G78,
        "bluejay" to TensorGeneration.G1_MALI_G78,
        // Pixel 7 / 7 Pro / 7a / Fold / Tablet — Tensor G2, Mali-G710
        "panther" to TensorGeneration.G2_MALI_G710,
        "cheetah" to TensorGeneration.G2_MALI_G710,
        "lynx" to TensorGeneration.G2_MALI_G710,
        "felix" to TensorGeneration.G2_MALI_G710,
        "tangorpro" to TensorGeneration.G2_MALI_G710,
        // Pixel 8 / 8 Pro / 8a — Tensor G3, Mali-G715
        "shiba" to TensorGeneration.G3_MALI_G715,
        "husky" to TensorGeneration.G3_MALI_G715,
        "akita" to TensorGeneration.G3_MALI_G715,
        // Pixel 9 family and 10a — Tensor G4, Mali-G715
        "tokay" to TensorGeneration.G4_MALI_G715,
        "caiman" to TensorGeneration.G4_MALI_G715,
        "komodo" to TensorGeneration.G4_MALI_G715,
        "comet" to TensorGeneration.G4_MALI_G715,
        "tegu" to TensorGeneration.G4_MALI_G715,
        // Pixel 10 family — Tensor G5, PowerVR DXT (not 10a)
        "frankel" to TensorGeneration.G5_PVR_DXT,
        "blazer" to TensorGeneration.G5_PVR_DXT,
        "mustang" to TensorGeneration.G5_PVR_DXT,
        "rango" to TensorGeneration.G5_PVR_DXT,
        // Pixel 11 family — Tensor G6, PowerVR CXTP
        "cubs" to TensorGeneration.G6_PVR_CXTP,
        "yogi" to TensorGeneration.G6_PVR_CXTP,
        "grizzly" to TensorGeneration.G6_PVR_CXTP,
    )

    private val SNAPDRAGON_MARKERS = listOf(
        "qcom", "qualcomm", "sm8150", "sm8250", "sm8350", "sm8450", "sm8475",
        "sm8550", "sm8650", "sm8750", "sm8850", "sm8975", "lahaina", "taro",
        "cape", "kalama", "pineapple", "sun", "kona", "msmnile", "waipio",
    )

    /**
     * Test 17: Snapdragon codenames are whole words only. Plain substrings matched "sun" inside "samsung", so
     * an Exynos (Mali) Galaxy was suggested Snapdragon mode, whose Turnip driver has no device there.
     */
    internal fun hasWord(text: String, word: String): Boolean =
        Regex("(^|[^a-z0-9])" + Regex.escape(word) + "([^a-z0-9]|$)").containsMatchIn(text)

    fun haystack(vararg parts: String): String = parts.joinToString(" ") { it.trim().lowercase() }

    /** Vulkan vendor IDs (VkPhysicalDeviceProperties.vendorID). */
    const val VENDOR_IMAGINATION = 0x1010
    const val VENDOR_ARM = 0x13B5
    const val VENDOR_QUALCOMM = 0x5143

    /**
     * Test 20: Vulkan device IDs of the Pixel PowerVR GPUs, from vulkan.gpuinfo.org reports
     * #41603…#51806 (Pixel 10 family, "PowerVR D-Series DXT-48-1536 MC1") and #51161/#51646/#53788
     * (Pixel 11 family, "PowerVR C-Series CXTP-48-1536 MC1"), drivers 1.602.400 to 1.677.310.
     */
    const val DEVICE_ID_DXT_48_1536 = 0x71061212L
    const val DEVICE_ID_CXTP_48_1536 = 0x70061042L

    /** "0x1010", "4112" or "" → the number, or null. */
    internal fun parseId(raw: String?): Long? {
        val t = raw?.trim()?.lowercase().orEmpty()
        if (t.isEmpty()) return null
        return if (t.startsWith("0x")) t.substring(2).toLongOrNull(16) else t.toLongOrNull()
    }

    /**
     * What the Vulkan device itself says, or null when it says nothing about PowerVR or Mali.
     * Only Imagination (0x1010) and Arm (0x13B5) are classified; every other vendor (Qualcomm, …)
     * returns null so the Build-based answer stands and Snapdragon behaviour is unchanged.
     */
    fun vulkanGeneration(vendorId: String?, deviceId: String?, deviceName: String?): TensorGeneration? {
        val vendor = parseId(vendorId)
        val device = parseId(deviceId)
        val name = deviceName?.lowercase().orEmpty()
        val pvrName = "powervr" in name
        val maliName = hasWord(name, "mali") || name.startsWith("mali-")
        return when {
            vendor == VENDOR_IMAGINATION.toLong() || (vendor == null && pvrName) -> when {
                device == DEVICE_ID_DXT_48_1536 -> TensorGeneration.G5_PVR_DXT
                device == DEVICE_ID_CXTP_48_1536 -> TensorGeneration.G6_PVR_CXTP
                hasWord(name, "d-series") || Regex("(^|[^a-z])dxt-").containsMatchIn(name) -> TensorGeneration.G5_PVR_DXT
                hasWord(name, "c-series") || Regex("(^|[^a-z])cxtp?-").containsMatchIn(name) -> TensorGeneration.G6_PVR_CXTP
                else -> TensorGeneration.PVR_UNKNOWN
            }
            vendor == VENDOR_ARM.toLong() || (vendor == null && maliName) -> TensorGeneration.MALI_UNKNOWN
            else -> null
        }
    }

    fun generation(
        hardware: String = "",
        board: String = "",
        device: String = "",
        manufacturer: String = "",
        model: String = "",
        soc: String = "",
        fingerprint: String = "",
        gpuName: String = "",
        vulkanVendorId: String = "",
        vulkanDeviceId: String = "",
        vulkanDeviceName: String = "",
    ): TensorGeneration {
        // Test 22 (K2): the Rust port answers when libfmd_core is loaded; Kotlin below is the fallback.
        com.droiddeck.launcher.core.FmdCore.deviceProbe(
            listOf(hardware, board, device, manufacturer, model, soc, fingerprint, gpuName, vulkanVendorId, vulkanDeviceId, vulkanDeviceName),
        )?.let { (g, _) -> TensorGeneration.entries.getOrNull(g)?.let { return it } }
        return generationKotlin(hardware, board, device, manufacturer, model, soc, fingerprint, gpuName,
            vulkanVendorId, vulkanDeviceId, vulkanDeviceName)
    }

    internal fun generationKotlin(
        hardware: String = "",
        board: String = "",
        device: String = "",
        manufacturer: String = "",
        model: String = "",
        soc: String = "",
        fingerprint: String = "",
        gpuName: String = "",
        vulkanVendorId: String = "",
        vulkanDeviceId: String = "",
        vulkanDeviceName: String = "",
    ): TensorGeneration {
        val fromBuild = buildGeneration(hardware, board, device, manufacturer, model, soc, fingerprint, gpuName)
        val vk = vulkanGeneration(vulkanVendorId, vulkanDeviceId, vulkanDeviceName) ?: return fromBuild
        // Test 20: the GPU the driver reports wins over Build names when the two disagree on the family
        // (a G5/G6 board token with an Arm GPU, or a Mali-era codename with a PowerVR GPU).
        val google = "google" in manufacturer.lowercase() || "google/" in fingerprint.lowercase() ||
            fromBuild != TensorGeneration.UNKNOWN
        if (!google) return fromBuild
        return when {
            TensorMitigations.isPowerVr(vk) -> when {
                vk != TensorGeneration.PVR_UNKNOWN -> vk
                TensorMitigations.isPowerVr(fromBuild) -> fromBuild
                else -> TensorGeneration.PVR_UNKNOWN
            }
            TensorMitigations.isMali(vk) -> if (TensorMitigations.isMali(fromBuild)) fromBuild else TensorGeneration.MALI_UNKNOWN
            else -> fromBuild
        }
    }

    private fun buildGeneration(
        hardware: String,
        board: String,
        device: String,
        manufacturer: String,
        model: String,
        soc: String,
        fingerprint: String,
        gpuName: String,
    ): TensorGeneration {
        val text = haystack(hardware, board, device, manufacturer, model, soc, fingerprint, gpuName)
        // Test 20: whole words, so "malibu" (G6) is never read as "mali" and a codename inside
        // another word does not match.
        for ((token, gen) in TENSOR_SOC) {
            if (hasWord(text, token)) return gen
        }
        val product = device.trim().lowercase().substringBefore(':')
        TENSOR_DEVICES[product]?.let { return it }
        // Fingerprint device slot: google/tokay/tokay:…
        Regex("""google/([a-z0-9]+)""").findAll(fingerprint.lowercase()).forEach { match ->
            TENSOR_DEVICES[match.groupValues[1]]?.let { return it }
        }
        val gpu = gpuName.lowercase()
        val mali = hasWord(gpu, "mali") || hasWord(text, "mali") || Regex("(^|[^a-z0-9])mali-").containsMatchIn(text)
        val pvr = "powervr" in text || Regex("(^|[^a-z0-9])(dxt|cxtp?)-[0-9]").containsMatchIn(text)
        val google = "google" in manufacturer.lowercase() || "google/" in fingerprint.lowercase()
        return when {
            pvr && (Regex("(^|[^a-z0-9])dxt").containsMatchIn(text) || hasWord(text, "d-series")) -> TensorGeneration.G5_PVR_DXT
            pvr && (Regex("(^|[^a-z0-9])cxt").containsMatchIn(text) || hasWord(text, "c-series")) -> TensorGeneration.G6_PVR_CXTP
            pvr && google -> TensorGeneration.PVR_UNKNOWN
            mali && google -> TensorGeneration.MALI_UNKNOWN
            else -> TensorGeneration.UNKNOWN
        }
    }

    /**
     * A recommendation only. Callers must not apply this automatically.
     * Returns null when the SoC cannot be classified with confidence.
     */
    fun recommended(
        hardware: String = "",
        board: String = "",
        device: String = "",
        manufacturer: String = "",
        model: String = "",
        soc: String = "",
        fingerprint: String = "",
        gpuName: String = "",
        vulkanVendorId: String = "",
        vulkanDeviceId: String = "",
        vulkanDeviceName: String = "",
    ): DeviceMode? {
        com.droiddeck.launcher.core.FmdCore.deviceProbe(
            listOf(hardware, board, device, manufacturer, model, soc, fingerprint, gpuName, vulkanVendorId, vulkanDeviceId, vulkanDeviceName),
        )?.let { (_, r) ->
            when (r) {
                -1 -> return null
                0 -> return DeviceMode.SNAPDRAGON
                1 -> return DeviceMode.TENSOR
            }
        }
        return recommendedKotlin(hardware, board, device, manufacturer, model, soc, fingerprint, gpuName,
            vulkanVendorId, vulkanDeviceId, vulkanDeviceName)
    }

    internal fun recommendedKotlin(
        hardware: String = "",
        board: String = "",
        device: String = "",
        manufacturer: String = "",
        model: String = "",
        soc: String = "",
        fingerprint: String = "",
        gpuName: String = "",
        vulkanVendorId: String = "",
        vulkanDeviceId: String = "",
        vulkanDeviceName: String = "",
    ): DeviceMode? {
        val gen = generationKotlin(hardware, board, device, manufacturer, model, soc, fingerprint, gpuName,
            vulkanVendorId, vulkanDeviceId, vulkanDeviceName)
        if (gen != TensorGeneration.UNKNOWN) return DeviceMode.TENSOR
        val text = haystack(hardware, board, device, manufacturer, model, soc, fingerprint, gpuName)
        if (SNAPDRAGON_MARKERS.any { hasWord(text, it) }) return DeviceMode.SNAPDRAGON
        return null
    }

    /** Build values do not change while the app runs; the plain probe is read once (Test 17). */
    private val buildProbe: Probe by lazy { probeBuild("") }

    fun fromBuild(gpuName: String = ""): Probe = if (gpuName.isEmpty()) buildProbe else probeBuild(gpuName)

    @Volatile private var vulkanProbe: Pair<Map<String, String>, Probe>? = null

    /**
     * Test 20: Build values plus the Vulkan device the app already probed (vendor 0x1010 / 0x13B5,
     * device ID and name), so a Pixel 10/11 PowerVR is told apart from a Tensor Mali even when Build
     * names are unknown. Falls back to [fromBuild] until [VulkanInfo] has run; never probes itself.
     */
    fun fromDevice(gpuName: String = "", vulkan: Map<String, String>? = VulkanInfo.cachedOrNull()): Probe {
        if (vulkan == null || vulkan["vendor_id"].isNullOrEmpty()) return fromBuild(gpuName)
        if (gpuName.isEmpty()) vulkanProbe?.let { (map, probe) -> if (map === vulkan) return probe }
        val probe = probeBuild(gpuName, vulkan)
        if (gpuName.isEmpty()) vulkanProbe = vulkan to probe
        return probe
    }

    private fun probeBuild(gpuName: String, vulkan: Map<String, String>? = null): Probe {
        // 0.7.11: SocNames.model() also reads ro.soc.model and the vendor props, not only Build.SOC_MODEL.
        val soc = runCatching { com.droiddeck.launcher.gpu.SocNames.model() }.getOrDefault("").ifEmpty {
            if (Build.VERSION.SDK_INT >= 31 && Build.SOC_MODEL != Build.UNKNOWN) Build.SOC_MODEL else ""
        }
        val vendor = vulkan?.get("vendor_id").orEmpty()
        val id = vulkan?.get("device_id").orEmpty()
        val name = vulkan?.get("device").orEmpty()
        return Probe(
            recommended = recommended(
                Build.HARDWARE, Build.BOARD, Build.DEVICE, Build.MANUFACTURER,
                Build.MODEL, soc, Build.FINGERPRINT, gpuName, vendor, id, name,
            ),
            generation = generation(
                Build.HARDWARE, Build.BOARD, Build.DEVICE, Build.MANUFACTURER,
                Build.MODEL, soc, Build.FINGERPRINT, gpuName, vendor, id, name,
            ),
        )
    }

    data class Probe(val recommended: DeviceMode?, val generation: TensorGeneration)
}

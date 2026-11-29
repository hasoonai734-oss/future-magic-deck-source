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

    fun generation(
        hardware: String = "",
        board: String = "",
        device: String = "",
        manufacturer: String = "",
        model: String = "",
        soc: String = "",
        fingerprint: String = "",
        gpuName: String = "",
    ): TensorGeneration {
        val text = haystack(hardware, board, device, manufacturer, model, soc, fingerprint, gpuName)
        for ((token, gen) in TENSOR_SOC) {
            if (token in text) return gen
        }
        val product = device.trim().lowercase().substringBefore(':')
        TENSOR_DEVICES[product]?.let { return it }
        // Fingerprint device slot: google/tokay/tokay:…
        Regex("""google/([a-z0-9]+)""").findAll(fingerprint.lowercase()).forEach { match ->
            TENSOR_DEVICES[match.groupValues[1]]?.let { return it }
        }
        val mali = "mali" in gpuName.lowercase() || "mali" in text
        val pvr = "powervr" in gpuName.lowercase() || "powervr" in text || "dxt-" in text || "cxtp" in text
        val google = "google" in manufacturer.lowercase() || "google/" in fingerprint.lowercase()
        return when {
            pvr && ("dxt" in text) -> TensorGeneration.G5_PVR_DXT
            pvr && ("cxt" in text) -> TensorGeneration.G6_PVR_CXTP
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
    ): DeviceMode? {
        val gen = generation(hardware, board, device, manufacturer, model, soc, fingerprint, gpuName)
        if (gen != TensorGeneration.UNKNOWN) return DeviceMode.TENSOR
        val text = haystack(hardware, board, device, manufacturer, model, soc, fingerprint, gpuName)
        if (SNAPDRAGON_MARKERS.any { hasWord(text, it) }) return DeviceMode.SNAPDRAGON
        return null
    }

    /** Build values do not change while the app runs; the plain probe is read once (Test 17). */
    private val buildProbe: Probe by lazy { probeBuild("") }

    fun fromBuild(gpuName: String = ""): Probe = if (gpuName.isEmpty()) buildProbe else probeBuild(gpuName)

    private fun probeBuild(gpuName: String): Probe {
        // 0.7.11: SocNames.model() also reads ro.soc.model and the vendor props, not only Build.SOC_MODEL.
        val soc = runCatching { com.droiddeck.launcher.gpu.SocNames.model() }.getOrDefault("").ifEmpty {
            if (Build.VERSION.SDK_INT >= 31 && Build.SOC_MODEL != Build.UNKNOWN) Build.SOC_MODEL else ""
        }
        return Probe(
            recommended = recommended(
                Build.HARDWARE, Build.BOARD, Build.DEVICE, Build.MANUFACTURER,
                Build.MODEL, soc, Build.FINGERPRINT, gpuName,
            ),
            generation = generation(
                Build.HARDWARE, Build.BOARD, Build.DEVICE, Build.MANUFACTURER,
                Build.MODEL, soc, Build.FINGERPRINT, gpuName,
            ),
        )
    }

    data class Probe(val recommended: DeviceMode?, val generation: TensorGeneration)
}

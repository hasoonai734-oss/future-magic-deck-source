package com.droiddeck.launcher.gpu

/**
 * Mitigations that apply only when the user has selected [DeviceMode.TENSOR].
 * Snapdragon mode returns an empty [TensorPlan] so existing Adreno/Turnip behaviour is unchanged.
 *
 * These are conservative defaults gathered from DroidDeck Pixel reports, Mesa/Imagination
 * driver status, FEX page-size limits, and neighbouring Android PC-game stacks. They do not
 * replace a device test, and they never overwrite a value the user already set.
 */
object TensorMitigations {
    const val THERMAL_GAME_CAP = 60
    const val SHADER_CACHE_8GB = "512M"
    const val SHADER_CACHE_DEFAULT = "1G"
    const val PULSE_LATENCY_MS = "60"
    const val COMPILER_THREADS = "2"

    enum class PageSizeCheck { OK_4K, WARN_16K, UNKNOWN }

    data class Finding(
        val id: String,
        val summary: String,
        val source: String,
        val fixedInMode: Boolean,
        /** Test 20: a guess not yet confirmed on a device. Never applied by default. */
        val speculative: Boolean = false,
    )

    data class TensorPlan(
        val active: Boolean,
        val generation: TensorGeneration,
        val driverPrimary: String?,
        val driverFallbacks: List<String>,
        val environment: Map<String, String>,
        val dxvkConfig: String,
        val gameCpus: String,
        val thermalGameCap: Int,
        val pageSize: PageSizeCheck,
        val preferBox64: Boolean,
        val applied: List<Finding>,
        val unfixed: List<Finding>,
    ) {
        companion object {
            val INACTIVE = TensorPlan(
                active = false,
                generation = TensorGeneration.UNKNOWN,
                driverPrimary = null,
                driverFallbacks = emptyList(),
                environment = emptyMap(),
                dxvkConfig = "",
                gameCpus = "",
                thermalGameCap = 0,
                pageSize = PageSizeCheck.UNKNOWN,
                preferBox64 = false,
                applied = emptyList(),
                unfixed = emptyList(),
            )
        }
    }

    fun pageSizeCheck(pageSize: Long): PageSizeCheck = when (pageSize) {
        4096L -> PageSizeCheck.OK_4K
        16384L -> PageSizeCheck.WARN_16K
        else -> PageSizeCheck.UNKNOWN
    }

    /**
     * Mid + big cores only. Tensor little cores are listed first on every generation we know.
     * [cpuCount] is passed in so unit tests do not depend on the host's processor count.
     */
    fun performanceCores(generation: TensorGeneration, cpuCount: Int): Set<Int> {
        if (cpuCount <= 1) return emptySet()
        val little = littleCoreCount(generation, cpuCount)
        if (little <= 0 || little >= cpuCount) return emptySet()
        return (little until cpuCount).toSet()
    }

    fun formatCores(cores: Set<Int>): String = cores.sorted().joinToString(",")

    internal fun littleCoreCount(generation: TensorGeneration, cpuCount: Int): Int =
        com.droiddeck.launcher.core.FmdCore.littleCoreCount(generation.ordinal, cpuCount) ?: littleCoreCountKotlin(generation, cpuCount)

    internal fun littleCoreCountKotlin(generation: TensorGeneration, cpuCount: Int): Int {
        val expected = when (generation) {
            TensorGeneration.G1_MALI_G78, TensorGeneration.G2_MALI_G710 -> 8 to 4
            TensorGeneration.G3_MALI_G715 -> 9 to 4
            TensorGeneration.G4_MALI_G715 -> 8 to 4
            TensorGeneration.G5_PVR_DXT -> 8 to 2
            TensorGeneration.G6_PVR_CXTP -> 7 to 2
            TensorGeneration.MALI_UNKNOWN -> if (cpuCount == 9) 9 to 4 else 8 to 4
            TensorGeneration.PVR_UNKNOWN -> if (cpuCount == 7) 7 to 2 else 8 to 2
            TensorGeneration.UNKNOWN -> null
        }
        if (expected != null && cpuCount == expected.first) return expected.second
        return when {
            cpuCount >= 9 -> 4
            cpuCount == 7 -> 2
            cpuCount >= 6 -> (cpuCount / 3).coerceAtLeast(2)
            else -> 1
        }
    }

    fun isPowerVr(generation: TensorGeneration): Boolean = when (generation) {
        TensorGeneration.G5_PVR_DXT, TensorGeneration.G6_PVR_CXTP, TensorGeneration.PVR_UNKNOWN -> true
        else -> false
    }

    fun isMali(generation: TensorGeneration): Boolean = when (generation) {
        TensorGeneration.G1_MALI_G78, TensorGeneration.G2_MALI_G710,
        TensorGeneration.G3_MALI_G715, TensorGeneration.G4_MALI_G715,
        TensorGeneration.MALI_UNKNOWN -> true
        else -> false
    }

    /**
     * Driver keys from [DriverPairs], or null for the phone's own driver (Venus / MaliBridge /
     * PowerVR hybris). Turnip and Mesa's open imagination driver are never chosen: Mesa only
     * supports Rogue A/B parts, not DXT or CXTP, and Turnip has no physical device on Tensor
     * (DroidDeck #301).
     */
    fun driverChain(generation: TensorGeneration, sdk: Int = 35): List<String?> {
        val kbaseOk = sdk >= DriverPairs.MALI_KBASE_MIN_SDK
        return when (generation) {
            TensorGeneration.G1_MALI_G78 -> listOf(
                DriverPairs.NAD_MALI_JM,
                DriverPairs.NAD_MALI_KBASE.takeIf { kbaseOk },
                null,
            )
            TensorGeneration.G2_MALI_G710 -> listOf(
                DriverPairs.NAD_MALI_G710,
                DriverPairs.NAD_MALI_KBASE.takeIf { kbaseOk },
                null,
            )
            TensorGeneration.G3_MALI_G715, TensorGeneration.G4_MALI_G715 -> listOf(
                DriverPairs.NAD_MALI_KBASE.takeIf { kbaseOk },
                null,
            )
            TensorGeneration.MALI_UNKNOWN -> listOf(
                DriverPairs.NAD_MALI_KBASE.takeIf { kbaseOk },
                null,
            )
            TensorGeneration.G5_PVR_DXT, TensorGeneration.G6_PVR_CXTP, TensorGeneration.PVR_UNKNOWN ->
                listOf(null)
            TensorGeneration.UNKNOWN -> listOf(null)
        }.distinct()
    }

    /** The first driver in the chain that [offered] lists; null (the phone's own driver) when none is offered. */
    fun recommendedPair(generation: TensorGeneration, offered: Set<String>, sdk: Int = 35): String? =
        driverChain(generation, sdk).firstOrNull { it != null && it in offered && !isTurnipKey(it) }

    fun preferredDriver(generation: TensorGeneration, sdk: Int = 35): String? =
        driverChain(generation, sdk).firstOrNull()

    fun plan(
        mode: DeviceMode,
        generation: TensorGeneration = TensorGeneration.UNKNOWN,
        pageSize: Long = 0L,
        cpuCount: Int = 0,
        ramMb: Int = 0,
        sdk: Int = 35,
        driverVersion: String = "",
    ): TensorPlan {
        if (mode != DeviceMode.TENSOR) return TensorPlan.INACTIVE

        val pages = pageSizeCheck(pageSize)
        val pvr = isPowerVr(generation)
        val mali = isMali(generation)
        val chain = driverChain(generation, sdk)
        val cores = performanceCores(generation, cpuCount)
        val cache = if (ramMb in 1..8192) SHADER_CACHE_8GB else SHADER_CACHE_DEFAULT
        val preferBox64 = pages == PageSizeCheck.WARN_16K
        val env = linkedMapOf<String, String>()
        val applied = mutableListOf<Finding>()
        val unfixed = unfixedFindings(generation, pages, driverVersion).toMutableList()

        // Shader cache: keep it on and cap its size so compile stutter eases on later runs
        // without filling 8 GB Pixels. https://docs.mesa3d.org/drivers/panfrost.html
        env["MESA_SHADER_CACHE_DISABLE"] = "false"
        env["MESA_SHADER_CACHE_MAX_SIZE"] = cache
        env["DXVK_STATE_CACHE"] = "1"
        applied += finding(
            "shader-cache",
            "Keeps the Mesa and DXVK shader caches on, capped at $cache, and limits DXVK compiler threads to $COMPILER_THREADS so first-run hitching and heat stay lower.",
            "https://docs.mesa3d.org/drivers/panfrost.html",
            true,
        )

        // Tiler GPUs and the PowerVR / Mali DXVK feature set: stay on D3D11, no DXR, one queue.
        env["VKD3D_CONFIG"] = "nodxr,single_queue"
        if (pvr) {
            env["VKD3D_FEATURE_LEVEL"] = "11_0"
            env["VKD3D_SHADER_MODEL"] = "6_0"
        } else {
            env["VKD3D_FEATURE_LEVEL"] = "11_1"
            env["VKD3D_SHADER_MODEL"] = "6_2"
        }
        applied += finding(
            "vkd3d-limits",
            "Lowers VKD3D to a feature level the Tensor GPU can claim (11_0 on PowerVR, 11_1 on Mali) and forces a single queue with DXR off." +
                if (pvr) " The Pixel 10/11 PowerVR drivers expose no ray-tracing extension (no VK_KHR_ray_query or acceleration structures) and no VK_EXT_mutable_descriptor_type, so DXR stays off." else "",
            if (pvr) "https://vulkan.gpuinfo.org/displayreport.php?id=53788" else "https://github.com/Droid-Deck/DroidDeck/issues/2286",
            true,
        )
        if (pvr) {
            applied += finding(
                "pvr-bc-decode",
                "The Pixel 10 (DXT) and Pixel 11 (CXTP) drivers report textureCompressionBC = false. Direct3D games need BC1–BC7, so Proton games on the phone driver keep the hybris layer's BC decode (HYBRIS_BC_TEXTURES=dxvk) and DXVK's BC format check. Tensor mode never swaps to Turnip or Mesa to get BC.",
                "https://vulkan.gpuinfo.org/displayreport.php?id=51806",
                true,
            )
        }

        val dxvk = dxvkConfig(pvr, mali)
        env["DXVK_CONFIG"] = dxvk
        env["DXVK_FILTER_DEVICE_NAME"] = "" // placeholder stripped below
        env.remove("DXVK_FILTER_DEVICE_NAME")

        if (preferBox64) {
            env[com.droiddeck.launcher.core.GameEnvironment.EMU] = com.droiddeck.launcher.core.GameEnvironment.EMU_BOX64
            applied += finding(
                "page-size-box64",
                "This kernel uses 16 KB pages. FEX historically only supports 4 KB host pages, so Tensor mode prefers Box64 unless the user picks FEX.",
                "https://github.com/FEX-Emu/FEX/issues/3496",
                true,
            )
        } else if (pages == PageSizeCheck.OK_4K) {
            applied += finding(
                "page-size-4k",
                "The kernel is on 4 KB pages, which FEX supports. 16 KB remains a developer opt-in on current Pixels and may become the default later.",
                "https://www.androidauthority.com/android-page-sizes-explained-3644598/",
                true,
            )
        }

        env["PULSE_LATENCY_MSEC"] = PULSE_LATENCY_MS
        applied += finding(
            "audio-latency",
            "Sets PulseAudio latency to ${PULSE_LATENCY_MS} ms to reduce underruns when translation hitching stalls the audio thread. Real Pixel latency still needs a device measurement.",
            "https://github.com/Droid-Deck/DroidDeck/issues/301",
            true,
        )

        // Never point gamescope at freedreno/Turnip on a Tensor GPU.
        applied += finding(
            "no-turnip",
            "Refuses Turnip/freedreno on Tensor (it has no physical device; upstream DroidDeck issue #301 made Steam exit on a Pixel 9 Pro Fold) and uses PanVK or Venus/MaliBridge on Mali, or the phone's PowerVR driver through hybris on G5/G6. Mesa's open PowerVR driver does not list DXT or CXTP.",
            "https://github.com/Droid-Deck/DroidDeck/issues/301",
            true,
        )
        applied += finding(
            "cpu-affinity",
            "Pins game threads to mid and big cores so Android can keep the little cluster. Layouts follow Tensor G1–G6 (2+2+4, 1+4+4, 1+3+4, 1+5+2, 1+4+2).",
            "https://developer.android.com/agi/sys-trace/threads-scheduling",
            cores.isNotEmpty(),
        )
        applied += finding(
            "thermal-cap",
            "Caps games at $THERMAL_GAME_CAP fps in Tensor mode without changing the saved Power saving or Smart thermal switches, on top of the existing Android thermal-status caps. A Pixel 11 Pro XL passed 40 °C after five minutes of Genshin Impact and then dropped frames.",
            "https://www.androidauthority.com/pixel-11-gaming-test-3708496/",
            true,
        )
        applied += finding(
            "powervr-msaa",
            "On PowerVR, forces D3D9 to single-sample to avoid the bright triangle-edge corruption seen on a Pixel 11 Pro Fold (American Nightmare).",
            "in-repo docs/development/american-nightmare-pixel-debug.md",
            pvr,
        )
        if (!pvr) {
            // still record as not applied
        }

        // Known DroidDeck Pixel reports that we can only partly cover.
        applied += finding(
            "grayscale-runtime",
            "Grayscale Steam and games on Pixel 10 Pro / Pro XL (#2286) were fixed in the Ubuntu runtime (0.7.1, Mesa Zink zs-aspect). Tensor mode does not reintroduce a custom colour path; the runtime fix must stay installed.",
            "https://github.com/Droid-Deck/DroidDeck/issues/2286",
            true,
        )

        return TensorPlan(
            active = true,
            generation = generation,
            driverPrimary = chain.firstOrNull(),
            driverFallbacks = chain.drop(1).filterNotNull(),
            environment = env,
            dxvkConfig = dxvk,
            gameCpus = formatCores(cores),
            thermalGameCap = THERMAL_GAME_CAP,
            pageSize = pages,
            preferBox64 = preferBox64,
            applied = applied.filter { it.fixedInMode },
            unfixed = unfixed,
        )
    }

    fun environment(plan: TensorPlan): Map<String, String> = if (plan.active) plan.environment else emptyMap()

    fun environment(
        mode: DeviceMode,
        generation: TensorGeneration,
        pageSize: Long,
        cpuCount: Int = 0,
        ramMb: Int = 0,
        sdk: Int = 35,
    ): Map<String, String> = environment(plan(mode, generation, pageSize, cpuCount, ramMb, sdk))

    /**
     * Merge Tensor DXVK conf into an existing fragment. Existing keys win, so texture-filter
     * and per-game options are preserved. Accepts both "; " and newline separators.
     */
    fun mergeDxvk(existing: String, tensor: String): String =
        com.droiddeck.launcher.core.FmdCore.mergeDxvk(existing, tensor) ?: mergeDxvkKotlin(existing, tensor)

    internal fun mergeDxvkKotlin(existing: String, tensor: String): String {
        if (tensor.isBlank()) return existing
        if (existing.isBlank()) return tensor
        val seen = linkedSetOf<String>()
        val parts = mutableListOf<String>()
        fun add(chunk: String) {
            val line = chunk.trim().trimEnd(';')
            if (line.isEmpty()) return
            val key = line.substringBefore('=').trim().lowercase()
            if (key in seen) return
            seen += key
            parts += line
        }
        existing.split(';', '\n').forEach(::add)
        tensor.split(';', '\n').forEach(::add)
        return parts.joinToString("; ")
    }

    fun underlay(base: Map<String, String?>, tensor: Map<String, String>): Map<String, String?> {
        if (tensor.isEmpty()) return base
        val out = linkedMapOf<String, String?>()
        tensor.forEach { (k, v) -> out[k] = v }
        out.putAll(base)
        if (tensor.containsKey("DXVK_CONFIG") || base.containsKey("DXVK_CONFIG")) {
            // User / existing keys win; Tensor only fills keys that are not already set.
            out["DXVK_CONFIG"] = mergeDxvk(base["DXVK_CONFIG"].orEmpty(), tensor["DXVK_CONFIG"].orEmpty())
                .ifBlank { base["DXVK_CONFIG"] ?: tensor["DXVK_CONFIG"] }
        }
        return out
    }

    /**
     * Test 17: the display driver Tensor mode lets through. On a non-Adreno GPU a Turnip/freedreno driver (by name,
     * or one of the bundled Turnip builds) becomes null, the phone's own driver. Snapdragon mode and Adreno are untouched.
     */
    fun guardDisplayDriver(mode: DeviceMode, adreno: Boolean, chosen: String?, bundledTurnip: Collection<String>): String? =
        if (mode == DeviceMode.TENSOR && !adreno && !chosen.isNullOrEmpty() && (isTurnipKey(chosen) || chosen in bundledTurnip)) null
        else chosen

    fun isTurnipKey(key: String?): Boolean {
        if (key != null) com.droiddeck.launcher.core.FmdCore.isTurnipKey(key)?.let { return it }
        return isTurnipKeyKotlin(key)
    }

    internal fun isTurnipKeyKotlin(key: String?): Boolean {
        if (key.isNullOrBlank()) return false
        val k = key.lowercase()
        return k.contains("turnip") || k.contains("freedreno") || k.startsWith("dd:turnip") ||
            k.startsWith("nad:turnip") || k.contains("adrenotools")
    }

    private fun dxvkConfig(pvr: Boolean, mali: Boolean): String {
        val parts = mutableListOf(
            "dxvk.numCompilerThreads = $COMPILER_THREADS",
        )
        if (pvr) {
            // American Nightmare on Pixel 11 Pro Fold: MSAA produced bright triangle edges.
            parts += "d3d9.forceSingleSample = True"
            parts += "d3d11.maxFeatureLevel = 11_0"
        } else if (mali) {
            // Venus on Pixel 9 Pro created D3D11 at feature level 11_0 (mali-venus.md).
            parts += "d3d11.maxFeatureLevel = 11_0"
        }
        return parts.joinToString("; ")
    }

    private fun finding(id: String, summary: String, source: String, fixed: Boolean, speculative: Boolean = false) =
        Finding(id, summary, source, fixed, speculative)

    /** First PowerVR driver with Vulkan 1.4 on Pixel 10 (Android 16 QPR3). */
    const val PVR_VK14_DRIVER = "1.634.2906"
    /** First driver in gpuinfo reports with VK_EXT_graphics_pipeline_library / VK_KHR_robustness2 on DXT. */
    const val PVR_GPL_DRIVER = "1.662.3024"

    /** "1.662.3024" → [1, 662, 3024]; null when it is not dotted numbers. */
    internal fun versionParts(raw: String): List<Int>? {
        val parts = raw.trim().split('.')
        if (parts.size < 2) return null
        return parts.map { it.toIntOrNull() ?: return null }
    }

    /** A PowerVR driver version older than [PVR_GPL_DRIVER]; false when it is unknown. */
    fun pvrDriverOutdated(driverVersion: String): Boolean =
        compareVersions(driverVersion, PVR_GPL_DRIVER)?.let { it < 0 } == true

    /** -1, 0 or 1; null when either side cannot be parsed. */
    internal fun compareVersions(a: String, b: String): Int? {
        com.droiddeck.launcher.core.FmdCore.compareVersions(a, b)?.let { return if (it == 9) null else it }
        return compareVersionsKotlin(a, b)
    }

    internal fun compareVersionsKotlin(a: String, b: String): Int? {
        val x = versionParts(a) ?: return null
        val y = versionParts(b) ?: return null
        for (i in 0 until maxOf(x.size, y.size)) {
            val c = x.getOrElse(i) { 0 }.compareTo(y.getOrElse(i) { 0 })
            if (c != 0) return c.coerceIn(-1, 1)
        }
        return 0
    }

    private fun unfixedFindings(generation: TensorGeneration, pages: PageSizeCheck, driverVersion: String = ""): List<Finding> {
        val pvr = isPowerVr(generation)
        val mali = isMali(generation)
        val list = mutableListOf<Finding>()
        list += finding(
            "adrenotools-sigill",
            "On Android 17 Pixel builds, Future Magic Deck (like upstream DroidDeck) can close as soon as Play is tapped: a constructor in the adrenotools linker bypass hits SIGILL even on Mali/PowerVR phones that never use Turnip (Pixel 10 Pro XL #2689, Pixel 9 Pro XL, Pixel 9a). The fix is upstream PR #3328, which is not in this tree and cannot be limited to Tensor mode because the crash happens while the compositor library loads. Porting that change needs a Pixel on Android 17.",
            "https://github.com/Droid-Deck/DroidDeck/issues/2689",
            false,
        )
        if (pvr) {
            if (pvrDriverOutdated(driverVersion)) {
                list += finding(
                    "pvr-old-driver",
                    "This PowerVR driver is $driverVersion. The Pixel 10 launch driver (1.602.400) is Vulkan 1.3 and has no VK_EXT_graphics_pipeline_library, VK_KHR_pipeline_library or VK_KHR_robustness2; Vulkan 1.4 came with $PVR_VK14_DRIVER (Android 16 QPR3) and those extensions with $PVR_GPL_DRIVER. Installing the latest Android update is the fix; the app cannot replace the phone driver.",
                    "https://vulkan.gpuinfo.org/displayreport.php?id=41603",
                    false,
                )
            }
            list += finding(
                "pvr-missing-features",
                "Both Pixel PowerVR GPUs report no shaderFloat64, no geometryStreams (one transform-feedback stream only), no shaderOutputViewportIndex, no variableMultisampleRate, no samplerFilterMinmax, no shaderResourceMinLod, no depthBounds and no pipeline statistics queries, and no VK_EXT_mutable_descriptor_type or VK_EXT_image_view_min_lod. Games whose shaders use doubles, multi-stream output or viewport index from a vertex shader can fail or draw wrongly. These are hardware or driver limits; no config flag adds them.",
                "https://vulkan.gpuinfo.org/displayreport.php?id=53788",
                false,
            )
            list += finding(
                "pvr-d3d11-11_1",
                "SPECULATIVE: with logicOp and vertexPipelineStoresAndAtomics present, DXVK would offer D3D11 feature level 11_1 on these GPUs. Tensor mode keeps d3d11.maxFeatureLevel = 11_0 until a Pixel shows 11_1 is stable; a player can raise it per game.",
                "https://github.com/doitsujin/dxvk/blob/master/src/d3d11/d3d11_features.cpp",
                false,
                speculative = true,
            )
            list += finding(
                "int64-compute",
                "PowerVR DXT (Pixel 10) and CXTP (Pixel 11) silently miscompute shaderInt64 in multi-stage compute shaders, yet both drivers advertise shaderInt64, so DXVK and VKD3D will use it. There is no DXVK switch that turns native int64 off. Needs an Imagination/Google driver fix.",
                "https://issuetracker.google.com/issues/590625917",
                false,
            )
            list += finding(
                "pvr-pipeline-destroy",
                "The proprietary PowerVR Vulkan driver can crash in pipeline destruction (IMG_vkDestroyPipeline in vulkan.powervr.so) even when frames look correct. Vendor bug; not fixable in the app.",
                "https://forums.unrealengine.com/t/pixel-10-powervr-dxt-48-1536-gles-skeletal-mesh-explosion-on-newer-android-16-17-vulkan-renders-correctly-but-crashes-in-powervr-pipeline-destruction-path/2835883",
                false,
            )
            list += finding(
                "mesa-pvr-dxt",
                "Mesa's open PowerVR Vulkan driver is Vulkan 1.2 and lists Rogue A/B parts only. DXT-48-1536 and CXTP-48-1536 are not supported. Tensor mode stays on the phone's proprietary driver through hybris.",
                "https://docs.mesa3d.org/drivers/powervr.html",
                false,
            )
            list += finding(
                "vampire-crawlers",
                "A Pixel 10 Pro owner reported Vampire Crawlers does not render at all on PowerVR (comment on #2286). No confirmed workaround.",
                "https://github.com/Droid-Deck/DroidDeck/issues/2286",
                false,
            )
            list += finding(
                "pvr-flat-colours",
                "On Pixel 10 Pro / Pro XL, many Direct3D 11 games open and play audio but show a flat or flashing colour (Broforce, Bopl Battle, LOTRO; also a Reddit Pixel 10 Pro report). The PowerVR driver matches SPIR-V inputs and outputs by OpName. Upstream PR #3300 strips those names in the hybris layer; that patch is not in this tree. Unity titles can try -force-glcore as a per-game launch option. A mode-wide env var cannot fix it.",
                "https://github.com/Droid-Deck/DroidDeck/issues/3299",
                false,
            )
            list += finding(
                "pvr-bgra8-uav",
                "On Pixel 11 (Tensor G6), World of Warcraft (and likely other D3D11 titles) hit a device-lost loop because PowerVR has no STORAGE_IMAGE for BGRA8 (gpuinfo #51806 and #53788 list B8G8R8A8_UNORM optimal tiling without STORAGE_IMAGE on both DXT and CXTP). The workaround is a DXVK patch (#3365), not a config flag, and it is not in this tree.",
                "https://github.com/Droid-Deck/DroidDeck/issues/3365",
                false,
            )
            list += finding(
                "pvr-native-eacces",
                "On a Pixel 10 Pro XL, native userland (no PRoot) failed to exec the system PowerVR run-proton.py with EACCES (#3284). Enabling PRoot started Proton. Tensor mode does not flip the 'Run without proot' setting; if Proton will not start, leave that option off. The black/flashing picture after Proton starts is the separate OpName bug.",
                "https://github.com/Droid-Deck/DroidDeck/issues/3284",
                false,
            )
            list += finding(
                "gnoc-reboot",
                "Pixel PowerVR lab notes mention GNOC/system resets during some game sessions. Cause not established; not something a config flag can fix.",
                "in-repo docs/development/gpu-pending-completion.md",
                false,
            )
        }
        if (mali) {
            list += finding(
                "venus-memory",
                "On Pixel 9 Pro, Venus + BC texture decode made textures 4–8× larger and left only 1–2 GB free. Shader-cache caps help a little; the inflation itself needs a driver or decode path change and a device to verify.",
                "in-repo docs/development/mali-venus.md",
                false,
            )
            list += finding(
                "steam-keyboard-faults",
                "On Mali through Venus, Steam's on-screen keyboard has caused GPU translation faults and a black UI (#3000, Mali-G1-Ultra; similar risk on Tensor Mali). Needs a Venus/gamescope fix and a device.",
                "https://github.com/Droid-Deck/DroidDeck/issues/3000",
                false,
            )
            list += finding(
                "hl2-pixel-8a",
                "Half-Life 2 failed to launch on a Pixel 8a while Steam menus worked (PR #570). No confirmed app-side workaround.",
                "https://github.com/Droid-Deck/DroidDeck/pull/570",
                false,
            )
        }
        if (pages == PageSizeCheck.WARN_16K) {
            list += finding(
                "fex-16k",
                "FEX still documents 4 KB host pages only (#3496). Preferring Box64 avoids a hard crash, but some titles still want FEX, and a 4 KB microVM is not realistic on Android without a custom kernel.",
                "https://github.com/FEX-Emu/FEX/issues/3496",
                false,
            )
        }
        list += finding(
            "thermal-sysfs",
            "Pixel 10 (Android 17) can refuse to list /sys/class/thermal, which made mangoapp abort. The runtime already binds an empty directory there. Fine-grained temperature-based clocks still need a readable thermal node or root.",
            "in-repo LinuxRuntime.binds (Pixel 10 comment)",
            false,
        )
        list += finding(
            "selinux-seccomp",
            "SELinux, seccomp and the phantom-process killer stay as they are in the main app. Loosening them needs root or a custom kernel, which is deferred until a Pixel is in hand.",
            "https://github.com/Droid-Deck/DroidDeck/issues/301",
            false,
        )
        list += finding(
            "no-device",
            "Future Magic Deck has not been tested on a Google Pixel by this project's developer. Every Tensor-mode default is taken from public reports and needs a device before a release.",
            "user request t96u / t98u / t100u",
            false,
        )
        return list
    }
}


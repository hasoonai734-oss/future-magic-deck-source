package com.droiddeck.launcher.storage

import java.io.File

/**
 * Chooses which installed Steam Proton builds and Linux Runtimes may be removed,
 * keeping only the newest of each family, plus anything the safety rules protect.
 */
object CompatToolPrune {
    const val SCOUT = SteamStorage.SCOUT
    const val SOLDIER = SteamStorage.SOLDIER
    const val SNIPER = SteamStorage.SNIPER
    const val SLR4 = 4183110
    const val ARM_RUNTIME = SteamStorage.ARM_RUNTIME
    const val PROTON_ARM = SteamStorage.PROTON_ARM
    const val PROTON_11_ARM = SteamStorage.PROTON_11_ARM
    const val PROTON_EXPERIMENTAL = 1493710
    const val PROTON_HOTFIX = 2180100
    const val PROTON_11 = 4628710

    enum class Family {
        OFFICIAL_PROTON, ARM_PROTON, CUSTOM_PROTON,
        SLR_SCOUT, SLR_SOLDIER, SLR_SNIPER, SLR4, ARM_RUNTIME, OTHER,
    }

    enum class Kind { PROTON, RUNTIME, OTHER }

    enum class KeepWhy {
        NEWEST, CURRENT_CHANNEL, REQUIRED_RUNTIME, MAPPED, RUNNING, SHIPPED, CLIENT, SOLE, OTHER,
    }

    enum class RemoveWhy { OLD_PROTON, OLD_RUNTIME, OLD_SNIPER }

    data class Version(val major: Int, val minor: Int, val patch: Int, val channel: Int) : Comparable<Version> {
        override fun compareTo(other: Version): Int =
            compareValuesBy(this, other, { it.major }, { it.minor }, { it.patch }, { it.channel })
    }

    /** A discovered Proton or Steam Linux Runtime, ready for [decide]. */
    data class Tool(
        val key: String,
        val name: String,
        val appId: Int? = null,
        val family: Family,
        val kind: Kind,
        val version: Version,
        val sizeBytes: Long = 0,
        val requireToolAppId: Int? = null,
        val mappedDefault: Boolean = false,
        val mappedGames: Set<String> = emptySet(),
        val usedByRunning: Boolean = false,
        val shippedArmOrCustom: Boolean = false,
        val x64Client: Boolean = false,
        val dirs: List<File> = emptyList(),
        val manifests: List<File> = emptyList(),
    )

    data class Decision(val tool: Tool, val keep: Boolean, val keepWhy: KeepWhy? = null, val removeWhy: RemoveWhy? = null)

    data class Plan(val decisions: List<Decision>) {
        val keep: List<Tool> get() = decisions.filter { it.keep }.map { it.tool }
        val remove: List<Tool> get() = decisions.filter { !it.keep }.map { it.tool }
        val freedBytes: Long get() = remove.sumOf { it.sizeBytes }
    }

    fun decide(tools: List<Tool>): Plan {
        if (tools.isEmpty()) return Plan(emptyList())
        val protected = tools.filter { protected(it) }.map { it.key }.toHashSet()
        val keepWhy = HashMap<String, KeepWhy>()
        tools.filter { protected(it) }.forEach { keepWhy[it.key] = protection(it) }

        fun keepNewest(family: Family, why: KeepWhy) {
            val group = tools.filter { it.family == family }
            val newest = group.maxWithOrNull(freshness) ?: return
            if (protected.add(newest.key)) keepWhy[newest.key] = why
        }

        val official = tools.filter { it.family == Family.OFFICIAL_PROTON }
        val numbered = official.filter { it.version.channel == 0 }
        numbered.maxWithOrNull(compareBy<Tool> { it.version }.thenBy { it.key })?.let {
            if (protected.add(it.key)) keepWhy[it.key] = KeepWhy.NEWEST
        }
        official.filter { it.version.channel > 0 }.forEach {
            if (protected.add(it.key)) keepWhy[it.key] = KeepWhy.CURRENT_CHANNEL
        }

        keepNewest(Family.SLR_SNIPER, KeepWhy.NEWEST)
        keepNewest(Family.SLR4, KeepWhy.NEWEST)
        keepNewest(Family.ARM_RUNTIME, KeepWhy.SHIPPED)

        val required = HashSet<Int>()
        for (tool in tools) {
            // DroidDeck-Bionic runs on the Android (bionic) runtime and needs no Steam Linux Runtime.
            if (tool.key in protected && tool.requireToolAppId != null && !isBionic(tool.name)) required.add(tool.requireToolAppId)
        }
        for (id in required) {
            val newest = tools.filter { it.appId == id }
                .maxWithOrNull(freshness) ?: continue
            if (protected.add(newest.key)) keepWhy[newest.key] = KeepWhy.REQUIRED_RUNTIME
        }

        val decisions = tools.map { tool ->
            if (tool.key in protected) Decision(tool, true, keepWhy[tool.key] ?: KeepWhy.OTHER)
            else Decision(tool, false, removeWhy = removeWhy(tool))
        }
        return Plan(decisions)
    }

    private fun protected(tool: Tool): Boolean =
        tool.shippedArmOrCustom || tool.usedByRunning || tool.mappedDefault ||
            tool.mappedGames.isNotEmpty() || tool.x64Client ||
            tool.family == Family.ARM_PROTON || tool.family == Family.CUSTOM_PROTON

    private fun protection(tool: Tool): KeepWhy = when {
        tool.usedByRunning -> KeepWhy.RUNNING
        tool.mappedDefault || tool.mappedGames.isNotEmpty() -> KeepWhy.MAPPED
        tool.shippedArmOrCustom || tool.family == Family.ARM_PROTON || tool.family == Family.CUSTOM_PROTON -> KeepWhy.SHIPPED
        tool.x64Client -> KeepWhy.CLIENT
        else -> KeepWhy.OTHER
    }

    private val freshness = compareBy<Tool> { it.version }.thenBy { leftoverScore(it.name) }.thenBy { it.key }

    internal fun leftoverScore(name: String): Int =
        if (name.contains(".old", ignoreCase = true) || name.contains(".bak", ignoreCase = true) || name.endsWith("~")) 0 else 1

    private fun removeWhy(tool: Tool): RemoveWhy = when (tool.family) {
        Family.OFFICIAL_PROTON -> RemoveWhy.OLD_PROTON
        Family.SLR_SNIPER -> RemoveWhy.OLD_SNIPER
        else -> RemoveWhy.OLD_RUNTIME
    }

    /** DroidDeck-Bionic (0.7.11): a Proton build for the bionic native guest. */
    fun isBionic(name: String): Boolean {
        val n = name.lowercase()
        return n.startsWith("droiddeck-bionic") || n.startsWith("droiddeck bionic")
    }

    fun shippedArmOrCustom(name: String, appId: Int? = null, customDir: Boolean = false): Boolean {
        if (appId == PROTON_ARM || appId == PROTON_11_ARM || appId == ARM_RUNTIME) return true
        val n = name.lowercase()
        if (n.contains("arm64") || n.contains("aarch64") || n.contains("(arm)")) return true
        if (n.startsWith("droiddeck-proton") || n.startsWith("droiddeck proton") || isBionic(n)) return true
        return customDir
    }

    fun familyOf(name: String, appId: Int? = null, customDir: Boolean = false): Family {
        when (appId) {
            SCOUT -> return Family.SLR_SCOUT
            SOLDIER -> return Family.SLR_SOLDIER
            SNIPER -> return Family.SLR_SNIPER
            SLR4 -> return Family.SLR4
            ARM_RUNTIME -> return Family.ARM_RUNTIME
            PROTON_ARM, PROTON_11_ARM -> return Family.ARM_PROTON
        }
        val n = name.lowercase()
        if (n.contains("steamlinuxruntime")) {
            return when {
                n.contains("soldier") -> Family.SLR_SOLDIER
                n.contains("sniper") -> Family.SLR_SNIPER
                n.contains("arm64") || n.contains("aarch64") -> Family.ARM_RUNTIME
                Regex("(?:^|[_\\s-])4(?:$|[_\\s-])").containsMatchIn(n) -> Family.SLR4
                n == "steamlinuxruntime" || n.contains("scout") -> Family.SLR_SCOUT
                else -> Family.OTHER
            }
        }
        if (looksProton(name)) {
            return when {
                shippedArmOrCustom(name, appId, false) || (customDir && n.contains("droiddeck")) -> Family.ARM_PROTON
                customDir -> Family.CUSTOM_PROTON
                else -> Family.OFFICIAL_PROTON
            }
        }
        return Family.OTHER
    }

    fun kindOf(family: Family): Kind = when (family) {
        Family.OFFICIAL_PROTON, Family.ARM_PROTON, Family.CUSTOM_PROTON -> Kind.PROTON
        Family.SLR_SCOUT, Family.SLR_SOLDIER, Family.SLR_SNIPER, Family.SLR4, Family.ARM_RUNTIME -> Kind.RUNTIME
        Family.OTHER -> Kind.OTHER
    }

    fun looksProton(name: String): Boolean {
        val n = name.lowercase()
        return n.contains("proton")
    }

    private val NUMBER = Regex("(\\d+)(?:\\.(\\d+))?(?:\\.(\\d+))?")

    /**
     * Official numbered Proton sorts by version. Experimental and Hotfix are current channels
     * (channel 2 and 1) so they stay even when a numbered release is also installed.
     */
    fun parseVersion(name: String, appId: Int? = null): Version {
        val n = name.lowercase()
        if (appId == PROTON_EXPERIMENTAL || (n.contains("experimental") && looksProton(name))) {
            return Version(Int.MAX_VALUE, 0, 0, 2)
        }
        if (appId == PROTON_HOTFIX || (n.contains("hotfix") && looksProton(name))) {
            return Version(Int.MAX_VALUE, 0, 0, 1)
        }
        if (appId == PROTON_11 || appId == PROTON_11_ARM) return Version(11, 0, 0, 0)
        val match = NUMBER.find(name)
        val major = match?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
        val minor = match?.groupValues?.getOrNull(2)?.toIntOrNull() ?: 0
        val patch = match?.groupValues?.getOrNull(3)?.toIntOrNull() ?: 0
        return Version(major, minor, patch, 0)
    }

    private val REQUIRE_VDF = Regex("\"require_tool_appid\"\\s+\"(\\d+)\"", RegexOption.IGNORE_CASE)
    private val REQUIRE_TOML = Regex("(?im)^\\s*require_tool_appid\\s*=\\s*\"?(\\d+)\"?")

    fun parseRequireToolAppId(text: String): Int? {
        com.droiddeck.launcher.core.FmdCore.requireToolAppId(text)?.let { return it.getOrNull() }
        return parseRequireToolAppIdKotlin(text)
    }

    internal fun parseRequireToolAppIdKotlin(text: String): Int? =
        REQUIRE_VDF.find(text)?.groupValues?.get(1)?.toIntOrNull()
            ?: REQUIRE_TOML.find(text)?.groupValues?.get(1)?.toIntOrNull()

    fun readRequireToolAppId(dir: File): Int? {
        for (name in listOf("toolmanifest.vdf", "toolmanifest.toml")) {
            val file = File(dir, name)
            if (!file.isFile) continue
            parseRequireToolAppId(runCatching { file.readText() }.getOrDefault("")).let { if (it != null) return it }
        }
        return null
    }

    /** Proton 8 and later need sniper; 5–7 need soldier, when the tool itself does not say. */
    fun impliedRequireToolAppId(name: String, appId: Int?, family: Family): Int? {
        if (family != Family.OFFICIAL_PROTON && family != Family.ARM_PROTON && family != Family.CUSTOM_PROTON) return null
        val version = parseVersion(name, appId)
        if (version.channel > 0 || version.major >= 8 || version.major == 0 && family == Family.ARM_PROTON) return SNIPER
        if (version.major in 5..7) return SOLDIER
        return null
    }

    fun usedByRunning(toolName: String, toolDir: String?, toolAppId: Int?, mappings: Map<String, String>, runningAppIds: Set<String>): Boolean {
        if (runningAppIds.isEmpty()) return false
        val aliases = aliases(toolName, toolDir, toolAppId)
        for (app in runningAppIds) {
            val mapped = mappings[app]
            if (mapped != null) {
                if (mapped in aliases || aliases.any { it.equals(mapped, ignoreCase = true) }) return true
            } else {
                val default = mappings["0"] ?: continue
                if (default in aliases || aliases.any { it.equals(default, ignoreCase = true) }) return true
            }
        }
        return false
    }

    fun aliases(name: String, dir: String?, appId: Int?): Set<String> {
        val out = LinkedHashSet<String>()
        out.add(name)
        dir?.let { out.add(it) }
        appId?.let { officialToolName(it)?.let(out::add) }
        if (appId == PROTON_ARM) out.add(SteamStorage.ARM_TOOL)
        if (appId == PROTON_11_ARM) out.add(SteamStorage.ARM_11_TOOL)
        return out
    }

    fun officialToolName(appId: Int): String? = KNOWN[appId]?.toolName

    data class Known(
        val appId: Int,
        val display: String,
        val family: Family,
        val toolName: String? = null,
        val typicalBytes: Long = 0,
        val catalogId: String? = null,
        val extraId: String? = null,
        val recommended: Boolean = false,
    )

    val KNOWN: Map<Int, Known> = listOf(
        Known(858280, "Proton 3.7", Family.OFFICIAL_PROTON, "proton_3.7", 400_000_000L),
        Known(961940, "Proton 3.16", Family.OFFICIAL_PROTON, "proton_3.16", 400_000_000L),
        Known(1054830, "Proton 4.2", Family.OFFICIAL_PROTON, "proton_4.2", 450_000_000L),
        Known(1113280, "Proton 4.11", Family.OFFICIAL_PROTON, "proton_4.11", 450_000_000L),
        Known(1245040, "Proton 5.0", Family.OFFICIAL_PROTON, "proton_5.0", 500_000_000L),
        Known(1420170, "Proton 5.13", Family.OFFICIAL_PROTON, "proton_5.13", 500_000_000L),
        Known(1580130, "Proton 6.3", Family.OFFICIAL_PROTON, "proton_6.3", 550_000_000L),
        Known(1887720, "Proton 7.0", Family.OFFICIAL_PROTON, "proton_7.0", 600_000_000L),
        Known(2348590, "Proton 8.0", Family.OFFICIAL_PROTON, "proton_8.0", 650_000_000L),
        Known(2805730, "Proton 9.0", Family.OFFICIAL_PROTON, "proton_9.0", 700_000_000L),
        Known(3658110, "Proton 10.0", Family.OFFICIAL_PROTON, "proton_10", 750_000_000L),
        Known(PROTON_11, "Proton 11.0", Family.OFFICIAL_PROTON, "proton_11", 800_000_000L),
        Known(PROTON_EXPERIMENTAL, "Proton Experimental", Family.OFFICIAL_PROTON, "proton_experimental", 700_000_000L),
        Known(PROTON_HOTFIX, "Proton Hotfix", Family.OFFICIAL_PROTON, "proton_hotfix", 700_000_000L),
        Known(PROTON_ARM, "Proton Experimental (ARM64)", Family.ARM_PROTON, SteamStorage.ARM_TOOL, 700_000_000L, "proton-arm64", recommended = true),
        Known(PROTON_11_ARM, "Proton 11.0 (ARM64)", Family.ARM_PROTON, SteamStorage.ARM_11_TOOL, 800_000_000L),
        Known(SCOUT, "Steam Linux Runtime 1.0 (scout)", Family.SLR_SCOUT, typicalBytes = 250_000_000L),
        Known(SOLDIER, "Steam Linux Runtime 2.0 (soldier)", Family.SLR_SOLDIER, typicalBytes = 350_000_000L),
        Known(SNIPER, "Steam Linux Runtime 3.0 (sniper)", Family.SLR_SNIPER, typicalBytes = 500_000_000L, recommended = true),
        Known(SLR4, "Steam Linux Runtime 4.0", Family.SLR4, typicalBytes = 550_000_000L),
        Known(ARM_RUNTIME, "Steam Linux Runtime 4.0 (ARM64)", Family.ARM_RUNTIME, typicalBytes = 400_000_000L),
    ).associateBy { it.appId }
}

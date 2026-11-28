package com.droiddeck.launcher.storage

import android.content.Context
import com.droiddeck.launcher.runtime.DesktopCatalog
import com.droiddeck.launcher.runtime.LinuxRuntime
import com.droiddeck.launcher.session.ProtonExtras
import java.io.File

/**
 * Future Magic Deck: the catalogue behind Settings → Compatibility layers. Nothing is bundled: Proton (ARM64),
 * Steam Linux Runtime 3.0 (sniper) and the others are installed on request from Steam or the component
 * catalogue, and old ones can be cleaned up safely ([CompatToolPrune]).
 */
object CompatLayers {
    const val EXTRA_GE = "extra:ge"
    const val EXTRA_CACHYOS = "extra:cachyos"
    const val EXTRA_OWN = "extra:droiddeck"
    private const val PREFS = "compat-layers"
    private const val KEY_SKIPPED = "recommended_skipped"

    enum class Source { STEAM, CATALOG, EXTRA }

    data class Layer(
        val id: String,
        val appId: Int? = null,
        val display: String,
        val family: CompatToolPrune.Family,
        val kind: CompatToolPrune.Kind,
        val source: Source = Source.STEAM,
        val typicalBytes: Long = 0,
        val installedBytes: Long? = null,
        val installed: Boolean = false,
        val isDefault: Boolean = false,
        val requiresAppId: Int? = null,
        val recommended: Boolean = false,
        val extraId: String? = null,
        val catalogId: String? = null,
        val installDir: String? = null,
        val dirs: List<File> = emptyList(),
        val manifests: List<File> = emptyList(),
        val removable: Boolean = true,
        val toolName: String? = null,
    ) {
        val bytes: Long get() = installedBytes ?: typicalBytes
        val dependencyIds: List<String> get() = requiresAppId?.let { listOf(appKey(it)) } ?: emptyList()
    }

    /** [layer] has to be installed, because of [becauseOf] when it is a runtime another layer needs. */
    data class Missing(val layer: Layer, val becauseOf: Layer? = null)

    fun appKey(appId: Int) = "app:$appId"

    fun recommendedIds() = listOf(appKey(CompatToolPrune.PROTON_ARM), appKey(CompatToolPrune.SNIPER))

    private val EXTRAS = listOf(
        Triple(EXTRA_GE, "GE-Proton", "ge"),
        Triple(EXTRA_CACHYOS, "proton-cachyos", "cachyos"),
        Triple(EXTRA_OWN, "DroidDeck-Proton", ProtonExtras.OWN),
    )

    /** The extra-Proton rows to list, from the ids of the extras this build can install. */
    fun extrasOffered(ids: Iterable<String>): Set<String> {
        val wanted = ids.toSet()
        return EXTRAS.filter { it.third in wanted }.map { it.first }.toSet()
    }

    /** Every known layer (installed or not) merged with what is [installed], without duplicates. */
    fun catalog(installed: List<Layer> = emptyList(), extrasSupported: Set<String> = setOf(EXTRA_GE, EXTRA_CACHYOS, EXTRA_OWN)): List<Layer> {
        val byId = installed.associateBy { it.id }
        val known = CompatToolPrune.KNOWN.values.filter { it.family != CompatToolPrune.Family.OTHER }.map { k ->
            val key = appKey(k.appId)
            val have = byId[key]
            val source = have?.source ?: if (k.catalogId != null) Source.CATALOG else Source.STEAM
            val base = have ?: Layer(
                key, k.appId, k.display, k.family, CompatToolPrune.kindOf(k.family), source, k.typicalBytes,
                requiresAppId = CompatToolPrune.impliedRequireToolAppId(k.display, k.appId, k.family),
                recommended = k.recommended, catalogId = k.catalogId, removable = false, toolName = k.toolName,
            )
            base.copy(
                display = have?.display ?: k.display,
                source = source,
                typicalBytes = k.typicalBytes,
                requiresAppId = have?.requiresAppId ?: CompatToolPrune.impliedRequireToolAppId(k.display, k.appId, k.family),
                recommended = k.recommended,
                catalogId = have?.catalogId ?: k.catalogId,
                toolName = have?.toolName ?: k.toolName,
            )
        }
        val extras = EXTRAS.filter { it.first in extrasSupported }.map { (id, display, extraId) ->
            val have = byId[id] ?: installed.firstOrNull { it.extraId == extraId }
            have?.copy(display = have.display.ifBlank { display }, source = Source.EXTRA, extraId = extraId)
                ?: Layer(
                    id, null, display,
                    if (id == EXTRA_OWN) CompatToolPrune.Family.ARM_PROTON else CompatToolPrune.Family.CUSTOM_PROTON,
                    CompatToolPrune.Kind.PROTON, Source.EXTRA, 700_000_000L,
                    requiresAppId = CompatToolPrune.SNIPER, extraId = extraId, removable = false,
                )
        }
        val rest = installed.filter { layer -> known.none { it.id == layer.id } && extras.none { it.id == layer.id } }
        return (known + extras + rest).distinctBy { it.id }
    }

    fun defaultName(catalog: List<Layer>): String? {
        val layer = catalog.firstOrNull { it.isDefault } ?: return null
        return layer.toolName ?: layer.installDir
    }

    fun layerForToolName(catalog: List<Layer>, name: String): Layer? {
        val wanted = name.trim()
        if (wanted.isEmpty()) return null
        return catalog.firstOrNull { layer ->
            (CompatToolPrune.aliases(layer.display, layer.installDir, layer.appId) + setOfNotNull(layer.toolName, layer.id))
                .any { it.equals(wanted, ignoreCase = true) }
        }
    }

    /** What has to be installed before [wanted] works: itself, then the runtime it requires. */
    fun missingFor(wanted: Layer?, installedIds: Set<String>, catalog: List<Layer>): List<Missing> {
        if (wanted == null) return emptyList()
        val out = ArrayList<Missing>()
        if (wanted.id !in installedIds && !wanted.installed) out.add(Missing(wanted))
        val required = wanted.requiresAppId ?: return out
        val runtime = catalog.firstOrNull { it.appId == required } ?: return out
        if (runtime.id !in installedIds && !runtime.installed) out.add(Missing(runtime, wanted))
        return out
    }

    fun missingRecommended(catalog: List<Layer>): List<Missing> {
        val installedIds = catalog.filter { it.installed }.map { it.id }.toSet()
        val arm = catalog.firstOrNull { it.appId == CompatToolPrune.PROTON_ARM } ?: return emptyList()
        return missingFor(arm, installedIds, catalog)
    }

    fun recommendedInstalled(catalog: List<Layer>): Boolean {
        val proton = catalog.any { (it.appId == CompatToolPrune.PROTON_ARM || it.appId == CompatToolPrune.PROTON_11_ARM ||
            it.family == CompatToolPrune.Family.ARM_PROTON) && it.installed }
        val sniper = catalog.any { it.appId == CompatToolPrune.SNIPER && it.installed }
        return proton && sniper
    }

    fun recommendedInstalledOrSkipped(context: Context, catalog: List<Layer>): Boolean =
        skipped(context) || recommendedInstalled(catalog) || catalog.any { it.family == CompatToolPrune.Family.ARM_PROTON && it.installed }

    fun skipped(context: Context): Boolean = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_SKIPPED, false)

    fun setSkipped(context: Context, skipped: Boolean) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_SKIPPED, skipped).apply()

    /** First run may continue once the player installed an ARM Proton, skipped, or declined extras. */
    fun readyForFirstRun(context: Context): Boolean = skipped(context) || ProtonExtras.declined(context) || armProtonInstalled(context)

    fun armProtonInstalled(context: Context): Boolean {
        if (DesktopCatalog.installed(context, DesktopCatalog.PROTON_SEED_ID) != null) return true
        if (steamRoots(context).any {
                File(it, "steamapps/appmanifest_${CompatToolPrune.PROTON_ARM}.acf").isFile ||
                    File(it, "steamapps/appmanifest_${CompatToolPrune.PROTON_11_ARM}.acf").isFile
            }) return true
        val own = ProtonExtras.tools.first { it.id == ProtonExtras.OWN }
        return ProtonExtras.installedAll(context, own).isNotEmpty()
    }

    fun sniperInstalled(context: Context): Boolean =
        steamRoots(context).any { File(it, "steamapps/appmanifest_${CompatToolPrune.SNIPER}.acf").isFile }

    fun pendingFile(context: Context) = File(LinuxRuntime.rootDir(context), "root/.local/share/droiddeck-compat/pending-installs.json")

    fun cleanupLog(context: Context) = File(context.filesDir, "compat-tool-cleanup.log")

    internal fun steamRoots(context: Context): List<File> = listOf(
        File(LinuxRuntime.rootDir(context), "root/.local/share/Steam"),
        File(LinuxRuntime.rootDir(context), "root/.droiddeck-x64/.local/share/Steam"),
    ).filter { it.isDirectory }
}

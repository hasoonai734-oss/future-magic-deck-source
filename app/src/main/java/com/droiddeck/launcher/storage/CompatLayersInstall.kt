package com.droiddeck.launcher.storage

import android.content.Context
import com.droiddeck.launcher.core.Downloader
import com.droiddeck.launcher.files.FileOps
import com.droiddeck.launcher.runtime.DesktopCatalog
import com.droiddeck.launcher.session.ComponentsManager
import com.droiddeck.launcher.session.ProtonDefault
import com.droiddeck.launcher.session.ProtonExtras
import com.droiddeck.launcher.session.SessionState
import java.io.File

/**
 * Future Magic Deck: installs and removes compatibility layers on request. ARM Proton comes from the component
 * catalogue, extra Protons from their releases, and Steam tools (Proton, Linux Runtimes) are queued in
 * pending-installs.json and handed to Steam as steam://install/<appid> when it runs.
 */
object CompatLayersInstall {
    data class Progress(val label: String, val percent: Int)

    /** Installs [layer] and anything it is missing; null on success, else a short reason. */
    fun install(context: Context, layer: CompatLayers.Layer, catalog: List<CompatLayers.Layer>,
                cancellation: Downloader.Cancellation? = null, progress: (Progress) -> Unit): String? {
        val installedIds = catalog.filter { it.installed }.map { it.id }.toSet()
        val missing = CompatLayers.missingFor(layer, installedIds, catalog)
        val order = if (missing.isEmpty()) listOf(layer) else missing.map { it.layer }.distinctBy { it.id }
        for (one in order) {
            if (cancellation?.asBoolean == true) return "cancelled"
            installOne(context, one, cancellation, progress)?.let { return it }
        }
        return null
    }

    /** Onboarding's "Install recommended": Proton (ARM64) and the sniper runtime it needs. */
    fun installRecommended(context: Context, catalog: List<CompatLayers.Layer>,
                           cancellation: Downloader.Cancellation? = null, progress: (Progress) -> Unit): String? {
        CompatLayers.setSkipped(context, false)
        for (missing in CompatLayers.missingRecommended(catalog)) {
            installOne(context, missing.layer, cancellation, progress)?.let { return it }
        }
        return null
    }

    private fun installOne(context: Context, layer: CompatLayers.Layer, cancellation: Downloader.Cancellation?,
                           progress: (Progress) -> Unit): String? {
        if (layer.installed) return null
        if (layer.source == CompatLayers.Source.EXTRA && layer.extraId != null) {
            val tool = ProtonExtras.tools.firstOrNull { it.id == layer.extraId } ?: return "unknown extra"
            return ProtonExtras.install(context, tool) { label, percent -> progress(Progress(label, percent)) }
        }
        if (layer.catalogId != DesktopCatalog.PROTON_SEED_ID && layer.appId != CompatToolPrune.PROTON_ARM) {
            val appId = layer.appId ?: return "cannot install ${layer.display}"
            queue(context, listOf(appId) + listOfNotNull(layer.requiresAppId))
            progress(Progress(layer.display, -1))
            return null
        }
        val cancel = cancellation ?: Downloader.Cancellation { false }
        val entry = DesktopCatalog.fetch(DesktopCatalog.STEAM_SEED_URL, cancel)?.firstOrNull { it.id == DesktopCatalog.PROTON_SEED_ID }
            ?: return if (cancel.asBoolean) "cancelled" else "catalog unreachable"
        progress(Progress(entry.name, 0))
        return DesktopCatalog.install(context, entry, cancel) { _, percent -> progress(Progress(entry.name, percent)) }
    }

    fun canRemove(layer: CompatLayers.Layer, runningAppIds: Set<String>, mappings: Map<String, String>): Boolean =
        layer.installed && layer.removable && (runningAppIds.isEmpty() ||
            !CompatToolPrune.usedByRunning(layer.display, layer.installDir, layer.appId, mappings, runningAppIds))

    fun remove(context: Context, layer: CompatLayers.Layer, runningAppIds: Set<String>, mappings: Map<String, String>): String? {
        if (!canRemove(layer, runningAppIds, mappings)) return "in use"
        if (SessionState.running) return "session running"
        if (layer.extraId != null) {
            val tool = ProtonExtras.tools.firstOrNull { it.id == layer.extraId } ?: return "unknown extra"
            val dir = ProtonExtras.installed(context, tool) ?: return "not installed"
            ProtonExtras.remove(context, tool, dir)
            return if (dir in ProtonExtras.installedAll(context, tool)) "could not remove ${layer.display}" else null
        }
        val ok = layer.dirs.all { !it.exists() || FileOps.delete(it) } && layer.manifests.all { !it.exists() || FileOps.delete(it) }
        layer.appId?.let { unqueue(CompatLayers.pendingFile(context), setOf(it)) }
        return if (ok) null else "could not remove ${layer.display}"
    }

    /** Makes [layer] Steam's default compatibility tool; null when it is not installed or not found. */
    fun setDefault(context: Context, layer: CompatLayers.Layer, protons: List<ComponentsManager.Proton>): ProtonDefault.Outcome? {
        if (!layer.installed) return null
        val aliases = CompatToolPrune.aliases(layer.display, layer.installDir, layer.appId) + setOfNotNull(layer.toolName)
        val proton = protons.firstOrNull { p ->
            aliases.any { it.equals(p.name, ignoreCase = true) } ||
                (layer.installDir != null && p.dir.name == layer.installDir) ||
                aliases.any { it.equals(p.dir.name, ignoreCase = true) }
        } ?: return null
        return ProtonDefault.request(context, proton)
    }

    fun steamInstallUrl(appId: Int) = "steam://install/$appId"

    /** The steam://install URLs still pending (already installed ones are dropped first). */
    fun flushPendingUrls(context: Context): List<String> {
        val file = CompatLayers.pendingFile(context)
        unqueue(file, installedAppIds(context))
        return pending(file).map(::steamInstallUrl)
    }

    private fun installedAppIds(context: Context): Set<Int> =
        CompatLayers.steamRoots(context).flatMap { SteamStorage.manifests(it)?.ids ?: emptySet() }.toSet()

    fun queue(context: Context, appIds: List<Int>): List<Int> = queue(CompatLayers.pendingFile(context), appIds)

    @Synchronized
    fun queue(file: File, appIds: List<Int>): List<Int> {
        val all = (pending(file) + appIds).distinct()
        file.parentFile?.mkdirs()
        val staged = File(file.path + ".staged")
        staged.writeText(writePending(all))
        if (!staged.renameTo(file)) {
            file.writeText(writePending(all))
            staged.delete()
        }
        return all
    }

    @Synchronized
    fun unqueue(file: File, installed: Set<Int>): List<Int> {
        val left = pending(file).filter { it !in installed }
        if (left.isNotEmpty()) file.writeText(writePending(left))
        else if (file.exists() && !file.delete()) file.writeText(writePending(emptyList()))
        return left
    }

    fun pending(file: File): List<Int> = parsePending(runCatching { file.readText() }.getOrNull())

    fun parsePending(text: String?): List<Int> {
        if (text.isNullOrBlank() || !Regex("\"version\"\\s*:\\s*1\\b").containsMatchIn(text)) return emptyList()
        val apps = Regex("\"apps\"\\s*:\\s*\\[(.*?)]", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
            .find(text)?.groupValues?.get(1) ?: return emptyList()
        return Regex("\\d+").findAll(apps).mapNotNull { it.value.toIntOrNull()?.takeIf { id -> id > 0 } }.distinct().toList()
    }

    fun writePending(apps: List<Int>): String = "{\"version\":1,\"apps\":[" + apps.distinct().joinToString(",") + "]}\n"
}

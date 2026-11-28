package com.droiddeck.launcher.storage

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.droiddeck.launcher.core.Downloader
import com.droiddeck.launcher.frontend.Library
import com.droiddeck.launcher.session.ComponentsManager
import com.droiddeck.launcher.session.ProtonExtras
import com.droiddeck.launcher.session.SessionState
import java.io.File

/** Observable state for the Compatibility layers manager, first-run install, and missing-tool prompts. */
object CompatLayersState {
    var rows by mutableStateOf<List<CompatLayers.Layer>>(emptyList())
        private set
    var busyId by mutableStateOf<String?>(null)
        private set
    var stage by mutableStateOf<String?>(null)
        private set
    var percent by mutableIntStateOf(-1)
        private set
    var problem by mutableStateOf<String?>(null)
    var result by mutableStateOf<String?>(null)
    var lastFreed by mutableStateOf<Long?>(null)
    var pruneBytes by mutableStateOf(0L)
        private set
    var prompt by mutableStateOf<LaunchPrompt?>(null)

    /** What the last finished job did, so its result and problem are told in the player's language. */
    enum class Action { INSTALL, REMOVE, DEFAULT, PRUNE }
    var lastAction by mutableStateOf<Action?>(null)
        private set
    var lastLayerId by mutableStateOf<String?>(null)
        private set

    data class LaunchPrompt(
        val gameName: String,
        val missing: List<CompatLayers.Missing>,
        val resume: () -> Unit,
        val cancel: () -> Unit,
    )

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var cancel: Downloader.Cancellation? = null

    fun refresh(context: Context) {
        val roots = CompatLayers.steamRoots(context)
        val mappings = HashMap<String, String>()
        for (root in roots) {
            val vdf = File(root, "config/config.vdf")
            if (vdf.isFile) runCatching { mappings.putAll(SteamStorage.compatMappings(vdf.readText())) }
        }
        val tools = CompatToolInventory.scan(roots, mappings, CompatToolCleanup.runningAppIds(context))
        val installed = tools.map { tool ->
            CompatLayers.Layer(
                id = if (tool.appId != null && !tool.x64Client) CompatLayers.appKey(tool.appId) else tool.key,
                appId = tool.appId,
                display = tool.name,
                family = tool.family,
                kind = tool.kind,
                source = when {
                    tool.family == CompatToolPrune.Family.CUSTOM_PROTON -> CompatLayers.Source.EXTRA
                    tool.appId == CompatToolPrune.PROTON_ARM -> CompatLayers.Source.CATALOG
                    else -> CompatLayers.Source.STEAM
                },
                typicalBytes = CompatToolPrune.KNOWN[tool.appId]?.typicalBytes ?: tool.sizeBytes,
                installedBytes = tool.sizeBytes,
                installed = true,
                isDefault = tool.mappedDefault,
                requiresAppId = tool.requireToolAppId,
                recommended = tool.appId == CompatToolPrune.PROTON_ARM || tool.appId == CompatToolPrune.SNIPER,
                extraId = extraIdFor(tool.name),
                catalogId = CompatToolPrune.KNOWN[tool.appId]?.catalogId,
                installDir = tool.dirs.firstOrNull()?.name,
                dirs = tool.dirs,
                manifests = tool.manifests,
                toolName = CompatToolPrune.officialToolName(tool.appId ?: -1) ?: tool.name,
            )
        }
        rows = CompatLayers.catalog(installed, CompatLayers.extrasOffered(ProtonExtras.offered(context).map { it.id }))
        pruneBytes = CompatToolPrune.decide(tools).freedBytes
        val pending = CompatLayersInstall.pending(CompatLayers.pendingFile(context)).toSet()
        if (pending.isNotEmpty()) {
            rows = rows.map { if (it.appId != null && it.appId in pending && !it.installed) it.copy() else it }
        }
    }

    private fun extraIdFor(name: String): String? {
        val n = name.lowercase()
        return when {
            n.startsWith("ge-proton") -> "ge"
            n.startsWith("proton-cachyos") -> "cachyos"
            n.startsWith("droiddeck-proton") -> ProtonExtras.OWN
            CompatToolPrune.isBionic(n) -> ProtonExtras.BIONIC
            else -> null
        }
    }

    fun install(context: Context, id: String, onDone: (String?) -> Unit = {}) {
        val layer = rows.firstOrNull { it.id == id } ?: return onDone("unknown")
        val app = context.applicationContext
        val catalog = rows
        start(app, id, onDone = onDone) { cancel ->
            CompatLayersInstall.install(app, layer, catalog, cancel) { p -> publish(p) }
        }
    }

    fun installRecommended(context: Context, onDone: (String?) -> Unit = {}) {
        val app = context.applicationContext
        val catalog = rows
        start(app, "recommended", onDone = onDone) { cancel ->
            CompatLayersInstall.installRecommended(app, catalog, cancel) { p -> publish(p) }
        }
    }

    fun remove(context: Context, id: String) {
        val layer = rows.firstOrNull { it.id == id } ?: return
        val app = context.applicationContext
        val mappings = mappings(app)
        start(app, id, installing = false) {
            CompatLayersInstall.remove(app, layer, CompatToolCleanup.runningAppIds(app), mappings)
        }
    }

    fun setDefault(context: Context, id: String): String? {
        val layer = rows.firstOrNull { it.id == id } ?: return "not installed"
        val outcome = CompatLayersInstall.setDefault(context, layer, ComponentsManager.protons(context))
        refresh(context)
        lastAction = Action.DEFAULT
        lastLayerId = id
        return if (outcome == null) "not installed" else null
    }

    fun prune(context: Context, onDone: (CompatToolCleanup.Result) -> Unit) {
        if (busyId != null || SessionState.running) {
            onDone(CompatToolCleanup.Result(CompatToolPrune.Plan(emptyList()), emptyList(), SessionState.running, if (SessionState.running) "session running" else "busy"))
            return
        }
        busyId = "prune"
        lastAction = Action.PRUNE
        lastLayerId = null
        problem = null
        result = null
        lastFreed = null
        val app = context.applicationContext
        Thread({
            val out = runCatching { CompatToolCleanup.run(app) }.getOrElse {
                CompatToolCleanup.Result(CompatToolPrune.Plan(emptyList()), emptyList(), false, it.message ?: it.javaClass.simpleName)
            }
            main.post {
                busyId = null
                lastFreed = out.freedBytes.takeIf { out.ok && out.removed.isNotEmpty() } ?: 0L.takeIf { out.ok }
                if (!out.ok) problem = out.error
                refresh(app)
                StorageState.refresh(app, force = true)
                onDone(out)
            }
        }, "compat-prune").start()
    }

    /**
     * Returns true when the game can start now. Otherwise shows a prompt and calls [resume] after
     * a successful install, or [cancel] if the player declines.
     */
    fun confirmLaunch(context: Context, game: Library.SteamGame, resume: () -> Unit, cancel: () -> Unit): Boolean {
        refresh(context)
        val mappings = mappings(context)
        val appId = game.appId.takeIf { it > 0 }?.toString()
        val toolName = appId?.let { mappings[it] } ?: mappings["0"]
        val wanted = toolName?.let { CompatLayers.layerForToolName(rows, it) }
            ?: rows.firstOrNull { it.isDefault }
            ?: rows.firstOrNull { it.appId == CompatToolPrune.PROTON_ARM }
            ?: rows.firstOrNull { it.recommended && it.kind == CompatToolPrune.Kind.PROTON }
        val missing = CompatLayers.missingFor(wanted, rows.filter { it.installed }.map { it.id }.toSet(), rows)
        if (missing.isEmpty()) return true
        prompt = LaunchPrompt(game.name, missing, resume, cancel)
        return false
    }

    fun dismissPrompt(proceed: Boolean, context: Context) {
        val current = prompt ?: return
        prompt = null
        if (!proceed) {
            current.cancel()
            return
        }
        val first = current.missing.firstOrNull()?.layer ?: return current.resume()
        val app = context.applicationContext
        val catalog = rows
        // The resume rides on this one job: it is handed to start() (not left in a shared field a
        // faster worker or an unrelated later job could pick up), and a busy manager cancels the launch.
        val started = start(app, first.id, onDone = { error -> if (error == null) current.resume() else current.cancel() }) { cancel ->
            CompatLayersInstall.install(app, first, catalog, cancel) { p -> publish(p) }
        }
        if (!started) prompt = null
    }

    /** The result or problem of the last job as a sentence in the app language; null when there is none. */
    fun message(context: Context): String? = message(context, lastAction, lastLayerId?.let { id ->
        rows.firstOrNull { it.id == id }?.display ?: id
    }, result, problem)

    internal fun message(context: Context, action: Action?, name: String?, result: String?, problem: String?): String? {
        val layer = name ?: context.getString(com.droiddeck.launcher.R.string.compat_layers_title)
        if (problem != null) {
            return when (problem) {
                "busy" -> context.getString(com.droiddeck.launcher.R.string.compat_layers_busy)
                "session running" -> context.getString(com.droiddeck.launcher.R.string.compat_layers_session_running)
                "in use" -> context.getString(com.droiddeck.launcher.R.string.compat_layers_in_use, layer)
                "cancelled" -> context.getString(com.droiddeck.launcher.R.string.compat_layers_cancelled)
                "not installed" -> context.getString(com.droiddeck.launcher.R.string.compat_layers_not_installed, layer)
                else -> {
                    val detail = when {
                        problem == "catalog unreachable" -> context.getString(com.droiddeck.launcher.R.string.compat_layers_offline)
                        // Internal sentences ("could not remove X", "unknown extra") are not shown as they are.
                        problem.startsWith("could not") || problem.startsWith("cannot") || problem.startsWith("unknown") ->
                            context.getString(com.droiddeck.launcher.R.string.compat_layers_try_again)
                        else -> problem
                    }
                    context.getString(
                        if (action == Action.REMOVE || action == Action.PRUNE) com.droiddeck.launcher.R.string.compat_layers_remove_failed
                        else com.droiddeck.launcher.R.string.compat_layers_failed,
                        layer, detail,
                    )
                }
            }
        }
        if (result == null) return null
        return when (action) {
            Action.REMOVE -> context.getString(com.droiddeck.launcher.R.string.compat_layers_removed_ok, layer)
            Action.DEFAULT -> context.getString(com.droiddeck.launcher.R.string.compat_layers_default_ok, layer)
            else -> context.getString(com.droiddeck.launcher.R.string.compat_layers_installed_ok, layer)
        }
    }

    private fun mappings(context: Context): Map<String, String> {
        val mappings = HashMap<String, String>()
        for (root in CompatLayers.steamRoots(context)) {
            val vdf = File(root, "config/config.vdf")
            if (vdf.isFile) runCatching { mappings.putAll(SteamStorage.compatMappings(vdf.readText())) }
        }
        return mappings
    }

    private fun publish(p: CompatLayersInstall.Progress) {
        main.post { stage = p.label; percent = p.percent }
    }

    /** Runs [work] off the main thread; false (and onDone("busy")) when another job holds the manager. */
    private fun start(context: Context, id: String, installing: Boolean = true, onDone: (String?) -> Unit = {}, work: (Downloader.Cancellation?) -> String?): Boolean {
        if (busyId != null) {
            onDone("busy")
            return false
        }
        val cancellation = Downloader.Cancellation()
        cancel = cancellation
        busyId = id
        lastAction = if (installing) Action.INSTALL else Action.REMOVE
        lastLayerId = id
        problem = null
        result = null
        stage = null
        percent = -1
        val app = context.applicationContext
        Thread({
            val error = runCatching { work(cancellation) }.getOrElse { it.message ?: it.javaClass.simpleName }
            main.post {
                busyId = null
                cancel = null
                if (error != null) problem = error else result = id
                refresh(app)
                onDone(error)
            }
        }, if (installing) "compat-install" else "compat-remove").start()
        return true
    }
}

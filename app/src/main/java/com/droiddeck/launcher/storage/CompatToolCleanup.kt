package com.droiddeck.launcher.storage

import android.content.Context
import android.util.Log
import com.droiddeck.launcher.files.FileOps
import com.droiddeck.launcher.agent.AgentGuest
import com.droiddeck.launcher.session.SessionPrefs
import com.droiddeck.launcher.session.SessionState
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Applies [CompatToolPrune] on disk, with a manual action and an auto pass that is off by default. */
object CompatToolCleanup {
    private const val TAG = "CompatToolCleanup"

    data class Result(
        val plan: CompatToolPrune.Plan,
        val removed: List<CompatToolPrune.Tool>,
        val skippedRunning: Boolean,
        val error: String? = null,
    ) {
        val freedBytes: Long get() = removed.sumOf { it.sizeBytes }
        val ok: Boolean get() = error == null
    }

    fun plan(context: Context): CompatToolPrune.Plan {
        val roots = CompatLayers.steamRoots(context)
        val mappings = HashMap<String, String>()
        for (root in roots) {
            val vdf = File(root, "config/config.vdf")
            if (vdf.isFile) runCatching { mappings.putAll(SteamStorage.compatMappings(vdf.readText())) }
        }
        val running = runningAppIds(context)
        val tools = CompatToolInventory.scan(roots, mappings, running)
        return CompatToolPrune.decide(tools)
    }

    fun runningAppIds(context: Context? = null): Set<String> {
        if (!SessionState.running) return emptySet()
        val snap = context?.let { AgentGuest.focus(it) }
        val id = snap?.optLong("focusedApp")?.takeIf { snap.has("focusedApp") && it > 0 }?.toString()
        // Unknown running title still protects the default tool via CompatToolPrune.usedByRunning.
        return setOf(id ?: "running")
    }

    /**
     * Deletes the tools [CompatToolPrune] marked for removal. Refuses the whole pass if a Steam session
     * is running unless [allowDuringSession] is set, and never deletes a tool a running game is using.
     */
    @Synchronized   // A18: the auto pass and the Clean up button never delete the same trees at once
    fun run(context: Context, allowDuringSession: Boolean = false, now: Long = System.currentTimeMillis()): Result {
        if (SessionState.running && !allowDuringSession) {
            return Result(CompatToolPrune.Plan(emptyList()), emptyList(), skippedRunning = true, error = "session running")
        }
        val decided = plan(context)
        val removable = decided.remove.filter { !it.usedByRunning && !it.x64Client && !it.shippedArmOrCustom }
        val removed = ArrayList<CompatToolPrune.Tool>()
        for (tool in removable) {
            if (SessionState.running && !allowDuringSession) break
            if (tool.usedByRunning) continue
            val ok = tool.dirs.all { !it.exists() || FileOps.delete(it) } &&
                tool.manifests.all { !it.exists() || FileOps.delete(it) }
            if (ok) {
                removed.add(tool)
                log(context, now, "removed ${tool.name} (${tool.sizeBytes} bytes) reason=${decided.decisions.firstOrNull { it.tool.key == tool.key }?.removeWhy}")
            } else {
                log(context, now, "failed to remove ${tool.name}")
                return Result(decided, removed, skippedRunning = false, error = "could not remove ${tool.name}")
            }
        }
        log(context, now, "cleanup freed ${removed.sumOf { it.sizeBytes }} bytes; kept ${decided.keep.size}, removed ${removed.size}")
        return Result(decided, removed, skippedRunning = false)
    }

    private val pendingAfterUpdate = java.util.concurrent.atomic.AtomicBoolean(false)

    fun noteSteamToolsSettled() {
        pendingAfterUpdate.set(true)
    }

    /** Runs only when the auto toggle is on, no session is up, and a Steam tool update has settled. */
    fun maybeAuto(context: Context): Result? {
        if (!SessionPrefs.autoCleanupCompatTools(context)) return null
        if (SessionState.running) return null
        if (!pendingAfterUpdate.compareAndSet(true, false)) return null   // A18: one claimant per update
        val result = run(context)
        Log.i(TAG, "auto cleanup: removed ${result.removed.size}, freed ${result.freedBytes}, error=${result.error}")
        return result
    }

    fun log(context: Context, now: Long, line: String) {
        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(now))
        val text = "$stamp $line"
        Log.i(TAG, line)
        runCatching {
            val file = CompatLayers.cleanupLog(context)
            file.parentFile?.mkdirs()
            trimLog(file)
            file.appendText(text + "\n")
        }.onFailure { Log.w(TAG, "could not write the cleanup log", it) }
    }

    /** A11: once the log passes [limit] bytes keep only its newest lines, up to half of [limit]. */
    fun trimLog(file: File, limit: Long = 256L * 1024) {
        if (!file.isFile || file.length() <= limit) return
        val lines = file.readLines()
        val kept = ArrayDeque<String>()
        var size = 0L
        for (line in lines.asReversed()) {
            val n = line.toByteArray().size + 1L
            if (size + n > limit / 2) break
            kept.addFirst(line)
            size += n
        }
        file.writeText(if (kept.isEmpty()) "" else kept.joinToString("\n", postfix = "\n"))
    }
}

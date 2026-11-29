package com.droiddeck.launcher.session

import android.content.Context
import com.droiddeck.launcher.R
import com.droiddeck.launcher.runtime.LinuxRuntime
import com.droiddeck.launcher.runtime.LinuxRuntimeInstaller
import com.droiddeck.launcher.runtime.RuntimeInstallService
import kotlinx.coroutines.flow.MutableStateFlow

/** What first run installs by itself, in the order it is needed, and how far each part has got. */
object Onboarding {
    enum class Step { RUNTIME, PROTON, STEAM }

    data class Progress(val label: String, val percent: Int)

    data class Facts(val runtime: Boolean = true, val proton: Boolean = true, val steam: Boolean = true)

    enum class State { DONE, ACTIVE, WAITING, FAILED }

    data class Row(val step: Step, val state: State, val label: String?, val percent: Int)

    val active = MutableStateFlow<Map<Step, Progress>>(emptyMap())
    val failed = MutableStateFlow<Map<Step, String>>(emptyMap())
    val facts = MutableStateFlow(Facts())

    @Volatile private var appContext: Context? = null
    private var hold: (() -> Unit)? = null

    /** The setup screens belong to the first run; later runtime, Proton and Steam client updates keep the usual Play button. */
    val firstRun = MutableStateFlow(true)

    fun attach(context: Context) {
        appContext = context.applicationContext
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        var done = prefs.getBoolean(KEY_FIRST_RUN_DONE, false)
        if (!done && runCatching { installedAndReady(context) }.getOrDefault(false)) {
            done = true
            prefs.edit().putBoolean(KEY_FIRST_RUN_DONE, true).apply()
        }
        firstRun.value = !done
    }

    /** Everything first run installs is in place, with the same Proton rule as [recheck]. */
    private fun installedAndReady(context: Context): Boolean {
        return LinuxRuntime.isInstalled(context) && !SteamClientPrefetch.pending(context) &&
            com.droiddeck.launcher.storage.CompatLayers.readyForFirstRun(context)
    }

    private const val PREFS = "onboarding"
    private const val KEY_FIRST_RUN_DONE = "first_run_done"

    private fun markFirstRunDone() {
        val context = appContext ?: return
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_FIRST_RUN_DONE, true).apply()
        firstRun.value = false
    }

    /** Keeps the process in the foreground, with one notification, while a step downloads and the runtime installer is not already doing so. */
    @Synchronized private fun keepAlive() {
        val context = appContext ?: return
        val running = active.value
        if (running.isNotEmpty() && !LinuxRuntimeInstaller.isBusy()) {
            if (hold == null) hold = RuntimeInstallService.holdForPackage(context, context.getString(R.string.onboarding_title))
            val rows = rows(running, failed.value, facts.value)
            RuntimeInstallService.packageProgress(running.values.first().label, overall(rows))
        } else {
            hold?.invoke()
            hold = null
        }
    }

    @Synchronized fun recheck(context: Context) {
        val runtime = LinuxRuntime.isInstalled(context)
        facts.value = Facts(
            runtime = runtime,
            proton = com.droiddeck.launcher.storage.CompatLayers.readyForFirstRun(context),
            steam = runtime && !SteamClientPrefetch.pending(context),
        )
        dropFinished(protonBusy = com.droiddeck.launcher.storage.CompatLayersState.busyId != null ||
            ProtonExtras.installInProgress)
        settle()
    }

    /**
     * Test 16: a step whose part is now in place and that nothing is still installing loses its stale progress
     * row. "Install recommended" (Test 12) only rechecked, so its last report stayed ACTIVE forever: runtime 20 +
     * compatibility layers 30 = "Getting ready · 50%", with the Play button disabled.
     */
    @Synchronized internal fun dropFinished(protonBusy: Boolean) {
        val f = facts.value
        val stale = active.value.keys.filter { step ->
            when (step) {
                Step.PROTON -> f.proton && !protonBusy
                Step.RUNTIME -> f.runtime && !LinuxRuntimeInstaller.isBusy()
                Step.STEAM -> f.steam && !SteamClientPrefetch.running()
            }
        }
        if (stale.isEmpty()) return
        active.value = active.value - stale.toSet()
        stale.forEach { changedAt.remove(it) }
        keepAlive()
    }

    // --- Test 16: stall watchdog ------------------------------------------------------------------------------
    /** No new progress for this long: say so, name the step and let Play start anyway. */
    const val STALL_MS = 3 * 60_000L
    /** The Steam client prefetch is given up after this long without progress; Play downloads it in the session. */
    const val GIVE_UP_MS = 10 * 60_000L

    @Volatile internal var clock: () -> Long = { android.os.SystemClock.elapsedRealtime() }
    private val changedAt = java.util.concurrent.ConcurrentHashMap<Step, Long>()

    /** The active step that has not moved for [STALL_MS] (the oldest one), or null. */
    fun stalled(now: Long = clock()): Step? = active.value.keys
        .mapNotNull { step -> changedAt[step]?.let { step to it } }
        .filter { now - it.second >= STALL_MS }
        .minByOrNull { it.second }?.first

    fun stalledFor(step: Step, now: Long = clock()): Long = changedAt[step]?.let { now - it } ?: 0L

    /** The step the button names: the first active one in install order. */
    fun currentStep(): Step? = Step.entries.firstOrNull { it in active.value }

    fun currentLabel(): String? = currentStep()?.let { active.value[it]?.label }

    fun stepName(step: Step): Int = when (step) {
        Step.RUNTIME -> R.string.onboarding_step_runtime
        Step.PROTON -> R.string.onboarding_step_proton
        Step.STEAM -> R.string.onboarding_step_steam
    }

    /**
     * A Steam client prefetch with no progress for [GIVE_UP_MS] is stopped (what arrived is kept and the session's
     * own install resumes it), so the home screen never waits on it forever. True when it was given up just now.
     */
    @Volatile internal var cancelSteamPrefetch: () -> Unit = { SteamClientPrefetch.cancel() }

    fun giveUpStuckSteam(now: Long = clock()): Boolean {
        if (Step.STEAM !in active.value || stalledFor(Step.STEAM, now) < GIVE_UP_MS) return false
        cancelSteamPrefetch()
        finish(Step.STEAM)
        return true
    }

    /** A new attempt starts from zero once everything is ready, whichever screen is showing. */
    @Synchronized fun settle() {
        if (!pending(rows(active.value, failed.value, facts.value))) {
            resetProgress()
            markFirstRunDone()
        }
    }

    fun report(step: Step, label: String, percent: Int) {
        failed.value = failed.value - step
        val next = Progress(label, percent)
        if (active.value[step] != next || !changedAt.containsKey(step)) changedAt[step] = clock()
        active.value = active.value + (step to next)
        keepAlive()
    }

    fun finish(step: Step) {
        active.value = active.value - step
        failed.value = failed.value - step
        changedAt.remove(step)
        keepAlive()
    }

    fun fail(step: Step, message: String) {
        changedAt.remove(step)
        active.value = active.value - step
        failed.value = failed.value + (step to message)
        keepAlive()
    }

    fun rows(active: Map<Step, Progress>, failed: Map<Step, String>, facts: Facts): List<Row> = Step.entries.map { step ->
        val ready = when (step) { Step.RUNTIME -> facts.runtime; Step.PROTON -> facts.proton; Step.STEAM -> facts.steam }
        val progress = active[step]
        when {
            progress != null -> Row(step, State.ACTIVE, progress.label, progress.percent)
            failed[step] != null -> Row(step, State.FAILED, failed[step], -1)
            ready -> Row(step, State.DONE, null, 100)
            else -> Row(step, State.WAITING, null, -1)
        }
    }

    fun pending(rows: List<Row>): Boolean = rows.any { it.state != State.DONE }

    /** Whether first-run downloads are under way, as the home screen decides it. */
    fun settling(): Boolean = firstRun.value && active.value.isNotEmpty() && pending(rows(active.value, failed.value, facts.value))

    @Volatile private var highWater = 0

    @Synchronized internal fun resetProgress() { highWater = 0 }

    /**
     * The aggregate fraction of the whole first-run work, weighting each step by what it downloads: about 290 MB, 630 MB and 1,050 MB.
     * Steps download first and install later, restarting their own percent, so the figure only moves forward until everything is done.
     */
    @Synchronized fun overall(rows: List<Row>): Int {
        val measured = measure(rows)
        if (!pending(rows)) {
            highWater = 0
            return measured
        }
        highWater = maxOf(highWater, measured)
        return highWater
    }

    internal fun measure(rows: List<Row>): Int {
        val weights = mapOf(Step.RUNTIME to 20, Step.PROTON to 30, Step.STEAM to 50)
        val total = weights.values.sum()
        val got = rows.sumOf { row ->
            val w = weights.getValue(row.step)
            when (row.state) {
                State.DONE -> w
                State.ACTIVE -> if (row.percent >= 0) w * row.percent / 100 else 0
                else -> 0
            }
        }
        return got * 100 / total
    }
}

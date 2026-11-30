package com.droiddeck.launcher.session

import java.io.File

/**
 * The process side of ending a session: SIGTERM first so Steam, wineserver and proot can save,
 * then SIGKILL after a grace period, then a sweep of everything the tree left behind. Kept free of
 * Android types (signals and /proc are injectable) so the order and the "nothing survives" promise
 * are unit-tested against real Linux processes. Future Magic Deck, GPL-3.0 (DroidDeck fork).
 */
object ProcessTeardown {
    const val SIGKILL = 9
    const val SIGTERM = 15

    fun interface Signals {
        fun send(pid: Int, signal: Int)
    }

    /** Pid, parent pid, start time (clock ticks) and state letter, from /proc/<pid>/stat. */
    data class Stat(val ppid: Int, val startTime: Long, val state: Char)

    enum class Step { SAVE, TERM_ROOT, KILL_ROOT, SWEEP_TREE, RECHECK }

    data class Result(val steps: List<Step>, val swept: Int, val survivors: List<Int>)

    fun readStat(pid: Int, proc: File = File("/proc")): Stat? {
        val stat = try { File(proc, "$pid/stat").readText() } catch (e: Exception) { return null }
        val close = stat.lastIndexOf(')')
        if (close < 0 || close + 2 >= stat.length) return null
        val fields = stat.substring(close + 2).trim().split(Regex("\\s+"))
        if (fields.size < 20) return null
        return try {
            Stat(fields[1].toInt(), fields[19].toLong(), fields[0].firstOrNull() ?: '?')
        } catch (e: NumberFormatException) {
            null
        }
    }

    /** A zombie or dead entry has already exited; only its parent's wait() is outstanding. */
    fun alive(pid: Int, proc: File = File("/proc")): Boolean {
        if (!File(proc, pid.toString()).exists()) return false
        val state = readStat(pid, proc)?.state ?: return File(proc, pid.toString()).exists()
        return state != 'Z' && state != 'X'
    }

    fun sameProcess(pid: Int, startTime: Long, proc: File = File("/proc")): Boolean =
        readStat(pid, proc)?.let { it.startTime == startTime && it.state != 'Z' && it.state != 'X' } == true

    fun waitForExit(pid: Int, timeoutMs: Long, proc: File = File("/proc")): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (!alive(pid, proc)) return true
            try { Thread.sleep(25) } catch (e: InterruptedException) { return false }
        }
        return !alive(pid, proc)
    }

    /** Every process below [root] (breadth first), with its start time so pid reuse is caught. */
    fun descendants(root: Int, me: Int, proc: File = File("/proc")): List<Pair<Int, Long>> {
        val started = HashMap<Int, Long>()
        val children = HashMap<Int, MutableList<Int>>()
        proc.listFiles()?.forEach { entry ->
            val pid = entry.name.toIntOrNull() ?: return@forEach
            val stat = readStat(pid, proc) ?: return@forEach
            started[pid] = stat.startTime
            children.getOrPut(stat.ppid) { ArrayList() }.add(pid)
        }
        val out = ArrayList<Pair<Int, Long>>()
        val seen = HashSet<Int>()
        val queue = ArrayDeque<Int>().apply { add(root) }
        while (queue.isNotEmpty()) {
            for (kid in children[queue.removeFirst()] ?: continue) {
                if (kid <= 1 || kid == me || kid == root || !seen.add(kid)) continue
                val whenStarted = started[kid] ?: continue
                out.add(Pair(kid, whenStarted))
                queue.add(kid)
            }
        }
        return out
    }

    /**
     * Ends [root] and its whole tree: [save] (wineserver registry flush) on the snapshot of the
     * tree, SIGTERM to the root, SIGKILL if it outlives [graceMs], SIGKILL to every descendant that
     * is still the same process, then a re-check that kills anything still standing and reports it.
     */
    fun endTree(
        root: Int,
        expectedStartTime: Long?,
        graceMs: Long,
        signals: Signals,
        me: Int,
        proc: File = File("/proc"),
        recheckMs: Long = 500,
        save: (List<Pair<Int, Long>>) -> Unit = {},
    ): Result {
        val steps = ArrayList<Step>()
        fun stillSameProcess(): Boolean = expectedStartTime == null || readStat(root, proc)?.startTime == expectedStartTime
        if (!stillSameProcess()) return Result(steps, 0, emptyList())
        val tree = descendants(root, me, proc)
        if (!stillSameProcess()) return Result(steps, 0, emptyList())
        steps.add(Step.SAVE)
        save(tree)
        steps.add(Step.TERM_ROOT)
        signals.send(root, SIGTERM)
        if (!waitForExit(root, graceMs, proc)) {
            if (stillSameProcess()) {
                steps.add(Step.KILL_ROOT)
                signals.send(root, SIGKILL)
            }
        }
        steps.add(Step.SWEEP_TREE)
        var swept = 0
        for ((pid, started) in tree) {
            if (!sameProcess(pid, started, proc)) continue
            signals.send(pid, SIGKILL)
            swept++
        }
        steps.add(Step.RECHECK)
        val deadline = System.currentTimeMillis() + recheckMs
        var survivors = tree.filter { (pid, started) -> sameProcess(pid, started, proc) }
        while (survivors.isNotEmpty() && System.currentTimeMillis() < deadline) {
            survivors.forEach { (pid, _) -> signals.send(pid, SIGKILL) }
            try { Thread.sleep(25) } catch (e: InterruptedException) { break }
            survivors = survivors.filter { (pid, started) -> sameProcess(pid, started, proc) }
        }
        return Result(steps, swept, survivors.map { it.first })
    }

    /** Processes whose executable lives inside the guest rootfs (proot lost track of them). */
    fun guestLeftovers(rootfs: File, me: Int, spared: Set<Int>, proc: File = File("/proc")): List<Int> {
        val prefix = try { rootfs.canonicalPath } catch (e: Exception) { return emptyList() } + "/"
        val procs = proc.listFiles { f -> f.name.all { it.isDigit() } } ?: return emptyList()
        return procs.mapNotNull { entry ->
            val pid = entry.name.toIntOrNull() ?: return@mapNotNull null
            if (pid == me || pid in spared) return@mapNotNull null
            val exe = try { File(entry, "exe").canonicalPath } catch (e: Exception) { return@mapNotNull null }
            if (exe.startsWith(prefix)) pid else null
        }.sorted()
    }
}

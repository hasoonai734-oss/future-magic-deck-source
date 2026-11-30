package com.droiddeck.launcher.session

import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * End Steam session: the shutdown order (save, SIGTERM, SIGKILL after the grace, sweep, re-check)
 * and "no process left behind", against real Linux process trees on the test host.
 */
class ProcessTeardownTest {
    private val me = File("/proc/self").canonicalFile.name.toIntOrNull() ?: -1
    private val started = ArrayList<Process>()
    private val roots = ArrayList<Int>()
    private val sent = java.util.Collections.synchronizedList(ArrayList<Pair<Int, Int>>())
    private val hostSignals = ProcessTeardown.Signals { pid, signal ->
        sent.add(pid to signal)
        ProcessBuilder("kill", "-$signal", "$pid").redirectErrorStream(true).start().waitFor(5, TimeUnit.SECONDS)
    }

    @After fun cleanUp() {
        roots.forEach { root ->
            (ProcessTeardown.descendants(root, me).map { it.first } + root).forEach {
                runCatching { ProcessBuilder("kill", "-9", "$it").start().waitFor(5, TimeUnit.SECONDS) }
            }
        }
        started.forEach { it.destroyForcibly() }
    }

    private fun linuxProc() = assumeTrue(File("/proc/self/stat").exists())

    /** A shell (the stand-in for proot) with [kids] sleeping children; returns the shell and its children. */
    private fun spawnTree(kids: Int, ignoreTerm: Boolean): Pair<Int, List<Int>> {
        val trap = if (ignoreTerm) "trap '' TERM; " else ""
        val body = (1..kids).joinToString(" ") { "sleep 300 &" }
        val p = ProcessBuilder("sh", "-c", "echo \$\$; exec >/dev/null; $trap$body wait").start()
        started.add(p)
        val root = p.inputStream.bufferedReader().readLine()!!.trim().toInt()
        roots.add(root)
        val deadline = System.currentTimeMillis() + 5000
        var tree = emptyList<Int>()
        while (System.currentTimeMillis() < deadline) {
            tree = ProcessTeardown.descendants(root, me).map { it.first }
            if (tree.size >= kids) break
            Thread.sleep(20)
        }
        assertEquals("children of the stand-in session", kids, tree.size)
        return root to tree
    }

    @Test fun readStat_readsOwnProcess() {
        linuxProc()
        val stat = ProcessTeardown.readStat(me)
        assertNotNull(stat)
        assertTrue(stat!!.startTime > 0)
        assertTrue(ProcessTeardown.alive(me))
    }

    @Test fun gracefulRoot_isTermedThenTreeSwept_noSurvivors() {
        linuxProc()
        val (root, kids) = spawnTree(3, ignoreTerm = false)
        val savedBeforeTerm = ArrayList<Int>()
        val result = ProcessTeardown.endTree(root, null, graceMs = 3000, signals = hostSignals, me = me,
            save = { tree -> savedBeforeTerm.addAll(tree.map { it.first }); assertTrue("save runs before any signal", sent.isEmpty()) })
        assertEquals(kids.sorted(), savedBeforeTerm.sorted())
        assertEquals(listOf(ProcessTeardown.Step.SAVE, ProcessTeardown.Step.TERM_ROOT, ProcessTeardown.Step.SWEEP_TREE,
            ProcessTeardown.Step.RECHECK), result.steps)
        assertEquals("first signal is SIGTERM to the root", root to ProcessTeardown.SIGTERM, sent.first())
        assertTrue(result.survivors.isEmpty())
        (kids + root).forEach { assertTrue("pid $it left running", ProcessTeardown.waitForExit(it, 3000)) }
    }

    @Test fun rootIgnoringTerm_isKilledAfterGrace_noSurvivors() {
        linuxProc()
        val (root, kids) = spawnTree(2, ignoreTerm = true)
        val t0 = System.currentTimeMillis()
        val result = ProcessTeardown.endTree(root, null, graceMs = 400, signals = hostSignals, me = me)
        assertTrue("waited the grace period before SIGKILL", System.currentTimeMillis() - t0 >= 380)
        assertEquals(listOf(ProcessTeardown.Step.SAVE, ProcessTeardown.Step.TERM_ROOT, ProcessTeardown.Step.KILL_ROOT,
            ProcessTeardown.Step.SWEEP_TREE, ProcessTeardown.Step.RECHECK), result.steps)
        val rootSignals = sent.filter { it.first == root }.map { it.second }
        assertEquals(listOf(ProcessTeardown.SIGTERM, ProcessTeardown.SIGKILL), rootSignals.take(2))
        assertTrue(result.survivors.isEmpty())
        (kids + root).forEach { assertTrue("pid $it left running", ProcessTeardown.waitForExit(it, 3000)) }
    }

    @Test fun reusedPid_isNotSignalled() {
        linuxProc()
        val (root, _) = spawnTree(1, ignoreTerm = false)
        val real = ProcessTeardown.readStat(root)!!.startTime
        val result = ProcessTeardown.endTree(root, real + 1, graceMs = 100, signals = hostSignals, me = me)
        assertTrue(result.steps.isEmpty())
        assertTrue(sent.isEmpty())
        assertTrue(ProcessTeardown.alive(root))
    }

    @Test fun descendants_neverIncludesSelfOrInit() {
        linuxProc()
        val all = ProcessTeardown.descendants(1, me).map { it.first }
        assertFalse(me in all)
        assertFalse(1 in all)
    }

    private fun fakeProc(): Pair<File, File> {
        val base = Files.createTempDirectory("fmd-proc").toFile()
        base.deleteOnExit()
        return File(base, "proc").apply { mkdirs() } to File(base, "linuxfs").apply { mkdirs() }
    }

    private fun fakePid(proc: File, pid: Int, exe: File, state: Char = 'S', ppid: Int = 1) {
        val dir = File(proc, "$pid").apply { mkdirs() }
        exe.parentFile?.mkdirs(); exe.writeText("")
        Files.createSymbolicLink(File(dir, "exe").toPath(), exe.toPath())
        val tail = (List(17) { "0" } + "777").joinToString(" ")
        File(dir, "stat").writeText("$pid (x y) $state $ppid $tail 0 0\n")
    }

    @Test fun guestLeftovers_findsOnlyProcessesRunningFromTheGuestRootfs() {
        val (proc, rootfs) = fakeProc()
        val outside = File(proc.parentFile, "system/bin/sh")
        fakePid(proc, 101, File(rootfs, "usr/lib/steam/steam"))
        fakePid(proc, 102, File(rootfs, "usr/bin/gamescope"))
        fakePid(proc, 103, File(rootfs, "opt/proton/bin/wine64-preloader"))
        fakePid(proc, 104, File(rootfs, "usr/bin/pulseaudio"))
        fakePid(proc, 200, outside)
        fakePid(proc, 300, File(rootfs, "usr/bin/kept-terminal"))
        fakePid(proc, 400, File(rootfs, "usr/bin/self"))
        File(proc.parentFile, "linuxfs-other/usr/bin/x").let { fakePid(proc, 500, it) }
        assertEquals(listOf(101, 102, 103, 104), ProcessTeardown.guestLeftovers(rootfs, me = 400, spared = setOf(300), proc = proc))
    }

    @Test fun zombieOrDeadEntries_countAsExited() {
        val (proc, rootfs) = fakeProc()
        fakePid(proc, 11, File(rootfs, "a"), state = 'Z')
        fakePid(proc, 12, File(rootfs, "b"), state = 'X')
        fakePid(proc, 13, File(rootfs, "c"), state = 'S')
        assertFalse(ProcessTeardown.alive(11, proc))
        assertFalse(ProcessTeardown.alive(12, proc))
        assertTrue(ProcessTeardown.alive(13, proc))
        assertFalse(ProcessTeardown.alive(14, proc))
        assertTrue(ProcessTeardown.waitForExit(11, 10, proc))
        assertEquals(ProcessTeardown.Stat(1, 777, 'S'), ProcessTeardown.readStat(13, proc))
    }
}

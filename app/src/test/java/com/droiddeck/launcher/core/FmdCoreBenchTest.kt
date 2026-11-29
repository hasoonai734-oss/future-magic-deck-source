package com.droiddeck.launcher.core

import com.droiddeck.launcher.a11y.SteamFocusLabel
import com.droiddeck.launcher.session.SteamClientPrefetch
import com.droiddeck.launcher.storage.CompatToolInventory
import com.droiddeck.launcher.storage.CompatToolPrune
import com.droiddeck.launcher.storage.SteamStorage
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.DataOutputStream
import java.io.File
import kotlin.random.Random

/**
 * Test 18 benchmark, Kotlin vs Rust (through JNI, as the app calls it) on the same inputs. Runs only with
 * FMD_BENCH=1; writes a Markdown table to FMD_BENCH_OUT and the inputs to FMD_BENCH_INPUTS for the native bench.
 */
class FmdCoreBenchTest {
    private class Case(val name: String, val inputs: List<String>, val kotlin: (String) -> Any?, val rust: (String) -> Any?)

    // java.lang.management is not on the Android compile classpath; the test JVM has it.
    private val threads: Any = Class.forName("java.lang.management.ManagementFactory").getMethod("getThreadMXBean").invoke(null)
    private val allocated = Class.forName("com.sun.management.ThreadMXBean").getMethod("getThreadAllocatedBytes", Long::class.javaPrimitiveType)
    private fun allocatedBytes(id: Long): Long = allocated.invoke(threads, id) as Long

    private fun measure(inputs: List<String>, f: (String) -> Any?): Pair<Double, Double> {
        var sink = 0
        repeat(3) { inputs.forEach { sink += f(it).hashCode() } }
        val times = ArrayList<Double>()
        var bytes = 0.0
        repeat(7) {
            val id = Thread.currentThread().id
            val a0 = allocatedBytes(id)
            val t0 = System.nanoTime()
            inputs.forEach { sink += f(it).hashCode() }
            val t = System.nanoTime() - t0
            bytes = (allocatedBytes(id) - a0).toDouble() / inputs.size
            times += t.toDouble() / inputs.size
        }
        if (sink == 42) println("")
        return times.sorted()[times.size / 2] to bytes
    }

    @Test fun benchmark() {
        assumeTrue(System.getenv("FMD_BENCH") == "1")
        FmdCore.forceKotlin = false
        check(FmdCore.active) { "libfmd_core not loaded: ${FmdCore.loadError}" }
        val rnd = Random(7)
        val fixtures = Corpus.fixtures()
        val acf = Corpus.FIXTURES.filter { "AppState" in it }
        val big = fixtures.filter { it.length > 5_000 }.ifEmpty { listOf(Corpus.FIXTURES[0].repeat(40)) }
        val generated = List(5_000) { Corpus.generated(rnd) }
        val focus = List(5_000) { Corpus.generated(rnd) } + listOf("Library, Button", "\u200E1-0-1-0-2\u200F", "  المكتبة  ،  زر  ")
        val prefetch = List(5_000) { i -> "downloading Steam: steam_client_ubuntu12, ${i % 310} of 309 MB" }
        val cases = listOf(
            Case("manifest (real .acf)", acf, { SteamStorage.parseManifestKotlin(File("appmanifest_1.acf"), it) }, { FmdCore.manifest(it) }),
            Case("manifest (${big.size} large VDF/ACF files, up to ${big.maxOf { it.length } / 1024} KB)", big, { SteamStorage.parseManifestKotlin(File("appmanifest_1.acf"), it) }, { FmdCore.manifest(it) }),
            Case("manifest (generated)", generated, { SteamStorage.parseManifestKotlin(File("appmanifest_1.acf"), it) }, { FmdCore.manifest(it) }),
            Case("compatMappings (config.vdf)", listOf(Corpus.FIXTURES[6]), { SteamStorage.compatMappingsKotlin(it) }, { FmdCore.compatMappings(it) }),
            Case("compatMappings (large config.vdf)", fixtures.filter { "CompatToolMapping" in it && it.length > 100_000 }.ifEmpty { listOf(Corpus.FIXTURES[6]) },
                { SteamStorage.compatMappingsKotlin(it) }, { FmdCore.compatMappings(it) }),
            Case("compatToolName", listOf(Corpus.FIXTURES[5]), { SteamStorage.compatToolNameKotlin(it) }, { FmdCore.compatToolName(it) }),
            Case("requireToolAppId (vdf+toml)", listOf(Corpus.FIXTURES[3], Corpus.FIXTURES[4]), { CompatToolPrune.parseRequireToolAppIdKotlin(it) }, { FmdCore.requireToolAppId(it) }),
            Case("installDirOk", generated, { CompatToolInventory.installDirOkKotlin(it) }, { FmdCore.installDirOk(it) }),
            Case("prefetch parse", prefetch, { SteamClientPrefetch.parseKotlin(it) }, { FmdCore.prefetchParse(it) }),
            Case("focus clean", focus, { SteamFocusLabel.cleanKotlin(it) }, { FmdCore.focusClean(it) }),
            Case("focus isCode", focus, { SteamFocusLabel.isCodeKotlin(it) }, { FmdCore.focusIsCode(it) }),
        )
        val rows = StringBuilder("| Function | Inputs | Kotlin ns/call | Rust (JNI) ns/call | Speed-up | Kotlin heap B/call | Rust JVM heap B/call |\n|---|---|---|---|---|---|---|\n")
        for (c in cases) {
            val (kt, kb) = measure(c.inputs, c.kotlin)
            val (rs, rb) = measure(c.inputs, c.rust)
            rows.append("| ${c.name} | ${c.inputs.size} | ${"%.0f".format(kt)} | ${"%.0f".format(rs)} | ${"%.2f".format(kt / rs)}x | ${"%.0f".format(kb)} | ${"%.0f".format(rb)} |\n")
        }
        println(rows)
        System.getenv("FMD_BENCH_OUT")?.let { File(it).writeText(rows.toString()) }
        System.getenv("FMD_BENCH_INPUTS")?.let { path ->
            DataOutputStream(File(path).outputStream().buffered()).use { out ->
                for ((kind, list) in listOf("manifest" to acf, "manifest_big" to big, "manifest_gen" to generated, "focus" to focus, "prefetch" to prefetch)) {
                    for (s in list) { out.writeUTF(kind); out.writeInt(s.length); s.forEach { out.writeChar(it.code) } }
                }
            }
        }
    }
}

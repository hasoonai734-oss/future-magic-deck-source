package com.droiddeck.launcher.core

import com.droiddeck.launcher.a11y.SteamFocusLabel
import com.droiddeck.launcher.session.SteamClientPrefetch
import com.droiddeck.launcher.storage.CompatToolInventory
import com.droiddeck.launcher.storage.CompatToolPrune
import com.droiddeck.launcher.storage.SteamStorage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import kotlin.random.Random

/**
 * Test 18: the Rust parsers (libfmd_core, host build) and the Kotlin parsers give identical output on the
 * existing corpora (fixtures, every line of every test source, real Steam VDFs when FMD_CORPUS_DIR is set) plus
 * generated and mutated inputs. FMD_PARITY_CASES scales the generated part (default 20,000 per run).
 */
class FmdCoreParityTest {
    private val cases = System.getenv("FMD_PARITY_CASES")?.toIntOrNull() ?: 20_000

    // Audit round 2: parity tests switch the Rust core on; put the JVM-wide switch back afterwards so a
    // run with -Dfmd.core.kotlin=true really tests the Kotlin fallback in every later test of this JVM.
    private val forceKotlinBefore = FmdCore.forceKotlin

    @org.junit.After
    fun restoreForceKotlin() {
        FmdCore.forceKotlin = forceKotlinBefore
    }

    private fun requireRust() {
        assumeTrue("host libfmd_core not configured", System.getProperty("fmd.core.lib") != null)
        FmdCore.forceKotlin = false
        assertTrue("libfmd_core failed to load: ${FmdCore.loadError}", FmdCore.active)
    }

    // ---- the comparisons ------------------------------------------------------------------------------------

    private fun manifestKotlin(t: String): List<Any?> {
        val m = SteamStorage.parseManifestKotlin(File("appmanifest_1.acf"), t)
        return listOf(m?.appId, m?.name, m?.installDir, m?.installed, m?.lastPlayed, SteamStorage.sizeOnDiskKotlin(t))
    }

    private fun manifestRust(t: String): List<Any?> {
        val m = FmdCore.manifest(t) ?: error("rust manifest failed")
        return listOf(m.appId ?: 1, m.name, m.installDir, m.installed, m.lastPlayed, m.sizeOnDisk)
    }

    private val mismatches = ArrayList<String>()

    private fun check(what: String, input: String, kotlin: Any?, rust: Any?) {
        if (kotlin != rust && mismatches.size < 20) mismatches += "$what(${show(input)}): kotlin=$kotlin rust=$rust"
    }

    private fun show(s: String) = s.take(160).map { if (it.code < 0x20 || it.code in 0x7F..0xA0 || it.code > 0x2000) "\\u%04x".format(it.code) else "$it" }.joinToString("")

    private fun compareAll(t: String) {
        check("manifest", t, manifestKotlin(t), manifestRust(t))
        check("compatMappings", t, SteamStorage.compatMappingsKotlin(t).entries.map { it.key to it.value },
            FmdCore.compatMappings(t)!!.associate { it }.entries.map { it.key to it.value })
        check("compatToolName", t, SteamStorage.compatToolNameKotlin(t), FmdCore.compatToolName(t)!!.getOrThrow())
        check("requireToolAppId", t, CompatToolPrune.parseRequireToolAppIdKotlin(t), FmdCore.requireToolAppId(t)!!.getOrThrow())
        check("installDirOk", t, CompatToolInventory.installDirOkKotlin(t), FmdCore.installDirOk(t))
        check("prefetch", t, SteamClientPrefetch.parseKotlin(t), FmdCore.prefetchParse(t)!!.getOrThrow())
        check("clean", t, SteamFocusLabel.cleanKotlin(t), FmdCore.focusClean(t))
        check("isCode", t, SteamFocusLabel.isCodeKotlin(t), FmdCore.focusIsCode(t))
        val cleaned = SteamFocusLabel.cleanKotlin(t)
        check("isCode(clean)", cleaned, SteamFocusLabel.isCodeKotlin(cleaned), FmdCore.focusIsCode(cleaned))
    }

    private fun assertNoMismatch(n: Int) {
        assertTrue("${mismatches.size} mismatches in $n inputs:\n" + mismatches.joinToString("\n"), mismatches.isEmpty())
    }

    // ---- corpora ----------------------------------------------------------------------------------------------

    @Test fun existingCorporaMatch() {
        requireRust()
        val corpus = Corpus.existing()
        assertTrue("corpus too small: ${corpus.size}", corpus.size > 10_000)
        corpus.forEach(::compareAll)
        println("FmdCoreParityTest.existing: ${corpus.size} inputs, ${corpus.sumOf { it.length.toLong() }} UTF-16 units")
        assertNoMismatch(corpus.size)
    }

    @Test fun generatedInputsMatch() {
        requireRust()
        val rnd = Random(18)
        repeat(cases) { compareAll(Corpus.generated(rnd)) }
        assertNoMismatch(cases)
    }

    @Test fun mutatedFixturesMatch() {
        requireRust()
        val rnd = Random(1818)
        val (large, small) = Corpus.fixtures().partition { it.length > 50_000 }
        repeat(cases) { compareAll(Corpus.mutate(small[rnd.nextInt(small.size)], rnd)) }
        // Seeds of hundreds of KB cost milliseconds per comparison: a smaller share of the run.
        val bigCases = if (large.isEmpty()) 0 else maxOf(20, cases / 2_000)
        repeat(bigCases) { compareAll(Corpus.mutate(large[rnd.nextInt(large.size)], rnd)) }
        println("FmdCoreParityTest.mutated: $cases small-seed + $bigCases large-seed inputs")
        assertNoMismatch(cases + bigCases)
    }

    @Test fun oversizedInputsMatch() {
        requireRust()
        val long = "a\\\"".repeat(100_000)
        for (t in listOf(
            "\"AppState\" { \"name\" \"$long\" }",
            "\"CompatToolMapping\" { \"10\" { \"name\" \"$long\" } }",
            " ".repeat(200_000) + "\"appid\" \"5\"",
            "downloading Steam: " + ", 1 of".repeat(50_000) + ", 1 of 2 MB",
            "x".repeat(1_000_000),
            "\u200F".repeat(400_000) + "1-2",
        )) compareAll(t)
        assertNoMismatch(6)
    }

    // ---- boundary and wiring ---------------------------------------------------------------------------------

    @Test fun publicFunctionsUseRustAndFallBackWhenForced() {
        requireRust()
        val acf = "\"AppState\"\n{\n\t\"appid\"\t\"228980\"\n\t\"installdir\"\t\"Steamworks Shared\"\n}\n"
        val viaRust = SteamStorage.parseManifest(File("appmanifest_1.acf"), acf)
        FmdCore.forceKotlin = true
        try {
            assertTrue(!FmdCore.active)
            assertEquals(null, FmdCore.manifest(acf))
            assertEquals(viaRust, SteamStorage.parseManifest(File("appmanifest_1.acf"), acf))
        } finally {
            FmdCore.forceKotlin = false
        }
    }

    @Test fun aRustPanicComesBackAsAFailureValue() {
        requireRust()
        assertTrue(FmdCore.panicIsContained())
        // and the library keeps working afterwards
        assertEquals("a b", FmdCore.focusClean(" a \n b "))
    }

    @Test fun malformedFieldEncodingIsRejected() {
        assertEquals(null, FmdCore.fields(charArrayOf(1.toChar(), 0.toChar(), 9.toChar(), 'a')))
        assertEquals(null, FmdCore.fields(charArrayOf(7.toChar(), 0.toChar(), 0.toChar())))
        assertEquals(null, FmdCore.fields(charArrayOf(0.toChar())))
        assertEquals(listOf(null, "ab"), FmdCore.fields(charArrayOf(0.toChar(), 0.toChar(), 0.toChar(), 1.toChar(), 0.toChar(), 2.toChar(), 'a', 'b')))
    }
}

/** Inputs shared by the parity test and the benchmark. */
internal object Corpus {
    private fun projectFile(path: String): File = listOf(File(path), File("..", path)).firstOrNull { it.exists() } ?: File(path)

    fun fixtures(): List<String> {
        val out = ArrayList<String>()
        out += FIXTURES
        listOf("app/src/test/resources/steam-pics/app_2054970.vdf", "tools/bionic-runtime/tool/toolmanifest.vdf")
            .map { projectFile(it.removePrefix("app/")).takeIf(File::exists) ?: projectFile(it) }
            .filter { it.isFile }.forEach { out += it.readText() }
        System.getenv("FMD_CORPUS_DIR")?.let { dir ->
            File(dir).walkTopDown().filter { it.isFile && it.length() < 4_000_000 }.forEach { out += it.readText() }
        }
        return out
    }

    /** Fixtures, every test source file whole, every line of it, and 3-line windows. */
    fun existing(): List<String> {
        val out = ArrayList<String>(fixtures())
        val tests = listOf(projectFile("src/test/java"), projectFile("app/src/test/java")).firstOrNull { it.isDirectory }
        tests?.walkTopDown()?.filter { it.isFile && it.extension == "kt" }?.forEach { f ->
            val text = f.readText()
            out += text
            val lines = text.lines()
            out += lines
            for (i in 0 until lines.size - 2 step 3) out += lines.subList(i, i + 3).joinToString("\n")
        }
        for (f in fixtures()) out += f.lines()
        return out
    }

    private val TOKENS = listOf(
        "\"appid\"", "\"AppID\"", "\"installdir\"", "\"name\"", "\"StateFlags\"", "\"LastPlayed\"", "\"SizeOnDisk\"",
        "\"compat_tools\"", "\"CompatToolMapping\"", "\"require_tool_appid\"", "require_tool_appid", "REQUIRE_TOOL_APP\u0130D",
        "\"requ\u0131re_tool_appid\"", "=", "\"", "\"", "{", "}", "0", "4", "7", "730", "2147483647", "2147483648",
        "99999999999999999999", " ", " ", "\t", "\n", "\r", "\r\n", "\u000B", "\u000C", "\u0085", "\u2028", "\u2029",
        "\u00A0", "\u3000", "\u001C", "\u2007", "..", ".", "/", "\\", "\u0000", "\uD800", "\uDC00", "\uD83D\uDE00",
        "مكتبة", "\u200E", "\u200F", "\u200B", "\u200C", "\u200D", "\u00AD", "\uFEFF", "\u061C", "\u2066",
        "downloading Steam: ", ", ", " of ", " MB", "-", "_", ":", "1-0-1-0-2", "Proton 9.0", "a", "x",
        "// comment\n", "\"0\"", "\"proton_9\"", "[manifest]\n", "\u0007", "\u007F", "\u009F", "١٢", "\uFFFF",
    )

    fun generated(rnd: Random): String = buildString {
        repeat(rnd.nextInt(0, 40)) { append(TOKENS[rnd.nextInt(TOKENS.size)]) }
    }

    fun mutate(seed: String, rnd: Random): String {
        val sb = StringBuilder(seed)
        repeat(rnd.nextInt(1, 8)) {
            if (sb.isEmpty()) { sb.append(TOKENS[rnd.nextInt(TOKENS.size)]); return@repeat }
            val at = rnd.nextInt(sb.length + 1)
            when (rnd.nextInt(4)) {
                0 -> sb.insert(at, TOKENS[rnd.nextInt(TOKENS.size)])
                1 -> if (at < sb.length) sb.deleteCharAt(at)
                2 -> if (at < sb.length) sb.setCharAt(at, TOKENS[rnd.nextInt(TOKENS.size)].firstOrNull() ?: 'x')
                else -> { val n = rnd.nextInt(0, 30); val from = rnd.nextInt(sb.length); sb.insert(at, sb.substring(from, minOf(sb.length, from + n))) }
            }
        }
        return sb.toString()
    }

    val FIXTURES = listOf(
        "\"AppState\"\n{\n\t\"appid\"\t\t\"2805730\"\n\t\"universe\"\t\t\"1\"\n\t\"name\"\t\t\"Proton 9.0\"\n\t\"StateFlags\"\t\t\"4\"\n" +
            "\t\"installdir\"\t\t\"Proton 9.0\"\n\t\"LastUpdated\"\t\t\"1717000000\"\n\t\"LastPlayed\"\t\t\"1717100000\"\n\t\"SizeOnDisk\"\t\t\"1254023451\"\n" +
            "\t\"buildid\"\t\t\"14234567\"\n\t\"InstalledDepots\"\n\t{\n\t\t\"2805731\"\n\t\t{\n\t\t\t\"manifest\"\t\t\"1234\"\n\t\t\t\"size\"\t\t\"99\"\n\t\t}\n\t}\n}\n",
        "\"AppState\"\r\n{\r\n\t\"appid\"\t\t\"1628350\"\r\n\t\"name\"\t\t\"Steam Linux Runtime 3.0 (sniper)\"\r\n\t\"StateFlags\"\t\t\"1026\"\r\n" +
            "\t\"installdir\"\t\t\"SteamLinuxRuntime_sniper\"\r\n}\r\n",
        "\"AppState\" { \"appid\" \"730\" \"name\" \"Counter-Strike 2\" \"installdir\" \"../../..\" \"StateFlags\" \"4\" }",
        "\"manifest\"\n{\n  \"version\" \"2\"\n  \"commandline\" \"/proton %verb%\"\n  \"require_tool_appid\" \"1628350\"\n  \"use_sessions\" \"1\"\n}\n",
        "[manifest]\nversion = \"2\"\ncommandline = \"/_v2-entry-point --verb=%verb% --\"\nrequire_tool_appid = \"1391110\"\n",
        "\"compatibilitytools\"\n{\n  \"compat_tools\"\n  {\n    \"GE-Proton9-20\"\n    {\n      \"install_path\" \".\"\n      \"display_name\" \"GE-Proton9-20\"\n" +
            "      \"from_oslist\"  \"windows\"\n      \"to_oslist\"    \"linux\"\n    }\n  }\n}\n",
        "\"InstallConfigStore\"\n{\n\t\"Software\"\n\t{\n\t\t\"Valve\"\n\t\t{\n\t\t\t\"Steam\"\n\t\t\t{\n\t\t\t\t\"CompatToolMapping\"\n\t\t\t\t{\n" +
            "\t\t\t\t\t\"0\"\n\t\t\t\t\t{\n\t\t\t\t\t\t\"name\"\t\t\"proton_experimental\"\n\t\t\t\t\t\t\"config\"\t\t\"\"\n\t\t\t\t\t\t\"priority\"\t\t\"75\"\n\t\t\t\t\t}\n" +
            "\t\t\t\t\t\"730\"\n\t\t\t\t\t{\n\t\t\t\t\t\t\"name\"\t\t\"droiddeck-proton-arm64\"\n\t\t\t\t\t}\n\t\t\t\t}\n\t\t\t}\n\t\t}\n\t}\n}\n",
        "[2026-11-29 09:00:00] downloading Steam: steam_client_ubuntu12, 12 of 309 MB",
        "downloading Steam: bins_ubuntu12.zip.vz, 309 of 309 MB (done)",
        "Library, Button", "1-0-1-0-2", "\u200E1-0-1-0-2\u200F", "  المكتبة  ،  زر  ", "Volume\u00A040\u2028Slider",
    )
}

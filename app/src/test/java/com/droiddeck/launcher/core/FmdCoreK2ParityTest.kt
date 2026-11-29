package com.droiddeck.launcher.core

import com.droiddeck.launcher.gpu.DeviceModeProbe
import com.droiddeck.launcher.gpu.TensorGeneration
import com.droiddeck.launcher.gpu.TensorMitigations
import com.droiddeck.launcher.session.BatteryRuntimeEstimator
import com.droiddeck.launcher.session.SmartThermalController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import kotlin.random.Random

/**
 * Test 22, batch K2: device-mode / Tensor and session decisions in Rust (host libfmd_core) against the
 * Kotlin reference functions, on generated Build/Vulkan strings, versions, DXVK fragments, thermal traces
 * and battery numbers. FMD_PARITY_CASES scales the generated part (default 20,000 per function).
 */
class FmdCoreK2ParityTest {
    private val cases = System.getenv("FMD_PARITY_CASES")?.toIntOrNull() ?: 20_000
    private val random = Random(2222)
    private val mismatches = ArrayList<String>()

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

    private fun check(what: String, rust: Any?, kotlin: Any?) {
        if (rust != kotlin && mismatches.size < 20) mismatches += "$what: rust=$rust kotlin=$kotlin"
    }

    private fun done() = assertEquals(mismatches.joinToString("\n"), 0, mismatches.size)

    private val tokens = listOf(
        "gs101", "gs201", "gs301", "gs401", "gs501", "gs601", "zuma", "zumapro", "laguna", "malibu", "whitechapel",
        "cloudripper", "s5p9845", "s5p9875", "oriole", "tokay", "frankel", "cubs", "grizzly", "tangorpro", "komodo",
        "google", "Google", "GOOGLE/", "google/", "google/tokay/tokay:15/", "google//", "samsung", "Qualcomm", "qcom",
        "sun", "samsung", "taro", "SM8650", "kona", "lahaina", "mali", "Mali-G78", "mali-", "malibu", "MALI",
        "powervr", "PowerVR D-Series DXT-48-1536 MC1", "PowerVR C-Series CXTP-48-1536", "dxt-4", "cxt-1", "cxtp-",
        "dxt", "cxt", "d-series", "c-series", "x", "0x1010", "0x13b5", "0x13B5", "4112", "5045", "0x5143",
        "0x71061212", "0x70061042", "1896223250", "+4112", "-1", "0x", "0x-10", " ", "\t", "\u001f", ":", "/", "-",
        "_", "1", "9", "é", "İ", "\u00a0", "٣", "ǅ",
    )

    private fun piece(): String = buildString {
        repeat(random.nextInt(0, 4)) {
            if (random.nextInt(6) == 0) append(Char(random.nextInt(32, 127)))
            else append(tokens[random.nextInt(tokens.size)])
            if (random.nextBoolean()) append(listOf(" ", "-", "_", ":", "/", "", ".")[random.nextInt(7)])
        }
    }

    @Test fun deviceProbeMatchesKotlin() {
        requireRust()
        repeat(cases) { i ->
            val p = List(11) { piece() }
            val rust = DeviceModeProbe.generation(p[0], p[1], p[2], p[3], p[4], p[5], p[6], p[7], p[8], p[9], p[10])
            val kotlin = DeviceModeProbe.generationKotlin(p[0], p[1], p[2], p[3], p[4], p[5], p[6], p[7], p[8], p[9], p[10])
            check("generation $p", rust, kotlin)
            val rr = DeviceModeProbe.recommended(p[0], p[1], p[2], p[3], p[4], p[5], p[6], p[7], p[8], p[9], p[10])
            val rk = DeviceModeProbe.recommendedKotlin(p[0], p[1], p[2], p[3], p[4], p[5], p[6], p[7], p[8], p[9], p[10])
            check("recommended $p", rr, rk)
            if (i < 50) check("native answered $p", FmdCore.deviceProbe(p) != null || p.any { s -> s.any { it.code > 127 } }, true)
        }
        done()
    }

    private fun version(): String = buildString {
        val n = random.nextInt(0, 5)
        repeat(n) { k ->
            if (k > 0) append('.')
            when (random.nextInt(8)) {
                0 -> append("")
                1 -> append("+").append(random.nextInt(1000))
                2 -> append("-").append(random.nextInt(1000))
                3 -> append("99999999999")
                4 -> append("2147483647")
                5 -> append(" ").append(random.nextInt(10))
                6 -> append(Char(random.nextInt(32, 127)))
                else -> append(random.nextInt(0, 4000))
            }
        }
        if (random.nextInt(10) == 0) append(" \t")
        if (random.nextInt(30) == 0) append("٣")
    }

    @Test fun tensorDecisionsMatchKotlin() {
        requireRust()
        repeat(cases) {
            val a = if (random.nextInt(5) == 0) TensorMitigations.PVR_GPL_DRIVER else version()
            val b = version()
            check("compare $a|$b", TensorMitigations.compareVersions(a, b), TensorMitigations.compareVersionsKotlin(a, b))
            check("outdated $a", TensorMitigations.pvrDriverOutdated(a),
                TensorMitigations.compareVersionsKotlin(a, TensorMitigations.PVR_GPL_DRIVER)?.let { it < 0 } == true)
            val key = piece() + listOf("", "turnip", "Freedreno", "dd:turnip", "NAD:TURNIP-x", "adrenotools", "  ")[random.nextInt(7)]
            check("turnip $key", TensorMitigations.isTurnipKey(key), TensorMitigations.isTurnipKeyKotlin(key))
            val ex = dxvk()
            val te = dxvk()
            check("merge $ex|$te", TensorMitigations.mergeDxvk(ex, te), TensorMitigations.mergeDxvkKotlin(ex, te))
            val gen = TensorGeneration.entries[random.nextInt(TensorGeneration.entries.size)]
            val cpu = random.nextInt(-3, 40)
            check("little $gen $cpu", TensorMitigations.littleCoreCount(gen, cpu), TensorMitigations.littleCoreCountKotlin(gen, cpu))
        }
        check("turnip null", TensorMitigations.isTurnipKey(null), TensorMitigations.isTurnipKeyKotlin(null))
        done()
    }

    private fun dxvk(): String = buildString {
        repeat(random.nextInt(0, 5)) {
            val key = listOf("dxvk.numCompilerThreads", "d3d11.maxFeatureLevel", "D3D11.MaxFeatureLevel", "d3d9.forceSingleSample", "", " x ", "a=b")[random.nextInt(7)]
            append(key)
            if (random.nextBoolean()) append(" = ").append(random.nextInt(4))
            append(listOf("; ", ";", "\n", ";;", " ;\n", "\u001c", "")[random.nextInt(7)])
            if (random.nextInt(40) == 0) append("é")
        }
    }

    @Test fun thermalTraceMatchesKotlin() {
        requireRust()
        repeat(cases / 20) {
            val down = random.nextLong(0, 30_000)
            val up = random.nextLong(0, 90_000)
            val rust = SmartThermalController(downDwellMs = down, upDwellMs = up)
            val ref = SmartThermalController(downDwellMs = down, upDwellMs = up)
            var now = random.nextLong(-1_000_000, 10_000_000_000)
            repeat(200) { step ->
                now += random.nextLong(0, 30_000)
                val bat = if (random.nextInt(4) == 0) null else random.nextInt(300, 460) / 10f
                val head = if (random.nextInt(3) == 0) null else random.nextFloat() * 1.2f
                val status = random.nextInt(0, 5)
                if (random.nextInt(97) == 0) { rust.reset(); ref.reset() }
                val a = rust.update(now, bat, head, status)
                val b = ref.updateKotlin(now, bat, head, status)
                check("thermal step $step", a to rust.level, b to ref.level)
            }
        }
        for (t in listOf(Int.MIN_VALUE, Int.MAX_VALUE, -201, -200, 0, 900, 901, 377) + List(cases) { random.nextInt() }) {
            check("celsius $t", SmartThermalController.batteryCelsius(t), SmartThermalController.batteryCelsiusKotlin(t))
        }
        done()
    }

    @Test fun batteryMathMatchesKotlin() {
        requireRust()
        val doubles = listOf(Double.NaN, Double.POSITIVE_INFINITY, -1.0, 0.0, 1e-300, 0.008333333333333333, 1.0 / 60.0,
            0.5 / 60.0, 1.0, 1.5, 59.5 / 60.0, 1e15, 2.6e15, 1e300, Double.MAX_VALUE, Double.MIN_VALUE) +
            List(cases) { if (random.nextBoolean()) random.nextDouble(0.0, 48.0) else Double.fromBits(random.nextLong()) }
        for (h in doubles) {
            check("format $h", BatteryRuntimeEstimator.formatDuration(h), BatteryRuntimeEstimator.formatDurationKotlin(h))
            check("seconds $h", BatteryRuntimeEstimator.secondsFromHours(h), BatteryRuntimeEstimator.secondsFromHoursKotlin(h))
        }
        val longs = listOf(Long.MIN_VALUE, Long.MAX_VALUE, -10_000L, -9_999L, 0L, 9_999L, 10_000L) + List(cases) {
            if (random.nextBoolean()) random.nextLong(-20_000, 20_000) else random.nextLong()
        }
        for (r in longs) check("microamps $r", BatteryRuntimeEstimator.toMicroamps(r), BatteryRuntimeEstimator.toMicroampsKotlin(r))
        done()
    }
}

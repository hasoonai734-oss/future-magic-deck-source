package com.droiddeck.launcher.audit

import com.droiddeck.launcher.a11y.SteamFocusLabel
import com.droiddeck.launcher.gpu.DeviceMode
import com.droiddeck.launcher.gpu.DeviceModeProbe
import com.droiddeck.launcher.gpu.DriverPairs
import com.droiddeck.launcher.gpu.TensorGeneration
import com.droiddeck.launcher.gpu.TensorMitigations
import com.droiddeck.launcher.session.GamingMode
import com.droiddeck.launcher.session.SteamClientPrefetch
import com.droiddeck.launcher.steamauth.ProtoMessage
import com.droiddeck.launcher.steamauth.ProtoWriter
import com.droiddeck.launcher.storage.CompatLayersInstall
import com.droiddeck.launcher.storage.CompatToolInventory
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.random.Random

/** Future Magic Deck Test 17 (Audit 2): one targeted test per finding, plus parser fuzzing. */
class Audit2Test {
    @get:Rule val tmp = TemporaryFolder()

    @After fun tearDown() = GamingMode.endSession()

    // --- T1: Turnip is never the display driver on Mali / PowerVR in Tensor mode ---------------------------

    @Test fun tensorModeRefusesTurnipOnNonAdreno() {
        val bundled = listOf("v26.0.0-r1", "freedreno-main")
        for (key in listOf("dd-turnip", "nad:turnip-a7xx", "Turnip v25", "adrenotools:x", "v26.0.0-r1")) {
            assertNull(key, TensorMitigations.guardDisplayDriver(DeviceMode.TENSOR, adreno = false, chosen = key, bundledTurnip = bundled))
        }
    }

    @Test fun guardLeavesOtherDriversAndModesAlone() {
        val bundled = listOf("v26.0.0-r1")
        assertEquals(DriverPairs.NAD_MALI_G710, TensorMitigations.guardDisplayDriver(DeviceMode.TENSOR, false, DriverPairs.NAD_MALI_G710, bundled))
        assertNull(TensorMitigations.guardDisplayDriver(DeviceMode.TENSOR, false, null, bundled))
        assertEquals("v26.0.0-r1", TensorMitigations.guardDisplayDriver(DeviceMode.SNAPDRAGON, false, "v26.0.0-r1", bundled))
        assertEquals("dd-turnip", TensorMitigations.guardDisplayDriver(DeviceMode.TENSOR, true, "dd-turnip", bundled))
    }

    // --- T2: whole-word Snapdragon markers ------------------------------------------------------------------

    @Test fun samsungExynosIsNotSnapdragon() {
        assertNull(DeviceModeProbe.recommended(hardware = "s5e9945", board = "s5e9945", manufacturer = "samsung", model = "SM-S921B", gpuName = "Xclipse 940"))
        assertFalse(DeviceModeProbe.hasWord("samsung", "sun"))
        assertTrue(DeviceModeProbe.hasWord("qcom sun", "sun"))
        assertTrue(DeviceModeProbe.hasWord("sm8750", "sm8750"))
        assertFalse(DeviceModeProbe.hasWord("capella", "cape"))
    }

    @Test fun realSnapdragonStillRecommended() {
        assertEquals(DeviceMode.SNAPDRAGON, DeviceModeProbe.recommended(hardware = "qcom", board = "sun", manufacturer = "OnePlus", soc = "SM8750"))
        assertEquals(DeviceMode.SNAPDRAGON, DeviceModeProbe.recommended(board = "kalama", manufacturer = "samsung"))
    }

    @Test fun unknownSocGetsNoRecommendationAndInactiveSafePlan() {
        assertNull(DeviceModeProbe.recommended(hardware = "mt6989", manufacturer = "Xiaomi", gpuName = "Immortalis-G720"))
        val plan = TensorMitigations.plan(DeviceMode.TENSOR, TensorGeneration.UNKNOWN, pageSize = 4096, cpuCount = 8, ramMb = 12000)
        assertTrue(plan.environment.keys.none { it.startsWith("DROIDDECK_EMU") || it == "EMU" })
        assertFalse(TensorMitigations.driverChain(TensorGeneration.UNKNOWN).any { TensorMitigations.isTurnipKey(it) })
    }

    // --- T3: the Tensor cap is fixed for the running session --------------------------------------------------

    @Test fun sessionTensorCapStaysUntilTheSessionEnds() {
        GamingMode.beginSession(true, GamingMode.Plan.OFF, tensorCap = 45)
        assertEquals(45, GamingMode.sessionTensorCap)
        GamingMode.endSession()
        assertNull(GamingMode.sessionTensorCap)
        GamingMode.beginSession(false, GamingMode.Plan.OFF, tensorCap = -3)
        assertEquals(0, GamingMode.sessionTensorCap)
    }

    // --- T4: no invalid DXVK keys; T5: PanVK missing falls back to the phone's driver -------------------------

    @Test fun tensorDxvkConfigHasOnlyKnownKeys() {
        for (gen in TensorGeneration.values()) {
            val dxvk = TensorMitigations.plan(DeviceMode.TENSOR, gen, 4096, 8, 12000).environment["DXVK_CONFIG"].orEmpty()
            assertFalse("$gen: $dxvk", dxvk.contains("d3d9.maxFeatureLevel"))
        }
    }

    @Test fun recommendationNeedsAnOfferedPair() {
        for (gen in TensorGeneration.values()) {
            assertNull(gen.name, TensorMitigations.recommendedPair(gen, emptySet()))
            val chain = TensorMitigations.driverChain(gen).filterNotNull()
            if (chain.isNotEmpty()) {
                assertEquals(chain.first(), TensorMitigations.recommendedPair(gen, chain.toSet()))
                assertEquals(chain.last(), TensorMitigations.recommendedPair(gen, setOf(chain.last())))
            }
            assertNull(TensorMitigations.recommendedPair(gen, setOf("dd-turnip", "nad:turnip-x")))
        }
    }

    // --- S1: compat installdir path traversal -----------------------------------------------------------------

    @Test fun installdirCannotLeaveCommon() {
        val apps = tmp.newFolder("steamapps")
        File(apps, "common/Proton 9.0").mkdirs()
        for (bad in listOf("", " ", ".", "..", "../..", "../../..", "/", "/etc", "a/../..", "..\\..", "x\u0000y", "../common/x")) {
            assertNull(bad, CompatToolInventory.safeCommonDir(apps, bad))
        }
        assertEquals(File(apps, "common/Proton 9.0"), CompatToolInventory.safeCommonDir(apps, "Proton 9.0"))
        assertNotNull(CompatToolInventory.safeCommonDir(apps, "Not installed yet"))
    }

    @Test fun installdirSymlinkOutsideIsRefused() {
        val apps = tmp.newFolder("steamapps2")
        val outside = tmp.newFolder("outside")
        File(apps, "common").mkdirs()
        val link = File(apps, "common/evil").toPath()
        runCatching { java.nio.file.Files.createSymbolicLink(link, outside.toPath()) }.onSuccess {
            assertNull(CompatToolInventory.safeCommonDir(apps, "evil"))
        }
    }

    @Test fun installdirFuzz() {
        val apps = tmp.newFolder("steamapps3")
        val common = File(apps, "common").apply { mkdirs() }.canonicalFile
        val alphabet = "ab./\\.. \u0000-_~é"
        val rnd = Random(17)
        repeat(3000) {
            val name = (0 until rnd.nextInt(0, 12)).map { alphabet[rnd.nextInt(alphabet.length)] }.joinToString("")
            val dir = CompatToolInventory.safeCommonDir(apps, name) ?: return@repeat
            assertEquals(name, common, dir.canonicalFile.parentFile)
        }
    }

    // --- Parser fuzzing ----------------------------------------------------------------------------------------

    @Test fun protoParserOnlyFailsCleanly() {
        val rnd = Random(1717)
        repeat(20000) {
            val data = rnd.nextBytes(rnd.nextInt(0, 64))
            try {
                ProtoMessage.parse(data)
            } catch (e: IllegalArgumentException) {
                // the one documented failure
            }
        }
        val msg = ProtoMessage.parse(ProtoWriter().uint(1, 5).string(2, "سلام").int32(3, -1).toByteArray())
        assertEquals(5L, msg.long(1))
        assertEquals("سلام", msg.string(2))
        assertEquals(-1L, msg.long(3))
    }

    @Test fun pendingParserFuzz() {
        val rnd = Random(99)
        val pieces = listOf("{", "}", "\"version\"", ":", "1", "2", "\"apps\"", "[", "]", ",", "99999999999", "-5", "0", "730", " ", "\n", "x")
        repeat(5000) {
            val text = (0 until rnd.nextInt(0, 20)).joinToString("") { pieces[rnd.nextInt(pieces.size)] }
            val ids = CompatLayersInstall.parsePending(text)
            assertTrue(text, ids.all { it > 0 } && ids.distinct() == ids)
        }
        assertEquals(listOf(730, 440), CompatLayersInstall.parsePending(CompatLayersInstall.writePending(listOf(730, 440, 730))))
    }

    @Test fun prefetchProgressNeverOverflows() {
        assertEquals(50 to 200, SteamClientPrefetch.parse("downloading Steam: x, 100 of 200 MB"))
        assertEquals(100 to 200, SteamClientPrefetch.parse("downloading Steam: x, 999999999999999 of 200 MB"))
        assertNull(SteamClientPrefetch.parse("downloading Steam: x, 1 of 99999999999 MB"))
        assertNull(SteamClientPrefetch.parse("downloading Steam: x, 1 of 0 MB"))
        val rnd = Random(5)
        repeat(3000) {
            val line = "downloading Steam: y, ${rnd.nextLong(0, Long.MAX_VALUE)} of ${rnd.nextLong(0, Long.MAX_VALUE)} MB"
            SteamClientPrefetch.parse(line)?.let { (pct, total) -> assertTrue(line, pct in 0..100 && total > 0) }
        }
    }

    @Test fun focusTextFuzzNeverReadsCodesOrControls() {
        val words = SteamFocusLabel.Words(roles = mapOf("button" to "Button"), item = "Item", checked = "on", unchecked = "off", selected = "sel")
        val alphabet = "0123-_.:/ \t\n\u0000\u0007\u200Bمرحبا Ab"
        val rnd = Random(16)
        repeat(5000) {
            val raw = (0 until rnd.nextInt(0, 40)).map { alphabet[rnd.nextInt(alphabet.length)] }.joinToString("")
            val clean = SteamFocusLabel.clean(raw)
            assertTrue(clean.none { Character.isISOControl(it) })
            assertFalse(clean.startsWith(" ") || clean.endsWith(" ") || clean.contains("  "))
            val said = SteamFocusLabel.describe(SteamFocusLabel.Focus(clean, "button", "", null, false), words)
            if (said != null) assertFalse(raw, SteamFocusLabel.isCode(said.substringBefore(", ")))
        }
        assertTrue(SteamFocusLabel.clean("x".repeat(100000)).length <= 300)
    }
}

class Audit2FocusMarksTest {
    @Test fun directionMarksDoNotHideCodes() {
        assertTrue(SteamFocusLabel.isCode(SteamFocusLabel.clean("\u200E1-0-1-0-2\u200F")))
        assertTrue(SteamFocusLabel.isCode(SteamFocusLabel.clean("1\u200B-0\u2066-1")))
        assertEquals("مكتبة", SteamFocusLabel.clean("\u200Fمكتبة\u200F"))
        assertEquals("a\u200Cb", SteamFocusLabel.clean("a\u200Cb"))
    }
}

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class Audit2ProbeTest {
    @Test fun probeIsCachedForTheBuild() {
        assertTrue(DeviceModeProbe.fromBuild() === DeviceModeProbe.fromBuild())
        assertFalse(DeviceModeProbe.fromBuild("Mali-G715") === DeviceModeProbe.fromBuild("Mali-G715"))
    }
}

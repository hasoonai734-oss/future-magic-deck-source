package com.droiddeck.launcher.storage

import com.droiddeck.launcher.storage.CompatToolPrune.Family
import com.droiddeck.launcher.storage.CompatToolPrune.Kind
import com.droiddeck.launcher.storage.CompatToolPrune.Tool
import com.droiddeck.launcher.storage.CompatToolPrune.Version
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/** Test 12: compatibility-layer manager (no bundled Proton/SLR) and the safe "remove old tools" rules. */
@RunWith(RobolectricTestRunner::class)
class CompatLayersTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun proton(key: String, major: Int, family: Family = Family.OFFICIAL_PROTON, channel: Int = 0, requires: Int? = CompatToolPrune.SNIPER,
                       mapped: Boolean = false, running: Boolean = false) =
        Tool(key, "Proton $major.0", null, family, Kind.PROTON, Version(major, 0, 0, channel), 100, requires,
            mappedGames = if (mapped) setOf("mapped") else emptySet(), usedByRunning = running)

    private fun sniper(key: String, v: Int) = Tool(key, "SteamLinuxRuntime_sniper", CompatToolPrune.SNIPER, Family.SLR_SNIPER, Kind.RUNTIME, Version(v, 0, 0, 0))

    @Test fun familiesAreRecognisedFromNamesAndIds() {
        assertEquals(Family.SLR_SNIPER, CompatToolPrune.familyOf("SteamLinuxRuntime_sniper"))
        assertEquals(Family.SLR_SOLDIER, CompatToolPrune.familyOf("SteamLinuxRuntime_soldier"))
        assertEquals(Family.OFFICIAL_PROTON, CompatToolPrune.familyOf("Proton 8.0"))
        assertEquals(Family.CUSTOM_PROTON, CompatToolPrune.familyOf("GE-Proton9-20", customDir = true))
        assertEquals(Family.ARM_PROTON, CompatToolPrune.familyOf("anything", CompatToolPrune.PROTON_ARM))
        assertEquals(Family.OTHER, CompatToolPrune.familyOf("Steamworks Common Redistributables"))
        assertEquals(Kind.RUNTIME, CompatToolPrune.kindOf(Family.SLR_SNIPER))
        assertEquals(Kind.PROTON, CompatToolPrune.kindOf(Family.CUSTOM_PROTON))
    }

    @Test fun versionsSortAndChannelsStayAboveNumberedReleases() {
        assertTrue(CompatToolPrune.parseVersion("Proton 9.0") > CompatToolPrune.parseVersion("Proton 8.0"))
        assertEquals(2, CompatToolPrune.parseVersion("Proton - Experimental").channel)
        assertEquals(1, CompatToolPrune.parseVersion("Proton Hotfix").channel)
    }

    @Test fun onlyTheNewestNumberedProtonIsKeptUnlessAGameOrSessionUsesAnOlderOne() {
        val plan = CompatToolPrune.decide(listOf(proton("a", 7), proton("b", 8, mapped = true), proton("c", 9), proton("d", 6, running = true)))
        val keep = plan.decisions.associate { it.tool.key to it.keep }
        assertEquals(mapOf("a" to false, "b" to true, "c" to true, "d" to true), keep)
        assertEquals(CompatToolPrune.RemoveWhy.OLD_PROTON, plan.decisions.first { it.tool.key == "a" }.removeWhy)
        assertEquals(CompatToolPrune.KeepWhy.RUNNING, plan.decisions.first { it.tool.key == "d" }.keepWhy)
    }

    @Test fun experimentalCustomAndArmProtonAreNeverPruned() {
        val plan = CompatToolPrune.decide(listOf(
            proton("exp", Int.MAX_VALUE, channel = 2), proton("ge", 9, Family.CUSTOM_PROTON), proton("arm", 10, Family.ARM_PROTON), proton("n", 9),
        ))
        assertTrue(plan.decisions.all { it.keep })
    }

    @Test fun theRuntimeAKeptProtonNeedsIsKeptAndOldRuntimesGo() {
        val plan = CompatToolPrune.decide(listOf(proton("p", 9), sniper("s1", 1), sniper("s2", 2)))
        val keep = plan.decisions.associate { it.tool.key to it.keep }
        assertTrue(keep.getValue("p"))
        assertTrue(keep.getValue("s2"))
        assertFalse(keep.getValue("s1"))
        assertEquals(CompatToolPrune.RemoveWhy.OLD_SNIPER, plan.decisions.first { it.tool.key == "s1" }.removeWhy)
        assertTrue(CompatToolPrune.decide(emptyList()).decisions.isEmpty())
    }

    @Test fun requireToolAppIdIsReadFromVdfAndToml() {
        assertEquals(1628350, CompatToolPrune.parseRequireToolAppId("\"manifest\"\n{\n  \"require_tool_appid\" \"1628350\"\n}"))
        assertEquals(1628350, CompatToolPrune.parseRequireToolAppId("[manifest]\nrequire_tool_appid = \"1628350\"\n"))
        assertNull(CompatToolPrune.parseRequireToolAppId("nothing here"))
        val dir = tmp.newFolder("Proton 9.0")
        File(dir, "toolmanifest.vdf").writeText("\"require_tool_appid\" \"1628350\"")
        assertEquals(1628350, CompatToolPrune.readRequireToolAppId(dir))
    }

    @Test fun pendingInstallsRoundTripAndRejectJunk() {
        val text = CompatLayersInstall.writePending(listOf(1628350, 1628350, 2805730))
        assertEquals("{\"version\":1,\"apps\":[1628350,2805730]}\n", text)
        assertEquals(listOf(1628350, 2805730), CompatLayersInstall.parsePending(text))
        assertTrue(CompatLayersInstall.parsePending(null).isEmpty())
        assertTrue(CompatLayersInstall.parsePending("{\"version\":2,\"apps\":[1]}").isEmpty())
        assertTrue(CompatLayersInstall.parsePending("{\"version\":1,\"apps\":[0,\"x\"]}").isEmpty())
        assertTrue(CompatLayersInstall.parsePending("garbage").isEmpty())
    }

    @Test fun catalogListsRecommendedLayersWithoutDuplicatesAndNothingInstalledByDefault() {
        val catalog = CompatLayers.catalog()
        assertEquals(catalog.size, catalog.map { it.id }.distinct().size)
        assertTrue(catalog.none { it.installed })
        CompatLayers.recommendedIds().forEach { id -> assertTrue("$id listed", catalog.any { it.id == id && it.recommended }) }
        assertFalse(CompatLayers.recommendedInstalled(catalog))
        assertEquals(setOf(CompatLayers.EXTRA_GE), CompatLayers.extrasOffered(listOf("ge", "unknown")))
    }

    @Test fun aMissingProtonAlsoAsksForTheRuntimeItNeeds() {
        val catalog = CompatLayers.catalog()
        val arm = catalog.first { it.appId == CompatToolPrune.PROTON_ARM }
        val missing = CompatLayers.missingRecommended(catalog)
        assertEquals(arm.id, missing.first().layer.id)
        if (arm.requiresAppId != null) {
            assertEquals(2, missing.size)
            assertEquals(arm.id, missing[1].becauseOf?.id)
            val withRuntime = CompatLayers.missingFor(arm, setOf(missing[1].layer.id), catalog)
            assertEquals(listOf(arm.id), withRuntime.map { it.layer.id })
        }
        assertTrue(CompatLayers.missingFor(arm, catalog.map { it.id }.toSet(), catalog).isEmpty())
        assertTrue(CompatLayers.missingFor(null, emptySet(), catalog).isEmpty())
    }

    @Test fun toolNamesFindTheirLayer() {
        val catalog = CompatLayers.catalog()
        val arm = catalog.first { it.appId == CompatToolPrune.PROTON_ARM }
        assertEquals(arm.id, CompatLayers.layerForToolName(catalog, arm.id)?.id)
        assertNull(CompatLayers.layerForToolName(catalog, "   "))
        assertNull(CompatLayers.layerForToolName(catalog, "no-such-tool-xyz"))
    }
}

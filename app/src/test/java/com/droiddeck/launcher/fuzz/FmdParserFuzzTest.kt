package com.droiddeck.launcher.fuzz

import com.droiddeck.launcher.input.GuestText
import com.droiddeck.launcher.steamauth.ProtoMessage
import com.droiddeck.launcher.storage.CompatLayersInstall
import com.droiddeck.launcher.storage.SteamStorage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.io.File
import kotlin.random.Random

/**
 * Test 14 second review: Future Magic Deck parsers fed damaged, random and oversized input. They may
 * reject it, but never crash with anything else (and never overflow the stack).
 */
class FmdParserFuzzTest {
    private val random = Random(0x464d44)   // fixed seed: failures reproduce
    private val vdfAlphabet = "\"{}\\/\n\t abc0123456789_-"

    private fun randomText(length: Int, alphabet: String) = buildString { repeat(length) { append(alphabet[random.nextInt(alphabet.length)]) } }

    @Test fun vdfParsersSurviveRandomInput() {
        repeat(2_000) {
            val text = randomText(random.nextInt(0, 400), vdfAlphabet)
            SteamStorage.parseManifest(File("appmanifest_1.acf"), text)
            SteamStorage.compatMappings(text)
            SteamStorage.shaderPrecache(text)
            SteamStorage.compatToolName(text)
        }
    }

    @Test fun vdfParsersSurviveVeryLongStrings() {
        val long = "a\\\"".repeat(200_000)
        val vdf = "\"InstallConfigStore\" { \"Software\" { \"Valve\" { \"Steam\" { \"x\" \"$long\" } } } }"
        SteamStorage.shaderPrecache(vdf)
        SteamStorage.compatMappings("\"CompatToolMapping\" { \"10\" { \"name\" \"$long\" } }")
        SteamStorage.parseManifest(File("appmanifest_10.acf"), "\"AppState\" { \"name\" \"$long\" }")
    }

    @Test fun protobufParserOnlyRejects() {
        repeat(5_000) {
            val bytes = random.nextBytes(random.nextInt(0, 64))
            try {
                ProtoMessage.parse(bytes)
            } catch (e: IllegalArgumentException) {
                // rejected: fine
            }
        }
    }

    @Test fun guestTextChunksKeepEveryCharacterWhole() {
        val alphabet = "aمر😀🎮\uD83D" // includes a lone high surrogate
        repeat(500) {
            val text = randomText(random.nextInt(0, 3_000), alphabet)
            val max = random.nextInt(2, 1_100)
            val parts = GuestText.chunks(text, max)
            assertEquals(text, parts.joinToString(""))
            parts.forEach { part ->
                assertFalse(part.length > max)
                assertFalse(part.isEmpty())
            }
            parts.zipWithNext().forEach { (a, b) -> assertFalse(Character.isHighSurrogate(a.last()) && Character.isLowSurrogate(b.first())) }
        }
    }

    @Test fun pendingInstallsParserSurvivesDamage() {
        val alphabet = "{}[],:\"0123456789-.eapsvrion tf"
        repeat(2_000) { CompatLayersInstall.parsePending(randomText(random.nextInt(0, 120), alphabet)) }
        CompatLayersInstall.parsePending(null)
        CompatLayersInstall.parsePending("[".repeat(50_000))
    }
}

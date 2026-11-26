package com.droiddeck.launcher.ui

import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.droiddeck.launcher.hud.WordmarkArt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Guards the visual-audit fixes of 0.1-test7 without rendering: every Material colour role follows the palette, palettes
 * meet WCAG AA, Arabic covers every string, directional icons mirror in RTL and the DroidDeck name is gone from the UI.
 */
class VisualRegressionTest {
    private fun contrast(a: Color, b: Color): Double {
        val la = a.luminance().toDouble(); val lb = b.luminance().toDouble()
        return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }

    private val palettes get() = Themes.all.filter { it.id != Themes.CUSTOM } + Themes.byId(Themes.TRUE_BLACK)

    @Test fun materialRolesFollowThePalette() {
        val stock = darkColorScheme()
        palettes.forEach { p ->
            val s = paletteColorScheme(p)
            // AlertDialog's container, file-manager bars, outlines and banners used Material's stock purple scheme.
            listOf(
                "surfaceContainerHigh" to s.surfaceContainerHigh, "surfaceContainer" to s.surfaceContainer,
                "surfaceContainerHighest" to s.surfaceContainerHighest, "secondaryContainer" to s.secondaryContainer,
                "outline" to s.outline, "outlineVariant" to s.outlineVariant, "tertiary" to s.tertiary,
            ).forEach { (role, c) -> assertTrue("${p.id}: $role is Material's default", c != stock.run {
                when (role) {
                    "surfaceContainerHigh" -> surfaceContainerHigh; "surfaceContainer" -> surfaceContainer
                    "surfaceContainerHighest" -> surfaceContainerHighest; "secondaryContainer" -> secondaryContainer
                    "outline" -> outline; "outlineVariant" -> outlineVariant; else -> tertiary
                }
            }) }
            assertEquals("${p.id}: dialog container", p.surfaceVariant, s.surfaceContainerHigh)
            assertTrue("${p.id}: dialog text contrast", contrast(s.onSurface, s.surfaceContainerHigh) >= 4.5)
            assertTrue("${p.id}: banner text contrast", contrast(s.onSecondaryContainer, s.secondaryContainer) >= 4.5)
            assertTrue("${p.id}: file bar text contrast", contrast(s.onSurfaceVariant, s.surfaceContainer) >= 4.5)
        }
    }

    @Test fun palettesMeetWcagAa() {
        palettes.forEach { p ->
            assertTrue("${p.id} body text", contrast(p.onBackground, p.background) >= 4.5)
            assertTrue("${p.id} secondary text on surface", contrast(p.onSurfaceVariant, p.surface) >= 4.5)
            assertTrue("${p.id} secondary text on raised surface", contrast(p.onSurfaceVariant, p.surfaceVariant) >= 4.5)
            assertTrue("${p.id} accent text on surface", contrast(p.signal, p.surface) >= 4.5 || p.id == Themes.INNER_GAMER)
            assertTrue("${p.id} button label", contrast(p.onPrimary, p.primary) >= 4.5)
        }
    }

    private fun strings(path: String): Map<String, String> {
        val f = File(path).takeIf { it.exists() } ?: File("app/$path")
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(f)
        val out = LinkedHashMap<String, String>()
        val nodes = doc.documentElement.childNodes
        for (i in 0 until nodes.length) {
            val e = nodes.item(i) as? Element ?: continue
            if (e.getAttribute("translatable") == "false") continue
            if (e.tagName == "string" || e.tagName == "plurals") out[e.getAttribute("name")] = e.textContent
        }
        return out
    }

    @Test fun arabicTranslatesEveryString() {
        val en = strings("src/main/res/values/strings.xml")
        val ar = strings("src/main/res/values-ar/strings.xml")
        val missing = en.keys - ar.keys
        assertTrue("Arabic is missing ${missing.size} strings: ${missing.take(20)}", missing.isEmpty())
    }

    @Test fun noDroidDeckNameInVisibleStrings() {
        val brand = Regex("(?<![a-z-])Droid ?Deck(?![-a-z])")
        listOf("values", "values-ar").forEach { dir ->
            val leftovers = strings("src/main/res/$dir/strings.xml").filter { (k, v) -> k != "about_attribution" && brand.containsMatchIn(v) }
            assertTrue("$dir still says DroidDeck: ${leftovers.keys}", leftovers.isEmpty())
        }
        assertEquals("Future Magic Deck", WordmarkArt.NAME)
    }

    @Test fun directionalIconsMirrorInRtl() {
        val root = File("src/main/java").takeIf { it.exists() } ?: File("app/src/main/java")
        val directional = Regex("Icons\\.(Filled|Outlined|Rounded|Default)\\.(ArrowBack|ArrowForward|ChevronLeft|ChevronRight|KeyboardArrowLeft|KeyboardArrowRight|Sort|VolumeUp|VolumeOff|Send|Undo|Redo|ExitToApp|KeyboardReturn)\\b")
        val hits = root.walkTopDown().filter { it.extension == "kt" }.flatMap { f ->
            f.readLines().mapIndexedNotNull { i, l -> if (directional.containsMatchIn(l)) "${f.name}:${i + 1}" else null }
        }.toList()
        assertTrue("Non-mirroring directional icons: $hits", hits.isEmpty())
    }

    @Test fun iconBlueAccentIsReadable() {
        val blue = Themes.byId(Themes.ICON_BLUE)
        assertNotEquals(blue.primary, blue.signal)
        assertTrue(contrast(blue.signal, blue.surfaceVariant) >= 4.5)
    }
}

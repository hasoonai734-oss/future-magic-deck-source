package com.droiddeck.launcher.ui

import android.app.Application
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import com.droiddeck.launcher.R
import com.droiddeck.launcher.input.SecondScreenMode
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Layout regressions found by the 0.1-test7 visual audit (see VisualAuditTest). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w821dp-h896dp-port-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class VisualLayoutRegressionTest {
    @get:Rule val compose = createComposeRule()

    /** On the Magic V5's inner screen the settings tabs were split equally and cut "Performance" to "Perform…". */
    @Test fun settingsTabsShowFullLabelsOnFoldable() {
        val labels = listOf("Overview", "Performance", "Controller", "Smart glasses", "Launcher", "Developer")
        compose.setContent { PreviewHost { SheetChips(labels, 0) {} } }
        compose.waitForIdle()
        labels.forEach { l ->
            val node = compose.onAllNodes(SemanticsMatcher("text $l") { n ->
                n.config.getOrNull(SemanticsProperties.Text)?.any { it.text == l } == true
            }, useUnmergedTree = true).fetchSemanticsNodes().first()
            val r = mutableListOf<TextLayoutResult>()
            node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(r)
            assertTrue("$l is truncated", !r.first().isLineEllipsized(0))
        }
    }

    /** The same tabs inside the real Settings page on a 960x540dp handheld/landscape screen. */
    @Test @Config(qualifiers = "w960dp-h540dp-land-xhdpi")
    fun settingsPageTabsShowFullLabelsInLandscape() {
        compose.mainClock.autoAdvance = false
        compose.setContent { PreviewHost { FrontEndScreen(sampleState(navigate = "setup"), sampleActions) } }
        repeat(60) { compose.mainClock.advanceTimeByFrame() }
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
        val tabs = compose.onAllNodes(SemanticsMatcher("tab") { it.config.getOrNull(SemanticsProperties.Role) == androidx.compose.ui.semantics.Role.Tab }, useUnmergedTree = true).fetchSemanticsNodes()
        assertTrue("expected settings tabs", tabs.isNotEmpty())
        var checked = 0
        tabs.forEach { t ->
            generateSequence(listOf(t)) { l -> l.flatMap { it.children }.takeIf { it.isNotEmpty() } }.flatten().forEach { n ->
                val r = mutableListOf<TextLayoutResult>()
                n.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(r)
                r.firstOrNull()?.let { l -> checked++; assertTrue("${l.layoutInput.text} is truncated", !l.isLineEllipsized(0)) }
            }
        }
        assertTrue(checked > 0)
    }

    /** The in-game menu's page tabs were 36dp and overlapped their neighbours on a phone in portrait. */
    @Test @Config(qualifiers = "w411dp-h905dp-port-xxhdpi")
    fun drawerPageTabsAreFullSizeAndApart() {
        compose.setContent { PreviewHost { SessionDrawer(true, SessionDrawerPage.CONTROLLER, controllerActive = true, onPageChange = {}, a = sampleDrawerActions()) } }
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
        val density = RuntimeEnvironment.getApplication().resources.displayMetrics.density
        val tabs = compose.onAllNodes(SemanticsMatcher("drawer tab") { n ->
            n.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("drawer-tab-") == true
        }).fetchSemanticsNodes()
        assertTrue("expected drawer tabs", tabs.size >= 5)
        tabs.forEach { assertTrue("tab ${it.config[SemanticsProperties.TestTag]} is ${it.size.width / density}dp", it.size.width / density >= 47.5f) }
        val visible = tabs.filter { it.boundsInRoot.width > 0 }
        val sorted = visible.sortedBy { it.boundsInRoot.left }
        sorted.zipWithNext().forEach { (a, b) ->
            assertTrue("${a.config[SemanticsProperties.TestTag]} overlaps ${b.config[SemanticsProperties.TestTag]}", a.boundsInRoot.right <= b.boundsInRoot.left + 1f)
        }
    }

    /** On a phone-width bottom screen (and worse at 200% font) the bar scrolled STEAM and Quick Access past the right edge. */
    @Test @Config(qualifiers = "w411dp-h905dp-port-xxhdpi")
    fun bottomBarKeepsSteamOnScreenAtLargeFont() {
        compose.setContent {
            PreviewHost {
                val d = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(d.density, 2f)) {
                    val modes = secondScreenModes(false, deckPad = false, dashboard = true, desktop = false)
                    BottomScreenBar(BottomBarModel("Keyboard + trackpad", {}, {}, {}, {},
                        listOf(BarExtra("Keyboard", icon = R.drawable.ic_bottom_keyboard) {}),
                        picker = ScreenPicker(modes, SecondScreenMode.KEYBOARD_TRACKPAD, {}, onMenu = {})))
                }
            }
        }
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        val metrics = RuntimeEnvironment.getApplication().resources.displayMetrics
        listOf("bottom-bar-steam", "bottom-bar-qam").forEach { tag ->
            val node = compose.onAllNodes(SemanticsMatcher(tag) { it.config.getOrNull(SemanticsProperties.TestTag) == tag })
                .fetchSemanticsNodes().single()
            assertTrue("$tag ends at ${node.boundsInRoot.right} of ${metrics.widthPixels}", node.boundsInRoot.right <= metrics.widthPixels + 1f)
            assertTrue("$tag is cut to ${node.boundsInRoot.width} of ${node.size.width}px", node.boundsInRoot.width >= node.size.width - 1f)
        }
    }
}

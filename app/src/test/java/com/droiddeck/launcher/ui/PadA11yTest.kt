package com.droiddeck.launcher.ui

import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import androidx.test.core.app.ApplicationProvider
import com.droiddeck.launcher.R
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowLooper
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
class PadA11yTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()

    @Before fun explore() { PadA11y.forceExploring = true }
    @After fun reset() { PadA11y.forceExploring = null }

    private fun idle(ms: Long = PadA11y.TAP_MS) = ShadowLooper.idleMainLooper(ms + 1, java.util.concurrent.TimeUnit.MILLISECONDS)

    @Test
    fun doubleTapPressesThenReleasesAfterTapMs() {
        val view = View(context)
        val presses = mutableListOf<Boolean>()
        PadA11y.bindButton(view, "A") { presses += it }
        assertTrue(view.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
        assertEquals(listOf(true), presses)
        idle()
        assertEquals(listOf(true, false), presses)
    }

    @Test
    fun holdKeepsTheButtonDownAndSaysHeld() {
        val view = View(context)
        val presses = mutableListOf<Boolean>()
        PadA11y.bindButton(view, "A") { presses += it }
        assertTrue(view.performAccessibilityAction(R.id.a11y_pad_hold, null))
        idle()
        assertEquals(listOf(true), presses)
        assertTrue(PadA11y.isButtonHeld(view))
        assertEquals(context.getString(R.string.a11y_pad_held, "A"), view.contentDescription)
        assertTrue(view.performAccessibilityAction(R.id.a11y_pad_release, null))
        assertEquals(listOf(true, false), presses)
        assertEquals("A", view.contentDescription)
    }

    @Test
    fun releaseAllReleasesEveryHeldControl() {
        val root = FrameLayout(context)
        val button = View(context).also(root::addView)
        val stick = View(context).also(root::addView)
        val presses = mutableListOf<Boolean>()
        val tilts = mutableListOf<Pair<Float, Float>>()
        PadA11y.bindButton(button, "B") { presses += it }
        PadA11y.bindStick(stick, "Left stick", "L3", { x, y -> tilts += x to y }, {})
        PadA11y.performButtonHold(button)
        PadA11y.performStickHold(stick, PadA11y.UP)
        PadA11y.releaseAll(root)
        assertEquals(false, presses.last())
        assertEquals(0f to 0f, tilts.last())
    }

    @Test
    fun dpadNodesSetDirectionBits() {
        val view = View(context)
        val bits = mutableListOf<Int>()
        PadA11y.bindDpad(view) { bits += it }
        assertTrue(PadA11y.performDpadAction(view, PadA11y.NODE_UP, R.id.a11y_pad_hold))
        assertTrue(PadA11y.performDpadAction(view, PadA11y.NODE_LEFT, R.id.a11y_pad_hold))
        assertEquals(1 or 8, bits.last())
        assertTrue(PadA11y.performDpadAction(view, PadA11y.NODE_DOWN, AccessibilityNodeInfo.ACTION_CLICK))
        assertEquals(1 or 8 or 4, bits.last())
        idle()
        assertEquals(1 or 8, bits.last())
        assertTrue(PadA11y.performDpadAction(view, View.NO_ID, R.id.a11y_pad_release_all))
        assertEquals(0, bits.last())
        assertFalse(PadA11y.performDpadAction(view, 7, R.id.a11y_pad_hold))
    }

    @Test
    fun dpadProviderExposesFourButtons() {
        val view = View(context)
        PadA11y.bindDpad(view) {}
        val provider = PadA11y.dpadProvider(view)!!
        val root = provider.createAccessibilityNodeInfo(View.NO_ID)!!
        assertEquals(4, root.childCount)
        val up = provider.createAccessibilityNodeInfo(PadA11y.NODE_UP)!!
        assertEquals(context.getString(R.string.a11y_pad_dir_up), up.contentDescription)
        assertNull(provider.createAccessibilityNodeInfo(9))
    }

    @Test
    fun stickNudgeReturnsToCentre() {
        val view = View(context)
        val tilts = mutableListOf<Pair<Float, Float>>()
        PadA11y.bindStick(view, "Right stick", "R3", { x, y -> tilts += x to y }, {})
        assertTrue(view.performAccessibilityAction(PadA11y.RIGHT.nudgeId, null))
        assertEquals(1f to 0f, tilts.last())
        idle()
        assertEquals(0f to 0f, tilts.last())
    }

    @Test
    fun stickClickPulsesL3() {
        val view = View(context)
        val clicks = mutableListOf<Boolean>()
        PadA11y.bindStick(view, "Left stick", "L3", { _, _ -> }, { clicks += it })
        assertTrue(view.performAccessibilityAction(R.id.a11y_pad_click, null))
        idle()
        assertEquals(listOf(true, false), clicks)
    }

    @Test
    fun nothingIsBoundWithoutExploration() {
        PadA11y.forceExploring = false
        val view = View(context)
        PadA11y.bindButton(view, "A") {}
        assertFalse(PadA11y.hasHoldAction(view))
        assertFalse(view.isFocusable)
    }

    @Test
    fun pressesDoNotTalkOverOrca() {
        assertTrue(PadA11y.suppressesSpeechEvent(AccessibilityEvent.TYPE_VIEW_CLICKED))
        assertTrue(PadA11y.suppressesSpeechEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED))
        assertFalse(PadA11y.suppressesSpeechEvent(AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED))
    }
}

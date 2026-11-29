package com.droiddeck.launcher.a11y

import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeProvider
import android.widget.FrameLayout
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.droiddeck.launcher.R
import com.droiddeck.launcher.session.LoadingState
import com.droiddeck.launcher.ui.DrawerCornerTap
import com.droiddeck.launcher.ui.DroidDeckTheme
import com.droiddeck.launcher.ui.exposeTestTags
import com.droiddeck.launcher.ui.LoadingOverlay
import com.droiddeck.launcher.ui.spokenElementName
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Test 19: Jieshuo's fast navigation read tree indexes ("1-0-0-1-2") on the Steam launch screens. These tests walk
 * the real AccessibilityNodeInfo tree a screen reader receives (views and Compose virtual nodes) and fail on any
 * node a reader can land on that has no name, or any name that is a machine code.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class JieshuoIndexTest {
    @get:Rule val rule = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val words by lazy { A11yScrub.Words.from(context) }

    @After fun reset() { A11yScrub.forceEnabled = false }

    // ---- tree walk -------------------------------------------------------------------------------------------

    data class Node(val path: String, val info: AccessibilityNodeInfo)

    private fun childVirtualId(info: AccessibilityNodeInfo, i: Int): Int {
        val id = AccessibilityNodeInfo::class.java.getMethod("getChildId", Int::class.javaPrimitiveType).invoke(info, i) as Long
        return (id ushr 32).toInt()
    }

    private fun collect(root: View): List<Node> {
        val out = ArrayList<Node>()
        fun virtual(provider: AccessibilityNodeProvider, id: Int, path: String, depth: Int) {
            if (depth > 60) return
            val info = provider.createAccessibilityNodeInfo(id) ?: return
            out += Node(path, info)
            for (i in 0 until info.childCount) {
                val child = childVirtualId(info, i)
                if (child == AccessibilityNodeProvider.HOST_VIEW_ID) continue
                virtual(provider, child, "$path-$i", depth + 1)
            }
        }
        fun walk(v: View, path: String) {
            if (v.visibility != View.VISIBLE || v.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS) return
            val provider = v.accessibilityNodeProvider
            if (provider != null) { virtual(provider, AccessibilityNodeProvider.HOST_VIEW_ID, path, 0); return }
            if (v.isImportantForAccessibility) out += Node(path, v.createAccessibilityNodeInfo())
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i), "$path-$i")
        }
        walk(root, "1")
        return out
    }

    /** Nodes Jieshuo can land on (fast navigation or touch) that would be read as an index, or carry a code. */
    private fun offenders(nodes: List<Node>): List<String> = nodes.mapNotNull { (path, n) ->
        val codes = listOfNotNull(n.text, n.contentDescription, n.hintText, n.paneTitle, n.tooltipText,
            if (Build.VERSION.SDK_INT >= 30) n.stateDescription else null, n.viewIdResourceName?.substringAfterLast('/'))
            .filter { A11yScrub.isMachineCode(it) }
        val reachable = n.isVisibleToUser && n.isImportantForAccessibility
        val landable = n.isClickable || n.isLongClickable || n.isFocusable || n.isScreenReaderFocusable || n.isCheckable ||
            n.isEditable || n.isScrollable || n.childCount == 0 || n.rangeInfo != null
        when {
            codes.isNotEmpty() -> "$path ${n.className}: code $codes"
            reachable && landable && !A11yScrub.hasName(n) -> "$path ${n.className} unnamed (click=${n.isClickable} scroll=${n.isScrollable} children=${n.childCount})"
            else -> null
        }
    }

    private fun render(scrub: Boolean, content: @Composable () -> Unit): View {
        var host: View? = null
        rule.mainClock.autoAdvance = false
        rule.setContent { host = LocalView.current; DroidDeckTheme { content() } }
        rule.mainClock.advanceTimeBy(500)
        val view = host!!
        if (scrub) A11yScrub.wrapTree(view.rootView) { words }
        return view
    }

    private fun audit(scrub: Boolean, content: @Composable () -> Unit): Pair<List<Node>, List<String>> {
        val view = render(scrub, content)
        val nodes = collect(view)
        return nodes to offenders(nodes)
    }

    // ---- root cause: the screens as they are ------------------------------------------------------------------

    @Test fun drawerCornerIsANamedButton_evenWithoutTheScrubber() {
        val (nodes, bad) = audit(scrub = false) { DrawerCornerTap {} }
        assertTrue("unnamed/coded nodes: $bad", bad.isEmpty())
        assertTrue(nodes.any { it.info.contentDescription == context.getString(R.string.drawer_handle) && it.info.isClickable })
    }

    @Test fun loadingOverlay_steamStarting_hasNoIndexNodes() {
        val (_, bad) = audit(scrub = true) {
            LoadingOverlay("Starting Steam", -1, "0:12", "", false, LoadingState.Topic.STEAM_STARTING, readable = false,
                title = "Starting Steam", steam = true, onCancel = {})
        }
        assertTrue("unnamed/coded nodes: $bad", bad.isEmpty())
    }

    @Test fun loadingOverlay_withPercentAndEnded_hasNoIndexNodes() {
        val (_, bad) = audit(scrub = true) {
            LoadingOverlay("Downloading 1-0-0-1-2", 42, "1:02", "hint", true, LoadingState.Topic.RUNTIME, readable = true,
                title = "Starting Steam", steam = true, onCancel = {}, endedDetail = "Steam closed",
                onRetry = {}, onRepair = {}, onShareLogs = {}, onClose = {})
        }
        assertTrue("unnamed/coded nodes: $bad", bad.isEmpty())
    }

    /** Root cause: Compose puts a button's words on its child nodes, so its own node (and the role node Compose adds) had no name. */
    @Composable private fun RowButton() {
        androidx.compose.foundation.layout.Row(Modifier.clickable(role = androidx.compose.ui.semantics.Role.Button) { }) {
            Text("B"); Text("Cancel")
        }
    }

    @Test fun composeButtonWithTextChildren_wasUnnamed_andIsNamedFromItsWords() {
        val (_, raw) = audit(scrub = false) { RowButton() }
        assertTrue("the raw Compose tree exposes the button without a name: $raw", raw.isNotEmpty())
    }

    @Test fun composeButtonWithTextChildren_isNamedFromItsWords() {
        val (nodes, bad) = audit(scrub = true) { RowButton() }
        assertTrue("unnamed/coded nodes: $bad", bad.isEmpty())
        val button = nodes.single { it.info.isClickable }.info
        assertEquals("B Cancel", button.contentDescription?.toString())
        assertEquals("android.widget.Button", button.className?.toString())
    }

    @Test fun loadingOverlay_cancelIsReadByName() {
        val (nodes, _) = audit(scrub = true) {
            LoadingOverlay("Starting Steam", -1, "0:12", "", false, LoadingState.Topic.STEAM_STARTING, readable = false,
                title = "Starting Steam", steam = true, onCancel = {}, onShareLogs = {})
        }
        val clickable = nodes.filter { it.info.isClickable && it.info.isVisibleToUser }.map { it.info.contentDescription?.toString() ?: it.info.text?.toString() }
        assertTrue("clickables: $clickable", clickable.any { it != null && it.contains(context.getString(R.string.common_cancel)) })
        assertTrue("clickables: $clickable", clickable.any { it != null && it.contains(context.getString(R.string.report_problem)) })
    }

    @Test fun loadingOverlay_rawTreeHadUnnamedNodesTheScrubberFixes() {
        val content: @Composable () -> Unit = {
            LoadingOverlay("Starting Steam", -1, "0:12", "", false, LoadingState.Topic.STEAM_STARTING, readable = false,
                title = "Starting Steam", steam = true, onCancel = {})
        }
        val nodes = collect(render(scrub = false) { Box(Modifier.exposeTestTags()) { content() } })
        for ((path, n) in nodes) {
            val r = android.graphics.Rect().also { n.getBoundsInScreen(it) }
            println("NODE $path ${n.className} text=${n.text} cd=${n.contentDescription} id=${n.viewIdResourceName} click=${n.isClickable} focus=${n.isFocusable} scroll=${n.isScrollable} children=${n.childCount} bounds=$r actions=${n.actionList.map { it.id }}")
        }
        println("Raw LoadingOverlay offenders (what Jieshuo could read as an index before Test 19): ${offenders(nodes)}")
    }

    // ---- the generic scrubber --------------------------------------------------------------------------------

    @Composable private fun Unnamed() {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Box(Modifier.size(40.dp).testTag("touch-zone"))
            Box(Modifier.size(40.dp).clickable { })
            Text("Steam")
        }
    }

    @Test fun unnamedComposeNodes_areReadAsIndexWithoutTheScrubber() {
        val (_, bad) = audit(scrub = false) { Unnamed() }
        assertTrue("expected the raw tree to expose unnamed nodes", bad.isNotEmpty())
    }

    @Test fun unnamedComposeNodes_areNamedOrHiddenByTheScrubber() {
        val (nodes, bad) = audit(scrub = true) { Unnamed() }
        assertTrue("unnamed/coded nodes: $bad", bad.isEmpty())
        // The unnamed clickable is now a "Button", the touch-only zone is hidden, the text is untouched.
        assertTrue(nodes.any { it.info.contentDescription == words.button && it.info.isClickable })
        assertTrue(nodes.any { it.info.text?.toString() == "Steam" })
    }

    @Test fun machineCodes() {
        for (code in listOf("1-0-0-1-2", "1-0-1-0-2", "\u200E1-0-0-1-2", " 3.2.1 ", "12_4_0", "0/1/2")) assertTrue(code, A11yScrub.isMachineCode(code))
        for (ok in listOf("12:30", "3/5", "0.1", "2.5 GB", "Steam", "الخطوة 1 من 5", "0.1-test19", "", "42%", "1-2")) assertFalse(ok, A11yScrub.isMachineCode(ok))
        // Dates and IP addresses shown on their own are content, not tree positions (audit round 2).
        for (ok in listOf("2026-11-30", "30/11/2026", "30.11.2026", "\u200F30\u200F/11\u200F/2026", "192.168.1.20", "10.0.0.2")) {
            assertFalse(ok, A11yScrub.isMachineCode(ok))
        }
        for (code in listOf("0.1.0.2", "1-0-0-1-2-3", "300.1.1.1")) assertTrue(code, A11yScrub.isMachineCode(code))
    }

    @Test fun scrubNode_rules() {
        fun node(block: AccessibilityNodeInfo.() -> Unit) = AccessibilityNodeInfo.obtain().apply { isVisibleToUser = true; isImportantForAccessibility = true; block() }
        node { contentDescription = "1-0-0-1-2"; isClickable = true; className = "android.widget.Button" }.let {
            assertEquals(A11yScrub.Fix.NAMED, A11yScrub.scrubNode(it, words)); assertEquals(words.button, it.contentDescription)
        }
        node { className = "android.view.View" }.let {
            assertEquals(A11yScrub.Fix.HIDDEN, A11yScrub.scrubNode(it, words)); assertFalse(it.isVisibleToUser); assertFalse(it.isImportantForAccessibility)
        }
        node { isScrollable = true; addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD) }.let {
            assertEquals(A11yScrub.Fix.UNIMPORTANT, A11yScrub.scrubNode(it, words)); assertTrue(it.isVisibleToUser); assertFalse(it.isImportantForAccessibility)
        }
        node { rangeInfo = AccessibilityNodeInfo.RangeInfo.obtain(AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_PERCENT, 0f, 100f, 40f) }.let {
            assertEquals(A11yScrub.Fix.NAMED, A11yScrub.scrubNode(it, words)); assertEquals(words.progress, it.contentDescription)
        }
        node { text = "Library"; contentDescription = "2-0-1"; isClickable = true; viewIdResourceName = "com.x:id/1-0-2" }.let {
            assertEquals(A11yScrub.Fix.CODE_REMOVED, A11yScrub.scrubNode(it, words)); assertNull(it.contentDescription); assertNull(it.viewIdResourceName)
            assertEquals("Library", it.text.toString())
        }
        node { isEditable = true; text = "1-0-0" }.let { A11yScrub.scrubNode(it, words); assertEquals("1-0-0", it.text.toString()) }
        node { text = "Play" ; isClickable = true }.let { assertEquals(A11yScrub.Fix.NONE, A11yScrub.scrubNode(it, words)) }
    }

    @Test fun scrubEvent_dropsCodeAnnouncementsAndKeepsWords() {
        val announce = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_ANNOUNCEMENT).apply { text.add("1-0-0-1-2") }
        assertFalse(A11yScrub.scrubEvent(announce))
        val mixed = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED).apply { text.add("Steam"); text.add("1-0-0-1-2"); contentDescription = "1.0.2" }
        assertTrue(A11yScrub.scrubEvent(mixed))
        assertEquals(listOf("Steam"), mixed.text.map { it.toString() })
        assertNull(mixed.contentDescription)
    }

    @Test fun plainViews_areScrubbedThroughTheForwardingDelegate() {
        // Views only describe themselves once attached to a window.
        val activity = org.robolectric.Robolectric.buildActivity(androidx.activity.ComponentActivity::class.java).setup().get()
        val root = FrameLayout(activity).also { activity.setContentView(it) }
        val unnamed = View(activity).apply { isClickable = true; isFocusable = true }.also(root::addView)
        val coded = View(activity).apply { isClickable = true; contentDescription = "1-0-0-1-2" }.also(root::addView)
        var inner = 0
        val named = View(activity).apply {
            contentDescription = "A"; isClickable = true
            accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info); inner++
                }
            }
        }.also(root::addView)
        A11yScrub.wrapTree(root) { words }
        assertEquals(words.button, unnamed.createAccessibilityNodeInfo().contentDescription)
        assertEquals(words.button, coded.createAccessibilityNodeInfo().contentDescription)
        assertEquals("A", named.createAccessibilityNodeInfo().contentDescription)
        assertEquals("the previous delegate still runs", 1, inner)
        val group = android.widget.LinearLayout(activity).apply {
            isClickable = true
            addView(android.widget.TextView(activity).apply { text = "Play" })
            addView(android.widget.TextView(activity).apply { text = "1-0-0-1-2" })
        }.also(root::addView)
        A11yScrub.wrapTree(root) { words }
        assertEquals("Play", group.createAccessibilityNodeInfo().contentDescription?.toString())
        assertEquals(0, A11yScrub.wrapTree(root) { words })
        // A helper that replaces the delegate (the pad does) is wrapped again on the next pass.
        named.accessibilityDelegate = null
        assertEquals(1, A11yScrub.wrapTree(root) { words })
    }

    @Test fun eventsBubblingThroughAScrubbedParentAreCleaned() {
        val root = FrameLayout(context)
        val child = View(context).also(root::addView)
        A11yScrub.wrapTree(root) { words }
        val event = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_ANNOUNCEMENT).apply { text.add("1-0-0-1-2") }
        assertFalse(root.onRequestSendAccessibilityEvent(child, event))
    }

    @Test fun padElementNames_neverBlankOrCodes() {
        assertEquals("L1", spokenElementName("", "L1"))
        assertEquals("L1", spokenElementName("   ", "L1"))
        assertEquals("L1", spokenElementName("1-0-0-1-2", "L1"))
        assertEquals("Jump", spokenElementName("Jump", "A"))
    }
}

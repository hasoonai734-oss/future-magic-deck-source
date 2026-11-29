package com.droiddeck.launcher.a11y

import android.app.Activity
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeProvider
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import com.droiddeck.launcher.R
import java.util.WeakHashMap

/**
 * Future Magic Deck (Test 19): nothing a screen reader can reach may be spoken as a bare tree index.
 *
 * Jieshuo's "read the index when a control has no label" speaks any node it lands on that has no text and no
 * description as its position in the tree ("1-0-0-1-2"). Fast navigation (swipe by node) lands on more nodes
 * than TalkBack does: Compose exposes every semantics node (a node carrying only a test tag, a scroll container,
 * an unnamed progress bar), and our own overlays had a few of them on the Steam loading and session screens.
 *
 * [scrubNode] is applied to every node our windows hand out (Compose's virtual nodes and plain views, through a
 * forwarding accessibility delegate installed by [install]):
 *  - a machine code in a name field (description, state, hint, pane title, tooltip, resource id) is removed;
 *  - an unnamed control a user can act on gets a meaningful name from its role ("Button", "Slider", ...);
 *  - an unnamed scroll container is marked not important (its items keep their own names);
 *  - an unnamed, inactive leaf (decoration, an empty overlay, a touch-only zone) is hidden from screen readers;
 *  - an unnamed, inactive container is marked not important.
 * Event text (announcements, live regions, pane titles) is scrubbed the same way by [scrubEvent].
 */
object A11yScrub {
    private const val TAG = "A11yScrub"

    /** Tree positions and similar machine paths: three or more short number groups ("1-0-0-1-2", "0.1.3"). */
    private val TREE_PATH = Regex("^[0-9]{1,4}(?:[-_./][0-9]{1,4}){2,}$")

    /** True when [text] is a machine code that must never be spoken as a name. */
    fun isMachineCode(text: CharSequence?): Boolean {
        if (text.isNullOrBlank()) return false
        val clean = SteamFocusLabel.clean(text.toString())
        return clean.isNotEmpty() && TREE_PATH.matches(clean) && !DATE.matches(clean) && !isIpv4(clean)
    }

    /** A date shown on its own ("2026-11-30", "30/11/2026", "30.11.2026"): real content, keep it. */
    private val DATE = Regex("^(?:[0-9]{4}[-/.][0-9]{1,2}[-/.][0-9]{1,2}|[0-9]{1,2}[-/.][0-9]{1,2}[-/.][0-9]{4})$")

    /** An IPv4 address ("192.168.1.20") on a network screen: real content. "0.1.0.2"-style codes stay codes. */
    private fun isIpv4(s: String): Boolean {
        val g = s.split('.')
        return g.size == 4 && g.all { it.isNotEmpty() && it.all(Char::isDigit) && it.length <= 3 && it.toInt() <= 255 } &&
            g.any { it.length >= 2 }
    }

    /** [text] unless it is blank or a machine code. */
    fun spoken(text: CharSequence?): CharSequence? = text?.takeUnless { it.isBlank() || isMachineCode(it) }

    enum class Fix { NONE, CODE_REMOVED, NAMED_FROM_CONTENT, NAMED, UNIMPORTANT, HIDDEN }

    /** What an unnamed control contains: its words, and the widget class its role implies. */
    data class Content(val name: CharSequence?, val className: String? = null)

    private const val GENERIC_VIEW = "android.view.View"

    /** Joins the readable words of a control's parts, skipping blanks, codes and repeats. */
    fun joinWords(parts: List<CharSequence?>): CharSequence? {
        val seen = LinkedHashSet<String>()
        for (p in parts) {
            val t = SteamFocusLabel.clean(p?.toString())
            if (t.isNotEmpty() && !isMachineCode(t)) seen += t
        }
        return seen.takeIf { it.isNotEmpty() }?.joinToString(" ")
    }

    /** The merged words and role of Compose node [virtualId] under [host] (a Compose root view), or null. */
    fun composeContent(host: View, virtualId: Int, cache: SemanticsCache? = null): Content? {
        val root = host as? androidx.compose.ui.node.RootForTest ?: return null
        val owner = root.semanticsOwner
        val id = if (virtualId == AccessibilityNodeProvider.HOST_VIEW_ID) owner.unmergedRootSemanticsNode.id else virtualId
        val node = (cache?.nodes(owner, id) ?: owner.getAllSemanticsNodes(mergingEnabled = true).associateBy { it.id })[id] ?: return null
        val config = node.config
        val P = androidx.compose.ui.semantics.SemanticsProperties
        val parts = ArrayList<CharSequence?>()
        config.getOrNull(P.ContentDescription)?.let { parts.addAll(it) }
        config.getOrNull(P.Text)?.forEach { parts += it.text }
        config.getOrNull(P.EditableText)?.let { parts += it.text }
        config.getOrNull(P.StateDescription)?.let { parts += it }
        val role = config.getOrNull(P.Role)
        val cls = when (role) {
            androidx.compose.ui.semantics.Role.Button -> "android.widget.Button"
            androidx.compose.ui.semantics.Role.Checkbox -> "android.widget.CheckBox"
            androidx.compose.ui.semantics.Role.Switch -> "android.widget.Switch"
            androidx.compose.ui.semantics.Role.RadioButton -> "android.widget.RadioButton"
            androidx.compose.ui.semantics.Role.Tab -> "android.widget.Tab"
            androidx.compose.ui.semantics.Role.Image -> "android.widget.ImageView"
            androidx.compose.ui.semantics.Role.DropdownList -> "android.widget.Spinner"
            else -> null
        }
        return Content(joinWords(parts), cls)
    }

    /** Merged Compose nodes by id, rebuilt at most every [TTL_MS] (a reader asks for many nodes at once). */
    class SemanticsCache {
        private var owner: Any? = null
        private var at = 0L
        private var map: Map<Int, androidx.compose.ui.semantics.SemanticsNode> = emptyMap()
        fun nodes(owner: androidx.compose.ui.semantics.SemanticsOwner, id: Int? = null): Map<Int, androidx.compose.ui.semantics.SemanticsNode> {
            val now = android.os.SystemClock.uptimeMillis()
            if (owner !== this.owner || now - at > TTL_MS || (id != null && id !in map)) {
                map = owner.getAllSemanticsNodes(mergingEnabled = true).associateBy { it.id }
                this.owner = owner; at = now
            }
            return map
        }
        companion object { const val TTL_MS = 120L }
    }

    /** The words inside a plain [ViewGroup] control (its text views and described children). */
    fun viewContent(host: View): Content? {
        if (host !is ViewGroup) return null
        val parts = ArrayList<CharSequence?>()
        fun walk(v: View, depth: Int) {
            if (depth > 4 || parts.size > 12 || v.visibility != View.VISIBLE) return
            if (v !== host) {
                if (!v.contentDescription.isNullOrBlank()) { parts += v.contentDescription; return }
                if (v is android.widget.TextView && !v.text.isNullOrBlank()) { parts += v.text; return }
            }
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i), depth + 1)
        }
        walk(host, 0)
        return Content(joinWords(parts))
    }

    class Words(
        val button: String, val checkbox: String, val slider: String, val text: String, val tab: String,
        val image: String, val item: String, val control: String, val progress: String,
    ) {
        companion object {
            fun from(context: Context) = Words(
                button = context.getString(R.string.steam_focus_role_button),
                checkbox = context.getString(R.string.steam_focus_role_checkbox),
                slider = context.getString(R.string.steam_focus_role_slider),
                text = context.getString(R.string.steam_focus_role_textbox),
                tab = context.getString(R.string.steam_focus_role_tab),
                image = context.getString(R.string.steam_focus_role_image),
                item = context.getString(R.string.steam_focus_role_item),
                control = context.getString(R.string.a11y_fallback_control),
                progress = context.getString(R.string.a11y_fallback_progress),
            )
        }
    }

    fun hasName(info: AccessibilityNodeInfo): Boolean =
        !info.text.isNullOrBlank() || !info.contentDescription.isNullOrBlank() ||
            (Build.VERSION.SDK_INT >= 30 && !info.stateDescription.isNullOrBlank()) ||
            !info.hintText.isNullOrBlank()

    private val PLAIN_ACTIONS = setOf(
        AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS,
        AccessibilityNodeInfo.ACTION_FOCUS, AccessibilityNodeInfo.ACTION_CLEAR_FOCUS,
        AccessibilityNodeInfo.ACTION_SELECT, AccessibilityNodeInfo.ACTION_CLEAR_SELECTION,
        AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD,
        AccessibilityNodeInfo.ACTION_NEXT_AT_MOVEMENT_GRANULARITY, AccessibilityNodeInfo.ACTION_PREVIOUS_AT_MOVEMENT_GRANULARITY,
        AccessibilityNodeInfo.ACTION_NEXT_HTML_ELEMENT, AccessibilityNodeInfo.ACTION_PREVIOUS_HTML_ELEMENT,
        android.R.id.accessibilityActionShowOnScreen, android.R.id.accessibilityActionScrollUp,
        android.R.id.accessibilityActionScrollDown, android.R.id.accessibilityActionScrollLeft,
        android.R.id.accessibilityActionScrollRight, android.R.id.accessibilityActionScrollToPosition,
        android.R.id.accessibilityActionPageUp, android.R.id.accessibilityActionPageDown,
        android.R.id.accessibilityActionPageLeft, android.R.id.accessibilityActionPageRight,
    )

    fun isScrollable(info: AccessibilityNodeInfo): Boolean = info.isScrollable ||
        info.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD || it.id == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD }

    /** A node a user can operate (not just scroll or focus). */
    fun isActionable(info: AccessibilityNodeInfo): Boolean = info.isClickable || info.isLongClickable ||
        info.isCheckable || info.isEditable || info.rangeInfo != null ||
        info.actionList.any { it.id !in PLAIN_ACTIONS }

    fun roleName(info: AccessibilityNodeInfo, words: Words): String {
        val cls = info.className?.toString().orEmpty()
        return when {
            info.isEditable || cls.endsWith("EditText") -> words.text
            info.isCheckable || cls.endsWith("CheckBox") || cls.endsWith("Switch") || cls.endsWith("ToggleButton") -> words.checkbox
            cls.endsWith("SeekBar") -> words.slider
            info.rangeInfo != null && (info.actionList.any { it.id == android.R.id.accessibilityActionSetProgress }) -> words.slider
            info.rangeInfo != null || cls.endsWith("ProgressBar") -> words.progress
            cls.endsWith("Tab") || cls.endsWith("TabWidget") -> words.tab
            cls.endsWith("Button") || info.isClickable -> words.button
            cls.endsWith("ImageView") -> words.image
            info.isLongClickable -> words.control
            else -> words.control
        }
    }

    /**
     * Applies the rules above to [info]; returns the strongest fix applied. [content] gives the words inside an
     * unnamed control (a Compose button's text lives on child nodes; TalkBack reads them, Jieshuo reads an index).
     */
    fun scrubNode(info: AccessibilityNodeInfo, words: Words, content: () -> Content? = { null }): Fix {
        var fix = Fix.NONE
        if (isMachineCode(info.contentDescription)) { info.contentDescription = null; fix = Fix.CODE_REMOVED }
        if (!info.isEditable && isMachineCode(info.text)) { info.text = null; fix = Fix.CODE_REMOVED }
        if (isMachineCode(info.hintText)) { info.hintText = null; fix = Fix.CODE_REMOVED }
        if (Build.VERSION.SDK_INT >= 30 && isMachineCode(info.stateDescription)) { info.stateDescription = null; fix = Fix.CODE_REMOVED }
        if (Build.VERSION.SDK_INT >= 28) {
            if (isMachineCode(info.paneTitle)) { info.paneTitle = null; fix = Fix.CODE_REMOVED }
            if (isMachineCode(info.tooltipText)) { info.tooltipText = null; fix = Fix.CODE_REMOVED }
        }
        info.viewIdResourceName?.let { id ->
            val tail = id.substringAfterLast('/')
            if (isMachineCode(tail) || tail.all { it.isDigit() || it in "-_./" }) { info.viewIdResourceName = null; fix = Fix.CODE_REMOVED }
        }
        if (hasName(info)) return fix
        return when {
            isActionable(info) -> {
                val inside = runCatching { content() }.getOrNull()
                val name = inside?.name?.let(::spoken)
                if (inside?.className != null && info.className?.toString() == GENERIC_VIEW) info.className = inside.className
                info.contentDescription = name ?: roleName(info, words)
                if (name != null) Fix.NAMED_FROM_CONTENT else Fix.NAMED
            }
            isScrollable(info) -> { unimportant(info); Fix.UNIMPORTANT }
            info.childCount == 0 -> { unimportant(info); info.isVisibleToUser = false; Fix.HIDDEN }
            else -> { unimportant(info); Fix.UNIMPORTANT }
        }
    }

    private fun unimportant(info: AccessibilityNodeInfo) {
        info.isImportantForAccessibility = false
        if (Build.VERSION.SDK_INT >= 28) info.isScreenReaderFocusable = false
        if (info.isFocusable && !info.isFocused) info.isFocusable = false
    }

    /** Removes machine codes from an event's text; returns false when nothing is left of an announcement. */
    fun scrubEvent(event: AccessibilityEvent): Boolean {
        val text = event.text
        if (text.isNotEmpty()) {
            val kept = text.filterNot { isMachineCode(it) }
            if (kept.size != text.size) { text.clear(); text.addAll(kept) }
        }
        if (isMachineCode(event.contentDescription)) event.contentDescription = null
        val empty = event.text.all { it.isNullOrBlank() } && event.contentDescription.isNullOrBlank()
        return !(empty && event.eventType == AccessibilityEvent.TYPE_ANNOUNCEMENT)
    }

    // ---- Installation -------------------------------------------------------------------------------------

    private val seen = java.util.Collections.synchronizedSet(HashSet<String>())

    internal fun report(fix: Fix, info: AccessibilityNodeInfo) {
        if (fix == Fix.NONE) return
        val key = "$fix ${info.className}"
        if (seen.size < 200 && seen.add(key)) Log.i(TAG, "a11y fix $fix on ${info.className} (clickable=${info.isClickable} children=${info.childCount})")
    }

    /** Wraps an existing provider so every node it builds is scrubbed. */
    class Provider(
        private val inner: AccessibilityNodeProvider,
        private val words: () -> Words,
        private val content: (Int) -> Content? = { null },
    ) : AccessibilityNodeProvider() {
        val wrapped: AccessibilityNodeProvider get() = inner
        private fun scrub(info: AccessibilityNodeInfo?, virtualId: Int? = null): AccessibilityNodeInfo? {
            if (info != null) runCatching { report(scrubNode(info, words()) { virtualId?.let(content) }, info) }
            return info
        }
        override fun createAccessibilityNodeInfo(virtualViewId: Int): AccessibilityNodeInfo? =
            scrub(inner.createAccessibilityNodeInfo(virtualViewId), virtualViewId)
        override fun performAction(virtualViewId: Int, action: Int, arguments: Bundle?): Boolean = inner.performAction(virtualViewId, action, arguments)
        override fun findAccessibilityNodeInfosByText(text: String?, virtualViewId: Int): MutableList<AccessibilityNodeInfo>? =
            inner.findAccessibilityNodeInfosByText(text, virtualViewId)?.onEach { scrub(it) }
        override fun findFocus(focus: Int): AccessibilityNodeInfo? = scrub(inner.findFocus(focus))
        override fun addExtraDataToAccessibilityNodeInfo(virtualViewId: Int, info: AccessibilityNodeInfo, extraDataKey: String, arguments: Bundle?) =
            inner.addExtraDataToAccessibilityNodeInfo(virtualViewId, info, extraDataKey, arguments)
    }

    /** Forwards everything to the view's previous delegate (or the default) and scrubs what it produces. */
    class Delegate(val inner: View.AccessibilityDelegate?, private val words: () -> Words) : View.AccessibilityDelegate() {
        private var providerFor: AccessibilityNodeProvider? = null
        private var provider: Provider? = null

        override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
            if (inner != null) inner.onInitializeAccessibilityNodeInfo(host, info) else super.onInitializeAccessibilityNodeInfo(host, info)
            runCatching { report(scrubNode(info, words()) { viewContent(host) }, info) }
        }
        override fun getAccessibilityNodeProvider(host: View): AccessibilityNodeProvider? {
            val raw = if (inner != null) inner.getAccessibilityNodeProvider(host) else super.getAccessibilityNodeProvider(host)
            if (raw == null) return null
            if (raw !== providerFor) {
                providerFor = raw
                val cache = SemanticsCache()
                provider = Provider(raw, words) { id -> composeContent(host, id, cache) }
            }
            return provider
        }
        override fun onRequestSendAccessibilityEvent(host: ViewGroup, child: View, event: AccessibilityEvent): Boolean {
            if (!scrubEvent(event)) return false
            return if (inner != null) inner.onRequestSendAccessibilityEvent(host, child, event) else super.onRequestSendAccessibilityEvent(host, child, event)
        }
        override fun sendAccessibilityEventUnchecked(host: View, event: AccessibilityEvent) {
            if (!scrubEvent(event)) return
            if (inner != null) inner.sendAccessibilityEventUnchecked(host, event) else super.sendAccessibilityEventUnchecked(host, event)
        }
        override fun sendAccessibilityEvent(host: View, eventType: Int) =
            if (inner != null) inner.sendAccessibilityEvent(host, eventType) else super.sendAccessibilityEvent(host, eventType)
        override fun performAccessibilityAction(host: View, action: Int, args: Bundle?): Boolean =
            if (inner != null) inner.performAccessibilityAction(host, action, args) else super.performAccessibilityAction(host, action, args)
        override fun dispatchPopulateAccessibilityEvent(host: View, event: AccessibilityEvent): Boolean =
            if (inner != null) inner.dispatchPopulateAccessibilityEvent(host, event) else super.dispatchPopulateAccessibilityEvent(host, event)
        override fun onPopulateAccessibilityEvent(host: View, event: AccessibilityEvent) =
            if (inner != null) inner.onPopulateAccessibilityEvent(host, event) else super.onPopulateAccessibilityEvent(host, event)
        override fun onInitializeAccessibilityEvent(host: View, event: AccessibilityEvent) {
            if (inner != null) inner.onInitializeAccessibilityEvent(host, event) else super.onInitializeAccessibilityEvent(host, event)
        }
        override fun addExtraDataToAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo, extraDataKey: String, arguments: Bundle?) =
            if (inner != null) inner.addExtraDataToAccessibilityNodeInfo(host, info, extraDataKey, arguments)
            else super.addExtraDataToAccessibilityNodeInfo(host, info, extraDataKey, arguments)
    }

    @Suppress("DiscouragedPrivateApi")
    fun delegateOf(view: View): View.AccessibilityDelegate? =
        if (Build.VERSION.SDK_INT >= 29) view.accessibilityDelegate
        else runCatching { View::class.java.getDeclaredField("mAccessibilityDelegate").apply { isAccessible = true }.get(view) as? View.AccessibilityDelegate }.getOrNull()

    /** Wraps [view]'s delegate once; re-wraps when something replaced ours. Returns true when it changed. */
    fun wrap(view: View, words: () -> Words): Boolean {
        val current = delegateOf(view)
        if (current is Delegate) return false
        view.accessibilityDelegate = Delegate(current, words)
        return true
    }

    /** Wraps every view under [root] (Compose hosts included). */
    fun wrapTree(root: View, words: () -> Words): Int {
        var changed = 0
        fun walk(v: View, depth: Int) {
            if (depth > 64) return
            if (wrap(v, words)) changed++
            if (v is ViewGroup) for (i in 0 until v.childCount) v.getChildAt(i)?.let { walk(it, depth + 1) }
        }
        walk(root, 0)
        return changed
    }

    private val installed = WeakHashMap<View, Boolean>()

    /**
     * Keeps every view of [root]'s window scrubbed while a screen reader is on: wraps now and after each layout
     * (new views, or a delegate replaced by Compose or the pad helper), and when the reader is turned on.
     */
    fun install(root: View) {
        if (installed.put(root, true) != null) return
        val context = root.context
        val manager = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
        var words: Words? = null
        val provide = { words ?: Words.from(context).also { words = it } }
        val refresh = { if (manager == null || manager.isEnabled || forceEnabled) runCatching { wrapTree(root, provide) } }
        root.viewTreeObserver.addOnGlobalLayoutListener(ViewTreeObserver.OnGlobalLayoutListener { refresh() })
        manager?.addAccessibilityStateChangeListener { if (it) root.post { refresh() } }
        refresh()
    }

    /** Wraps every window an [activity] shows; called from the app's lifecycle callbacks. */
    fun install(activity: Activity) {
        runCatching { install(activity.window.decorView) }
    }

    /** Tests: wrap even when no screen reader is on. */
    @Volatile var forceEnabled = false
}

/** Scrubs the window this composition is shown in (activity, dialog or popup); see [A11yScrub]. */
@androidx.compose.runtime.Composable
fun A11yScrubWindow() {
    val view = androidx.compose.ui.platform.LocalView.current
    androidx.compose.runtime.DisposableEffect(view) {
        val install = Runnable { A11yScrub.install(view.rootView) }
        if (view.isAttachedToWindow) install.run() else view.post(install)
        onDispose { view.removeCallbacks(install) }
    }
}

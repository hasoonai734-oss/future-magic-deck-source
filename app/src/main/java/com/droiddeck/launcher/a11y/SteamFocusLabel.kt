package com.droiddeck.launcher.a11y

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import com.droiddeck.launcher.R
import com.droiddeck.launcher.agent.AgentGuest
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Future Magic Deck (Test 16): what Jieshuo/TalkBack read on the session screen while Steam's own UI is shown.
 *
 * Steam's menus are pixels in one SurfaceView, so an Android screen reader has no Steam items to visit. Before
 * Test 16 that surface (and the invisible keyboard host) had no label at all, and Jieshuo's "read the index when
 * a control has no label" option spoke their tree position ("1-0-1-0-2") instead. The surface now always has a
 * name, and while Steam's UI has focus it carries the accessible name, role and value of the focused Steam item
 * (read from Big Picture by the guest agent), so moving with the controller or pad is read by Jieshuo too.
 */
object SteamFocusLabel {
    const val MAX_CHARS = 300

    data class Focus(
        val name: String,
        val role: String,
        val value: String = "",
        val checked: Boolean? = null,
        val selected: Boolean = false,
    )

    class Words(
        val roles: Map<String, String>,
        val item: String,
        val checked: String,
        val unchecked: String,
        val selected: String,
        val separator: String = ", ",
    ) {
        companion object {
            fun from(context: Context): Words {
                val button = context.getString(R.string.steam_focus_role_button)
                val item = context.getString(R.string.steam_focus_role_item)
                val text = context.getString(R.string.steam_focus_role_textbox)
                return Words(
                    roles = mapOf(
                        "button" to button, "link" to context.getString(R.string.steam_focus_role_link),
                        "checkbox" to context.getString(R.string.steam_focus_role_checkbox),
                        "switch" to context.getString(R.string.steam_focus_role_checkbox),
                        "slider" to context.getString(R.string.steam_focus_role_slider),
                        "textbox" to text, "searchbox" to text, "combobox" to text,
                        "tab" to context.getString(R.string.steam_focus_role_tab),
                        "menuitem" to context.getString(R.string.steam_focus_role_menuitem),
                        "option" to item, "listitem" to item, "gridcell" to item,
                        "img" to context.getString(R.string.steam_focus_role_image),
                    ),
                    item = item,
                    checked = context.getString(R.string.steam_focus_checked),
                    unchecked = context.getString(R.string.steam_focus_unchecked),
                    selected = context.getString(R.string.steam_focus_selected),
                    separator = context.getString(R.string.steam_focus_separator),
                )
            }
        }
    }

    /** Tree positions, ids and similar machine codes ("1-0-1-0-2", "3.2", "12_4") are never a name. */
    private val CODE = Regex("^[0-9]+([-_.:/ ][0-9]+)+$")
    private val DECORATIVE = setOf("presentation", "none")

    fun isCode(text: String): Boolean = com.droiddeck.launcher.core.FmdCore.focusIsCode(text) ?: isCodeKotlin(text)

    internal fun isCodeKotlin(text: String): Boolean = CODE.matches(text.trim())

    /** Collapses whitespace and drops control characters; every letter (Arabic included) is kept. */
    fun clean(text: String?): String {
        if (text.isNullOrEmpty()) return ""
        return com.droiddeck.launcher.core.FmdCore.focusClean(text) ?: cleanKotlin(text)
    }

    internal fun cleanKotlin(text: String?): String {
        if (text.isNullOrEmpty()) return ""
        val out = StringBuilder()
        var space = false
        var i = 0
        while (i < text.length && out.length < MAX_CHARS) {
            val cp = text.codePointAt(i)
            i += Character.charCount(cp)
            if (Character.isWhitespace(cp) || Character.isSpaceChar(cp)) { space = out.isNotEmpty(); continue }
            if (Character.isISOControl(cp)) continue
            // Test 18 (found by cargo-fuzz on the Rust port): a lone surrogate is dropped; kept, two could join
            // into a new (possibly invisible) character once the characters between them are dropped.
            if (cp in 0xD800..0xDFFF) continue
            // Test 17: direction marks and other invisible format characters (LRM/RLM around numbers in the Arabic
            // UI, zero-width spaces) are dropped so "\u200E1-0-1" is still recognised as a code. ZWNJ/ZWJ stay.
            if (Character.getType(cp) == Character.FORMAT.toInt() && cp != 0x200C && cp != 0x200D) continue
            // Test 18 (found by the Rust parity fuzz): count the pending space too, so the text never ends in a
            // space when it reaches the limit.
            if (out.length + (if (space) 1 else 0) + Character.charCount(cp) > MAX_CHARS) break
            if (space) { out.append(' '); space = false }
            out.appendCodePoint(cp)
        }
        return out.toString()
    }

    fun parse(json: JSONObject?): Focus? {
        if (json == null) return null
        return Focus(
            name = clean(json.optString("name")),
            role = clean(json.optString("role")).lowercase(java.util.Locale.ROOT),
            value = clean(json.optString("value")),
            checked = if (json.has("checked") && !json.isNull("checked")) json.optBoolean("checked") else null,
            selected = json.optBoolean("selected"),
        )
    }

    /**
     * The text to read for [focus], or null when there is nothing to read (no focus, or an unnamed decorative
     * node): the caller then keeps the surface's plain label. Never returns a raw code.
     */
    fun describe(focus: Focus?, words: Words): String? {
        if (focus == null) return null
        val name = focus.name.takeUnless { it.isEmpty() || isCode(it) }
        if (name == null && focus.role in DECORATIVE) return null
        val roleName = words.roles[focus.role]
        val parts = ArrayList<String>(4)
        parts += name ?: roleName ?: words.item
        if (focus.value.isNotEmpty() && focus.value != name && !isCode(focus.value)) parts += focus.value
        if (name != null && roleName != null) parts += roleName
        when (focus.checked) {
            true -> parts += words.checked
            false -> parts += words.unchecked
            null -> if (focus.selected) parts += words.selected
        }
        return parts.joinToString(words.separator)
    }

    /** Label for the session surface: the focused Steam item, else [plain]. */
    fun surfaceLabel(described: String?, plain: String): String = described ?: plain
}

/**
 * Polls the guest agent for Steam's focused item while a screen reader is on and Steam's UI (not a game) is
 * shown, and puts it on [surface] as its content description. Setting the description sends the content-change
 * event Jieshuo/TalkBack read for the focused node.
 */
class SteamFocusReader(
    private val context: Context,
    private val surface: View,
    private val active: () -> Boolean,
    private val fetch: () -> JSONObject? = {
        val result = AgentGuest.call(context, JSONObject().put("kind", "steam-focus").put("timeout", 2), 2_500L, true)
        if (result.optBoolean("ok")) result.optJSONObject("focus") else throw IllegalStateException(result.optJSONObject("error")?.optString("code"))
    },
) {
    private val main = Handler(Looper.getMainLooper())
    private var executor: ScheduledExecutorService? = null
    private var task: ScheduledFuture<*>? = null
    private var shown: String? = null
    private var failures = 0
    private val words by lazy { SteamFocusLabel.Words.from(context) }
    val plain: String get() = context.getString(R.string.steam_surface_label)

    @Synchronized
    fun start() {
        if (task != null) return
        val ex = executor ?: Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "steam-focus").apply { isDaemon = true } }
        executor = ex
        failures = 0
        schedule(ex, 0L)
    }

    @Synchronized
    fun stop() {
        task?.cancel(false)
        task = null
    }

    fun shutdown() {
        stop()
        executor?.shutdownNow()
        executor = null
    }

    private fun schedule(ex: ScheduledExecutorService, delayMs: Long) {
        task = ex.schedule({ tick() }, delayMs, TimeUnit.MILLISECONDS)
    }

    private fun tick() {
        var next = POLL_MS
        val text = if (!active()) null else try {
            SteamFocusLabel.describe(SteamFocusLabel.parse(fetch()), words).also { failures = 0 }
        } catch (e: Exception) {
            failures++
            if (failures == 1) Log.i(TAG, "Steam focus not available: ${e.message}")
            next = (POLL_MS * (1 shl failures.coerceAtMost(3))).coerceAtMost(BACKOFF_MS)
            null
        }
        publish(SteamFocusLabel.surfaceLabel(text, plain))
        synchronized(this) { if (task != null) executor?.let { schedule(it, next) } }
    }

    private fun publish(label: String) {
        if (label == shown) return
        shown = label
        main.post { if (surface.contentDescription?.toString() != label) surface.contentDescription = label }
    }

    companion object {
        private const val TAG = "SteamFocusReader"
        const val POLL_MS = 350L
        const val BACKOFF_MS = 3_000L
    }
}

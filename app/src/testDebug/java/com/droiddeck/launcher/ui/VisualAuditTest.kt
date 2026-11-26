package com.droiddeck.launcher.ui

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.core.app.ApplicationProvider
import com.droiddeck.launcher.session.SessionPrefs
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.ParameterizedRobolectricTestRunner.Parameters
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.max
import kotlin.math.min

/**
 * Visual audit: draws every preview/audit case across phone/foldable/handheld sizes, English and Arabic (RTL), dark and
 * light themes and large font scales, saves PNGs under build/visual-audit/<config>/ and writes the defects it can
 * measure (clipped text, small touch targets, controls pushed off-screen, overlapping controls, low text contrast,
 * untranslated or leftover-brand text) to findings.tsv beside them. Runs only when app/build/visual-audit.enabled
 * exists so the normal suite stays fast; [VisualRegressionTest] guards the fixed defects in every run.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
internal class VisualAuditTest(private val case: PreviewCase, private val cfg: AuditConfig) {
    private val compose = createComposeRule()
    @get:Rule val chain: RuleChain = RuleChain.outerRule(cfg.rule()).around(compose)

    @Test fun render() {
        org.junit.Assume.assumeTrue(File("build/visual-audit.enabled").exists())
        // Robolectric never idles a stock OutlinedTextField inside a dialog on a 411dp-wide portrait window (any text
        // field, not just ours), so the sign-in dialog is drawn on the foldable configurations only.
        org.junit.Assume.assumeFalse(case.name.contains("signin") && !cfg.qualifiers.contains("w821dp"))
        val findings = AuditRender.render(compose, case, cfg)
        val dir = File("build/visual-audit/${cfg.name}")
        File(dir, "findings.tsv").appendText(findings.joinToString("") { "${case.name}\t$it\n" })
    }

    companion object {
        @JvmStatic @Parameters(name = "{1}-{0}")
        fun cases(): List<Array<Any>> {
            val all = previewCases + sharedAuditCases + forkAuditCasesOrEmpty()
            return AuditConfig.all.flatMap { c -> all.map { arrayOf(it, c) } }
        }
    }
}

internal fun forkAuditCasesOrEmpty(): List<PreviewCase> = runCatching { forkAuditCases }.getOrDefault(emptyList())

internal class AuditConfig(
    val name: String, val qualifiers: String, val fontScale: Float = 1f, val theme: String = Themes.GRAPHITE,
) {
    override fun toString() = name
    val arabic get() = qualifiers.startsWith("ar")

    fun rule(): TestRule = TestRule { base, _ ->
        object : org.junit.runners.model.Statement() {
            override fun evaluate() {
                RuntimeEnvironment.setQualifiers(qualifiers)
                RuntimeEnvironment.setFontScale(fontScale)
                SessionPrefs.setTheme(ApplicationProvider.getApplicationContext(), theme)
                base.evaluate()
            }
        }
    }

    companion object {
        private const val PHONE = "w411dp-h905dp-port-xxhdpi" // Honor Magic V5 outer, 1080x2376
        private const val PHONE_LAND = "w905dp-h411dp-land-xxhdpi"
        private const val FOLD = "w821dp-h896dp-port-xxhdpi" // Magic V5 inner, 2156x2352
        private const val HANDHELD = "w960dp-h540dp-land-xhdpi"
        val all = listOf(
            AuditConfig("en-phone", "en-rUS-ldltr-$PHONE"),
            AuditConfig("en-phone-land", "en-rUS-ldltr-$PHONE_LAND"),
            AuditConfig("en-fold", "en-rUS-ldltr-$FOLD"),
            AuditConfig("en-handheld", "en-rUS-ldltr-$HANDHELD"),
            AuditConfig("ar-phone", "ar-ldrtl-$PHONE"),
            AuditConfig("ar-phone-land", "ar-ldrtl-$PHONE_LAND"),
            AuditConfig("ar-fold", "ar-ldrtl-$FOLD"),
            AuditConfig("en-phone-light", "en-rUS-ldltr-$PHONE", theme = Themes.WHITE_RED),
            AuditConfig("ar-phone-light", "ar-ldrtl-$PHONE", theme = Themes.WHITE_RED),
            AuditConfig("en-phone-font130", "en-rUS-ldltr-$PHONE", fontScale = 1.3f),
            AuditConfig("en-phone-font200", "en-rUS-ldltr-$PHONE", fontScale = 2.0f),
            AuditConfig("ar-phone-font200", "ar-ldrtl-$PHONE", fontScale = 2.0f),
            AuditConfig("en-land-font130", "en-rUS-ldltr-$PHONE_LAND", fontScale = 1.3f),
        )
    }
}

internal object AuditRender {
    private val BRAND = Regex("droid\\s?deck", RegexOption.IGNORE_CASE)
    private val LATIN_WORD = Regex("[A-Za-z]{4,}")
    private val ARABIC = Regex("[\\u0600-\\u06FF]")
    /** Proper nouns and units that stay Latin in Arabic UI. */
    private val LATIN_OK = setOf("Steam", "Proton", "Wine", "Linux", "Android", "Vulkan", "Turnip", "Mesa", "FEX", "DXVK",
        "Portal", "Hades", "Celeste", "Stardew", "Valley", "Hollow", "Knight", "Balatro", "Dead", "Cells", "Terraria",
        "Vampire", "Survivors", "Slay", "Spire", "Ubuntu", "SanDisk", "Ultra", "Orca", "eSpeak", "Future", "Magic", "Deck",
        "Gaming", "Mode", "Adreno", "Snapdragon", "Epic", "Games", "Itch", "itch", "GameJolt", "Xbox", "Lossless", "Scaling",
        "Decky", "Syncthing", "Box64", "Wayland", "gamescope", "Gamescope", "Keyboard", "trackpad", "Built", "GPL",
        "Jieshuo", "TalkBack", "Discord", "Heroic", "Lutris", "Amazon", "Battle", "Ubisoft", "Connect", "Galaxy", "Freedreno")

    fun render(compose: androidx.compose.ui.test.junit4.ComposeContentTestRule, case: PreviewCase, cfg: AuditConfig): List<String> {
        compose.mainClock.autoAdvance = false
        compose.setContent { case.content() }
        compose.waitUntil(timeoutMillis = 15_000) { compose.mainClock.advanceTimeByFrame(); case.ready() }
        compose.mainClock.advanceTimeBy(2_000)
        // A focused text field keeps its cursor blinking, so a dialog with one never goes idle: capture regardless.
        runCatching { compose.waitForIdle() }
        val out = mutableListOf<String>()
        val density = RuntimeEnvironment.getApplication().resources.displayMetrics.density
        compose.runOnUiThread {
            // A dialog has its own window; the last one is on top. Draw each window directly (the clock is paused).
            val views = android.view.inspector.WindowInspector.getGlobalWindowViews().filter { it.width > 0 && it.height > 0 }
            val images = views.map { v ->
                Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888).also { v.draw(android.graphics.Canvas(it)) }
            }
            images.forEachIndexed { i, img ->
                val png = File("build/visual-audit/${cfg.name}/${case.name}${if (i == images.lastIndex) "" else "-w$i"}.png")
                png.parentFile?.mkdirs()
                png.outputStream().use { img.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
            fun composeRoots(v: android.view.View): List<androidx.compose.ui.platform.ViewRootForTest> = when {
                v is androidx.compose.ui.platform.ViewRootForTest -> listOf(v)
                v is android.view.ViewGroup -> (0 until v.childCount).flatMap { composeRoots(v.getChildAt(it)) }
                else -> emptyList()
            }
            val roots = views.flatMap { composeRoots(it) }.map { it.semanticsOwner.unmergedRootSemanticsNode }
            roots.forEachIndexed { i, root -> out += audit(root, if (i == roots.lastIndex) images.last() else null, density, cfg) }
        }
        return out.distinct()
    }

    private fun all(n: SemanticsNode): Sequence<SemanticsNode> = sequence { yield(n); n.children.forEach { yieldAll(all(it)) } }

    private fun hasAncestor(n: SemanticsNode, p: (SemanticsNode) -> Boolean): Boolean {
        var c = n.parent
        while (c != null) { if (p(c)) return true; c = c.parent }
        return false
    }

    private fun label(n: SemanticsNode): String {
        val t = n.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }
            ?: n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ")
            ?: all(n).mapNotNull { c -> c.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text } }.firstOrNull()
            ?: n.config.getOrNull(SemanticsProperties.TestTag) ?: "#${n.id}"
        return t.replace('\n', ' ').replace('\t', ' ').take(60)
    }

    private fun audit(root: SemanticsNode, img: Bitmap?, density: Float, cfg: AuditConfig): List<String> {
        val out = mutableListOf<String>()
        val w = root.size.width.toFloat()
        val h = root.size.height.toFloat()
        val nodes = all(root).toList()
        val hScroll = { n: SemanticsNode -> n.config.contains(SemanticsProperties.HorizontalScrollAxisRange) }
        val vScroll = { n: SemanticsNode -> n.config.contains(SemanticsProperties.VerticalScrollAxisRange) }
        val clickable = nodes.filter { it.config.contains(SemanticsActions.OnClick) && !it.config.contains(SemanticsProperties.Disabled) }
        val onScreen = { r: Rect -> r.bottom > 0 && r.top < h && r.right > 0 && r.left < w }
        // Touch targets.
        clickable.forEach { n ->
            val r = n.touchBoundsInRoot
            if (!onScreen(n.boundsInRoot)) return@forEach
            // Partly scrolled out of view: its visible bounds are clipped, not its real size.
            if (n.size.width > n.boundsInRoot.width + 1 || n.size.height > n.boundsInRoot.height + 1) return@forEach
            val dw = r.width / density; val dh = r.height / density
            if (dw < 47.5f || dh < 47.5f) out += "touch-target\t${"%.0f".format(dw)}x${"%.0f".format(dh)}dp\t${label(n)}"
        }
        // Controls/text pushed past the screen edge horizontally (not inside a horizontal scroller/pager).
        (clickable + nodes.filter { it.config.contains(SemanticsProperties.Text) }).distinct().forEach { n ->
            val r = n.boundsInRoot
            if (r.width <= 0f || r.bottom <= 0 || r.top >= h || hasAncestor(n, hScroll) || hScroll(n)) return@forEach
            if (r.right > w + 2 || r.left < -2) out += "offscreen-x\t${r.left.toInt()}..${r.right.toInt()} of ${w.toInt()}\t${label(n)}"
        }
        // Overlapping controls.
        val vis = clickable.filter { onScreen(it.boundsInRoot) && it.boundsInRoot.width > 0 && it.boundsInRoot.width * it.boundsInRoot.height < 0.5f * w * h }
        for (a in vis.indices) for (b in a + 1 until vis.size) {
            val ra = vis[a].boundsInRoot; val rb = vis[b].boundsInRoot
            val inter = ra.intersect(rb)
            if (inter.width <= 1f || inter.height <= 1f) continue
            val nested = generateSequence(vis[a].parent) { it.parent }.any { it.id == vis[b].id } ||
                generateSequence(vis[b].parent) { it.parent }.any { it.id == vis[a].id }
            if (nested) continue
            val small = min(ra.width * ra.height, rb.width * rb.height)
            if (inter.width * inter.height > 0.15f * small) out += "overlap\t${label(vis[a])}\t${label(vis[b])}"
        }
        // Text: clipping, truncation, contrast, language, brand.
        nodes.forEach { n ->
            val text = n.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text } ?: return@forEach
            val r = n.boundsInRoot
            if (!onScreen(r) || r.width < 1f) return@forEach
            val disabled = n.config.contains(SemanticsProperties.Disabled) || hasAncestor(n) { it.config.contains(SemanticsProperties.Disabled) }
            val results = mutableListOf<TextLayoutResult>()
            n.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(results)
            val layout = results.firstOrNull()
            if (layout != null) {
                val mp = layout.multiParagraph
                val ow = layout.lineCount == 1 && mp.getLineWidth(0) > layout.size.width + 2f
                val oh = mp.height > layout.size.height + 1.5f
                if ((ow || oh) && !layout.isLineEllipsized(layout.lineCount - 1)) out += "text-clipped\t${if (ow) "w" else ""}${if (oh) "h" else ""} ${mp.height.toInt()}>${layout.size.height}\t${text.take(60).replace('\n', ' ')}"
                else if (layout.lineCount > 0 && layout.isLineEllipsized(layout.lineCount - 1)) out += "text-ellipsized\t${text.take(60).replace('\n', ' ')}"
            }
            if (BRAND.containsMatchIn(text)) out += "brand\t${text.take(80).replace('\n', ' ')}"
            if (cfg.arabic && !ARABIC.containsMatchIn(text)) {
                val words = LATIN_WORD.findAll(text).map { it.value }.filter { w -> LATIN_OK.none { it.equals(w, ignoreCase = true) } }.toList()
                if (words.isNotEmpty()) out += "untranslated\t${text.take(60).replace('\n', ' ')}"
            }
            // Vertical clipping by a parent that isn't a scroller.
            if (!disabled && layout != null && img != null) {
                val sp = layout.layoutInput.style.fontSize
                val large = sp.isSp && (sp.value >= 18.66f || (sp.value >= 14f && (layout.layoutInput.style.fontWeight?.weight ?: 400) >= 700))
                val c = img?.let { contrast(it, n.boundsInWindow, Rect.Zero) }
                if (c != null && c < (if (large) 3.0 else 4.5)) out += "contrast\t${"%.2f".format(c)}:1\t${text.take(50).replace('\n', ' ')}"
            }
        }
        return out
    }

    private fun lum(c: Int): Double {
        fun ch(v: Int): Double { val s = v / 255.0; return if (s <= 0.03928) s / 12.92 else Math.pow((s + 0.055) / 1.055, 2.4) }
        return 0.2126 * ch((c shr 16) and 255) + 0.7152 * ch((c shr 8) and 255) + 0.0722 * ch(c and 255)
    }

    fun ratio(a: Int, b: Int): Double { val la = lum(a); val lb = lum(b); return (max(la, lb) + 0.05) / (min(la, lb) + 0.05) }

    /** Background = the most common colour in the text box; glyph = the most frequent colour far from it. */
    private fun contrast(img: Bitmap, r: Rect, rootBounds: Rect): Double? {
        val l = (r.left - rootBounds.left).toInt().coerceIn(0, img.width - 1)
        val t = (r.top - rootBounds.top).toInt().coerceIn(0, img.height - 1)
        val rr = (r.right - rootBounds.left).toInt().coerceIn(0, img.width)
        val bb = (r.bottom - rootBounds.top).toInt().coerceIn(0, img.height)
        if (rr - l < 4 || bb - t < 4) return null
        val hist = HashMap<Int, Int>()
        for (y in t until bb) for (x in l until rr) {
            val p = img.getPixel(x, y) and 0xF8F8F8
            hist[p] = (hist[p] ?: 0) + 1
        }
        val total = (rr - l) * (bb - t)
        val bg = hist.maxByOrNull { it.value }!!.key
        // Glyph colour: among colours covering >=0.5% of the box, the one with the highest contrast to the background.
        val glyph = hist.filter { it.value >= max(3, total / 200) && it.key != bg }.keys.maxByOrNull { ratio(it, bg) } ?: return null
        return ratio(glyph, bg)
    }
}

package com.droiddeck.launcher.input

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.os.Build
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.widget.FrameLayout
import com.droiddeck.launcher.R
import com.droiddeck.launcher.ui.InputSurfaceView

class OnScreenControls(context: Context, pad: PadBridge?, val dock: OnScreenLayout.Dock? = null) : FrameLayout(context) {
    private val surface = InputSurfaceView(context, pad, inputRole = InputRole.PRIMARY, haptics = dock != null)
    private var layout: SavedInputLayout? = null
    private val safe = Rect()
    private var viewWidth = 0
    private var viewHeight = 0
    private val placements = object : LinkedHashMap<Placement, List<InputSurfaceElement>>(4, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Placement, List<InputSurfaceElement>>) = size > PLACEMENT_CACHE
    }
    private val quickToggle = QuickToggle(context)
    var isButtonsOnly = false
        private set
    var isQuickHidden = false
        private set
    var isPinnedOnly = false
        private set
    val hasPinned get() = layout?.elements?.any { it.alwaysShown } == true
    val inputSurface: com.droiddeck.launcher.ui.InputSurfaceView get() = surface
    var onTouchMiss: ((MotionEvent) -> Unit)?
        get() = surface.onTouchMiss
        set(value) { surface.onTouchMiss = value }

    init {
        addView(surface, LayoutParams(-1, -1))
        val size = (QUICK_HIT_DP * 2 * resources.displayMetrics.density).toInt()
        addView(quickToggle, LayoutParams(size, size, Gravity.START or Gravity.BOTTOM))
    }

    fun updateLayout(value: SavedInputLayout?) {
        if (layout == value) return
        releaseAll()
        layout = value
        render()
    }

    fun setButtonsOnly(enabled: Boolean) {
        if (isButtonsOnly == enabled) return
        releaseAll()
        isButtonsOnly = enabled
        isQuickHidden = false
        render()
    }

    fun setQuickHidden(hidden: Boolean) {
        if (isButtonsOnly || isQuickHidden == hidden) return
        releaseAll()
        isQuickHidden = hidden
        quickToggle.updateA11y()
        render()
    }

    fun setPinnedOnly(enabled: Boolean) {
        if (isPinnedOnly == enabled) return
        releaseAll()
        isPinnedOnly = enabled
        render()
    }

    private data class Placement(val layout: SavedInputLayout?, val width: Int, val height: Int, val safe: Rect, val buttonsOnly: Boolean,
        val kit: PadKit?, val optional: Pair<Boolean?, Boolean?>)

    private fun placed(): List<InputSurfaceElement> {
        val optional = OnScreenLayout.optionalControls(context)
        val key = Placement(layout, viewWidth, viewHeight, Rect(safe), isButtonsOnly, PadKit.forOverlay(context, layout), optional)
        return placements.getOrPut(key) {
            OnScreenLayout.elements(context, layout, viewWidth, viewHeight, safe, isButtonsOnly, dock,
                rearButtons = optional.first, trackpads = optional.second)
        }
    }

    private fun render() {
        val elements = placed()
        val shown = when {
            isPinnedOnly -> elements.filter { it.alwaysShown }
            isQuickHidden -> elements.filter { it.id == "builtin:keyboard" || it.alwaysShown }
            else -> elements
        }
        // Future Magic Deck: slightly larger targets while a screen reader explores the pad.
        surface.updateCustomLayout(if (com.droiddeck.launcher.ui.PadA11y.exploring(context) && shown.isNotEmpty())
            shown.scaled(com.droiddeck.launcher.ui.PadA11y.SCALE) else shown)
        quickToggle.visibility = if (isButtonsOnly || isPinnedOnly || layout == null || dock != null) GONE else VISIBLE
        refreshAppearance()
        refreshA11y()
    }

    private var explorationListener: android.view.accessibility.AccessibilityManager.TouchExplorationStateChangeListener? = null

    private fun refreshA11y() {
        val pad = com.droiddeck.launcher.ui.PadA11y
        pad.bindContainer(this) { releaseAll() }
        if (visibility == VISIBLE && pad.exploring(context) && layout != null) pad.announceShown(this)
        else if (visibility != VISIBLE) pad.clearAnnouncement(this)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val manager = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? android.view.accessibility.AccessibilityManager
        if (manager != null && explorationListener == null) {
            val listener = android.view.accessibility.AccessibilityManager.TouchExplorationStateChangeListener { render() }
            explorationListener = listener
            manager.addTouchExplorationStateChangeListener(listener)
        }
        refreshA11y()
    }

    override fun onRequestSendAccessibilityEvent(child: View, event: android.view.accessibility.AccessibilityEvent): Boolean {
        val pad = com.droiddeck.launcher.ui.PadA11y
        if (pad.exploring(context) && pad.suppressesSpeechEvent(event.eventType)) return false
        return super.onRequestSendAccessibilityEvent(child, event)
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (changedView === this) {
            if (visibility == VISIBLE) refreshA11y() else com.droiddeck.launcher.ui.PadA11y.clearAnnouncement(this)
        }
    }

    private fun refreshAppearance() {
        val style = layout?.style ?: InputSurfaceStyle()
        val artwork = PadKit.forOverlay(context, layout)
        surface.updateStyle(style, artwork)
        quickToggle.tint = style.tint.takeUnless { artwork != null }
        quickToggle.alpha = style.opacity / 100f
        quickToggle.invalidate()
    }

    fun takesTouchAt(x: Float, y: Float) = surface.takesTouchAt(x, y) ||
        quickToggle.visibility == VISIBLE && x >= quickToggle.left && x < quickToggle.right && y >= quickToggle.top && y < quickToggle.bottom
    fun releaseAll() = surface.releaseInputs()
    fun reload() { releaseAll(); placements.clear(); render() }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        if (w != viewWidth || h != viewHeight) {
            viewWidth = w
            viewHeight = h
            render()
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onDetachedFromWindow() {
        explorationListener?.let { listener ->
            (context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? android.view.accessibility.AccessibilityManager)
                ?.removeTouchExplorationStateChangeListener(listener)
        }
        explorationListener = null
        releaseAll()
        super.onDetachedFromWindow()
    }

    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        val cutout = if (Build.VERSION.SDK_INT >= 28) insets.displayCutout else null
        val offset = ((QUICK_CENTER_DP - QUICK_HIT_DP) * resources.displayMetrics.density).toInt()
        val params = quickToggle.layoutParams as LayoutParams
        val left = (cutout?.safeInsetLeft ?: 0) + offset
        val bottom = (cutout?.safeInsetBottom ?: 0) + offset
        if (params.leftMargin != left || params.bottomMargin != bottom) {
            params.leftMargin = left
            params.bottomMargin = bottom
            quickToggle.layoutParams = params
        }
        val fresh = OnScreenLayout.safeInsets(insets, dock != null)
        if (fresh != safe) {
            safe.set(fresh)
            render()
        }
        return super.onApplyWindowInsets(insets)
    }

    private inner class QuickToggle(context: Context) : View(context) {
        var tint: Int? = ControllerPrefs.STEAM_BLUE
        private val density = resources.displayMetrics.density
        private var armed = false

        init {
            // A11Y-2: make the custom toggle reachable and activatable by TalkBack/Jieshuo.
            isClickable = true
            isFocusable = true
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                setQuickHidden(!isQuickHidden)
            }
            updateA11y()
        }

        fun updateA11y() {
            contentDescription = context.getString(
                if (isQuickHidden) R.string.a11y_show_touch_controls else R.string.a11y_hide_touch_controls,
            )
        }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.5f * density }
        private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textSize = 22 * density
        }

        override fun onDraw(canvas: Canvas) {
            val x = width / 2f
            val y = height / 2f
            val radius = QUICK_RADIUS_DP * density
            val color = tint
            fill.color = if (color != null) InputSurfaceView.shade(color, 190, 0.12f) else (InputSurfaceView.SURFACE and 0x00ffffff) or (190 shl 24)
            canvas.drawCircle(x, y, radius, fill)
            stroke.color = if (color != null) InputSurfaceView.light(color, 150, 0.25f) else InputSurfaceView.LINE
            canvas.drawCircle(x, y, radius, stroke)
            text.color = if (color != null) InputSurfaceView.light(color, 210, 0.75f) else InputSurfaceView.TEXT
            canvas.drawText(if (isQuickHidden) "+" else "−", x, y + text.textSize * 0.35f, text)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> armed = true
                MotionEvent.ACTION_CANCEL -> armed = false
                MotionEvent.ACTION_UP -> {
                    if (armed && event.x in 0f..width.toFloat() && event.y in 0f..height.toFloat()) {
                        performClick()
                    }
                    armed = false
                }
            }
            return true
        }
    }

    private companion object {
        const val QUICK_CENTER_DP = 34f
        const val QUICK_HIT_DP = 26f
        const val QUICK_RADIUS_DP = 18f
        const val PLACEMENT_CACHE = 4
    }
}

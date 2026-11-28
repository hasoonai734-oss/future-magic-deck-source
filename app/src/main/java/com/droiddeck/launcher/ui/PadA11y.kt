package com.droiddeck.launcher.ui

import android.content.Context
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeProvider
import android.widget.Button
import androidx.core.view.ViewCompat
import com.droiddeck.launcher.R
import com.droiddeck.launcher.a11y.A11yCues
import com.droiddeck.launcher.input.InputControl
import com.droiddeck.launcher.input.InputElementKind
import com.droiddeck.launcher.input.InputSurfaceElement
import java.util.WeakHashMap
import kotlin.math.sqrt

/**
 * Future Magic Deck: screen-reader mode for the on-screen pad. Only active while touch exploration is on
 * (Jieshuo, TalkBack): a double tap presses a button (down, then up after [TAP_MS]), custom actions hold and
 * release it, the D-pad exposes up/down/left/right as virtual nodes, sticks get eight held directions, a
 * short nudge, Neutral and their click. Finger use is untouched when nobody is exploring.
 */
object PadA11y {
    const val TAP_MS = 100L
    const val SCALE = 1.15f
    const val NODE_UP = 1
    const val NODE_RIGHT = 2
    const val NODE_DOWN = 3
    const val NODE_LEFT = 4

    /** Tests force exploration on or off; null asks the AccessibilityManager. */
    @Volatile
    var forceExploring: Boolean? = null

    private val main = Handler(Looper.getMainLooper())
    private val buttons = WeakHashMap<View, ButtonBinding>()
    private val sticks = WeakHashMap<View, StickBinding>()
    private val dpads = WeakHashMap<View, DpadBinding>()
    private val containers = WeakHashMap<View, () -> Unit>()
    private val announced = WeakHashMap<View, Boolean>()

    class Direction(val holdId: Int, val nudgeId: Int, val labelId: Int, val x: Float, val y: Float) {
        fun label(context: Context): String = context.getString(labelId)
    }

    private val DIAG = 1f / sqrt(2f)
    val UP = Direction(R.id.a11y_pad_up, R.id.a11y_pad_nudge_up, R.string.a11y_pad_dir_up, 0f, -1f)
    val DOWN = Direction(R.id.a11y_pad_down, R.id.a11y_pad_nudge_down, R.string.a11y_pad_dir_down, 0f, 1f)
    val LEFT = Direction(R.id.a11y_pad_left, R.id.a11y_pad_nudge_left, R.string.a11y_pad_dir_left, -1f, 0f)
    val RIGHT = Direction(R.id.a11y_pad_right, R.id.a11y_pad_nudge_right, R.string.a11y_pad_dir_right, 1f, 0f)
    val UP_RIGHT = Direction(R.id.a11y_pad_up_right, R.id.a11y_pad_nudge_up_right, R.string.a11y_pad_dir_up_right, DIAG, -DIAG)
    val UP_LEFT = Direction(R.id.a11y_pad_up_left, R.id.a11y_pad_nudge_up_left, R.string.a11y_pad_dir_up_left, -DIAG, -DIAG)
    val DOWN_RIGHT = Direction(R.id.a11y_pad_down_right, R.id.a11y_pad_nudge_down_right, R.string.a11y_pad_dir_down_right, DIAG, DIAG)
    val DOWN_LEFT = Direction(R.id.a11y_pad_down_left, R.id.a11y_pad_nudge_down_left, R.string.a11y_pad_dir_down_left, -DIAG, DIAG)
    val DIRECTIONS = listOf(UP, DOWN, LEFT, RIGHT, UP_RIGHT, UP_LEFT, DOWN_RIGHT, DOWN_LEFT)

    class ButtonBinding(val view: View, val name: String, val press: (Boolean) -> Unit) {
        var held = false
        private var tap: Runnable? = null

        fun cancelTap() {
            tap?.let(main::removeCallbacks)
            tap = null
        }

        fun tap() {
            if (held) return
            cancelTap()
            press(true)
            val up = Runnable { if (!held) press(false) }
            tap = up
            main.postDelayed(up, TAP_MS)
        }

        fun hold() {
            cancelTap()
            held = true
            press(true)
            view.contentDescription = heldDescription(view.context, name)
            view.isSelected = true
            view.invalidate()
        }

        fun release() {
            cancelTap()
            held = false
            press(false)
            view.contentDescription = name
            view.isSelected = false
            view.invalidate()
        }
    }

    class StickBinding(
        val view: View,
        val name: String,
        val clickName: String,
        val tilt: (Float, Float) -> Unit,
        val click: (Boolean) -> Unit,
    ) {
        var held = false
        private var heldDirection: Direction? = null
        private var tap: Runnable? = null
        private var clickTap: Runnable? = null

        fun cancelTap() {
            tap?.let(main::removeCallbacks)
            tap = null
            clickTap?.let {
                main.removeCallbacks(it)
                click(false)
            }
            clickTap = null
        }

        fun hold(direction: Direction) {
            cancelTap()
            held = true
            heldDirection = direction
            tilt(direction.x, direction.y)
            view.contentDescription = heldDirectionDescription(view.context, name, direction.label(view.context))
            view.isSelected = true
            view.invalidate()
        }

        fun neutral() {
            cancelTap()
            held = false
            heldDirection = null
            tilt(0f, 0f)
            view.contentDescription = name
            view.isSelected = false
            view.invalidate()
        }

        fun nudge(direction: Direction) {
            if (held) return
            cancelTap()
            tilt(direction.x, direction.y)
            val back = Runnable { if (!held) tilt(0f, 0f) }
            tap = back
            main.postDelayed(back, TAP_MS)
        }

        fun pulseClick() {
            clickTap?.let(main::removeCallbacks)
            click(true)
            val up = Runnable { click(false) }
            clickTap = up
            main.postDelayed(up, TAP_MS)
        }
    }

    /** D-pad bits as [set] expects them: up 1, right 2, down 4, left 8. Index = virtual node id (1..4). */
    class DpadBinding(val view: View, val set: (Int) -> Unit) {
        private val held = BooleanArray(5)
        private val taps = arrayOfNulls<Runnable>(5)

        private fun bit(virtualId: Int): Int = when (virtualId) {
            NODE_UP -> 1
            NODE_RIGHT -> 2
            NODE_DOWN -> 4
            NODE_LEFT -> 8
            else -> 0
        }

        private fun current(): Int = (1..4).fold(0) { bits, id -> if (held[id]) bits or bit(id) else bits }

        private fun apply() = set(current())

        private fun cancel(virtualId: Int) {
            taps[virtualId]?.let(main::removeCallbacks)
            taps[virtualId] = null
        }

        fun isHeld(virtualId: Int): Boolean = virtualId in 1..4 && held[virtualId]

        fun tap(virtualId: Int) {
            if (held[virtualId]) return
            cancel(virtualId)
            set(current() or bit(virtualId))
            val up = Runnable {
                taps[virtualId] = null
                if (!held[virtualId]) apply()
            }
            taps[virtualId] = up
            main.postDelayed(up, TAP_MS)
        }

        fun hold(virtualId: Int) {
            cancel(virtualId)
            held[virtualId] = true
            apply()
        }

        fun release(virtualId: Int? = null) {
            if (virtualId == null) {
                for (id in 1..4) {
                    cancel(id)
                    held[id] = false
                }
            } else {
                cancel(virtualId)
                held[virtualId] = false
            }
            apply()
        }

        fun cancelTap() = release()

        fun perform(virtualId: Int, actionId: Int): Boolean {
            if (virtualId !in 1..4) {
                if (actionId != R.id.a11y_pad_release && actionId != R.id.a11y_pad_release_all) return false
                release()
                return true
            }
            when (actionId) {
                AccessibilityNodeInfo.ACTION_CLICK -> tap(virtualId)
                R.id.a11y_pad_hold -> hold(virtualId)
                R.id.a11y_pad_release -> release(virtualId)
                else -> return false
            }
            return true
        }
    }

    /** Keeps the pad from talking over Orca: presses, focus and content changes are not spoken. */
    open class QuietDelegate : View.AccessibilityDelegate() {
        override fun sendAccessibilityEvent(host: View, eventType: Int) {
            if (suppressesSpeechEvent(eventType)) return
            super.sendAccessibilityEvent(host, eventType)
        }

        override fun sendAccessibilityEventUnchecked(host: View, event: AccessibilityEvent) {
            if (suppressesSpeechEvent(event.eventType)) return
            super.sendAccessibilityEventUnchecked(host, event)
        }
    }

    private class DpadProvider(val host: View, val binding: DpadBinding) : AccessibilityNodeProvider() {
        override fun createAccessibilityNodeInfo(virtualViewId: Int): AccessibilityNodeInfo? {
            if (virtualViewId == View.NO_ID) {
                val info = AccessibilityNodeInfo.obtain(host)
                host.onInitializeAccessibilityNodeInfo(info)
                info.contentDescription = host.contentDescription
                info.addAction(action(host, R.id.a11y_pad_release_all, R.string.a11y_pad_release_all))
                for (id in 1..4) info.addChild(host, id)
                return info
            }
            if (virtualViewId !in 1..4) return null
            val info = AccessibilityNodeInfo.obtain()
            info.setSource(host, virtualViewId)
            info.setParent(host)
            info.className = Button::class.java.name
            info.packageName = host.context.packageName
            info.isClickable = true
            info.isFocusable = true
            info.isVisibleToUser = true
            info.isSelected = binding.isHeld(virtualViewId)
            val name = dpadName(host.context, virtualViewId)
            info.contentDescription = if (binding.isHeld(virtualViewId)) heldDescription(host.context, name) else name
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK)
            info.addAction(action(host, R.id.a11y_pad_hold, R.string.a11y_pad_hold))
            info.addAction(action(host, R.id.a11y_pad_release, R.string.a11y_pad_release))
            val local = Rect()
            host.getDrawingRect(local)
            info.setBoundsInParent(dpadBounds(local, virtualViewId))
            val origin = IntArray(2)
            host.getLocationOnScreen(origin)
            info.setBoundsInScreen(dpadBounds(local, virtualViewId).apply { offset(origin[0], origin[1]) })
            return info
        }

        override fun performAction(virtualViewId: Int, action: Int, arguments: Bundle?): Boolean {
            if (virtualViewId == View.NO_ID && (action == R.id.a11y_pad_release_all || action == R.id.a11y_pad_release)) {
                binding.release()
                return true
            }
            return binding.perform(virtualViewId, action).also { if (it) host.invalidate() }
        }
    }

    fun exploring(context: Context): Boolean {
        forceExploring?.let { return it }
        val manager = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
        return manager != null && manager.isEnabled && manager.isTouchExplorationEnabled
    }

    fun suppressesSpeechEvent(type: Int): Boolean = type == AccessibilityEvent.TYPE_VIEW_CLICKED ||
        type == AccessibilityEvent.TYPE_VIEW_LONG_CLICKED || type == AccessibilityEvent.TYPE_VIEW_SELECTED ||
        type == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED || type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED ||
        type == AccessibilityEvent.TYPE_ANNOUNCEMENT

    fun action(host: View, id: Int, label: Int) = AccessibilityNodeInfo.AccessibilityAction(id, host.context.getString(label))

    fun action(host: View, id: Int, label: CharSequence) = AccessibilityNodeInfo.AccessibilityAction(id, label)

    fun heldDescription(context: Context, name: String): String = context.getString(R.string.a11y_pad_held, name)

    fun heldDirectionDescription(context: Context, name: String, direction: String): String =
        context.getString(R.string.a11y_pad_held_direction, name, direction)

    fun dpadName(context: Context, virtualId: Int): String = context.getString(
        when (virtualId) {
            NODE_UP -> R.string.a11y_pad_dir_up
            NODE_RIGHT -> R.string.a11y_pad_dir_right
            NODE_DOWN -> R.string.a11y_pad_dir_down
            else -> R.string.a11y_pad_dir_left
        },
    )

    /** Thirds of the D-pad's box: a column above and below the centre, a row left and right of it. */
    fun dpadBounds(parent: Rect, virtualId: Int): Rect {
        val cx = parent.centerX()
        val cy = parent.centerY()
        val halfW = parent.width() / 3 / 2
        val halfH = parent.height() / 3 / 2
        return when (virtualId) {
            NODE_UP -> Rect(cx - halfW, parent.top, cx + halfW, cy)
            NODE_DOWN -> Rect(cx - halfW, cy, cx + halfW, parent.bottom)
            NODE_LEFT -> Rect(parent.left, cy - halfH, cx, cy + halfH)
            else -> Rect(cx, cy - halfH, parent.right, cy + halfH)
        }
    }

    /** Swipe order: D-pad, face buttons, shoulders and triggers, View/Menu, Steam, QAM, then the sticks. */
    fun rank(element: InputSurfaceElement): Int {
        if (element.id == "builtin:keyboard") return 65
        return when (element.control) {
            InputControl.UP -> 10
            InputControl.LEFT -> 11
            InputControl.DOWN -> 12
            InputControl.RIGHT -> 13
            InputControl.A -> 20
            InputControl.B -> 21
            InputControl.X -> 22
            InputControl.Y -> 23
            InputControl.LB -> 30
            InputControl.RB -> 31
            InputControl.LT -> 32
            InputControl.RT -> 33
            InputControl.SELECT -> 40
            InputControl.START -> 41
            InputControl.GUIDE -> 50
            InputControl.QAM -> 60
            InputControl.LS -> if (element.kind == InputElementKind.DPAD) 14 else 80
            InputControl.RS -> 81
            InputControl.L3 -> 82
            InputControl.R3 -> 83
            InputControl.LEFT_PAD -> 90
            InputControl.RIGHT_PAD -> 91
            InputControl.LEFT_CLICK, InputControl.RIGHT_CLICK -> 92
            InputControl.L4, InputControl.L5, InputControl.R4, InputControl.R5 -> 100
        }
    }

    private fun clear(view: View) {
        buttons.remove(view)?.cancelTap()
        sticks.remove(view)?.cancelTap()
        dpads.remove(view)?.cancelTap()
        view.accessibilityDelegate = null
        view.isClickable = false
        view.isFocusable = false
        ViewCompat.setScreenReaderFocusable(view, false)
    }

    private fun ensureId(view: View) {
        if (view.id == View.NO_ID) view.id = View.generateViewId()
    }

    private fun makeFocusable(view: View, clickable: Boolean) {
        if (clickable) view.isClickable = true
        view.isFocusable = true
        ViewCompat.setScreenReaderFocusable(view, true)
        view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        ensureId(view)
    }

    fun bindButton(view: View, name: String, press: (Boolean) -> Unit) {
        clear(view)
        if (!exploring(view.context)) return
        val binding = ButtonBinding(view, name, press)
        buttons[view] = binding
        makeFocusable(view, clickable = true)
        view.contentDescription = name
        view.accessibilityDelegate = object : QuietDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.isClickable = true
                info.isSelected = binding.held
                info.addAction(action(host, R.id.a11y_pad_hold, R.string.a11y_pad_hold))
                info.addAction(action(host, R.id.a11y_pad_release, R.string.a11y_pad_release))
            }

            override fun performAccessibilityAction(host: View, actionId: Int, args: Bundle?): Boolean {
                when (actionId) {
                    AccessibilityNodeInfo.ACTION_CLICK -> binding.tap()
                    R.id.a11y_pad_hold -> binding.hold()
                    R.id.a11y_pad_release -> binding.release()
                    else -> return super.performAccessibilityAction(host, actionId, args)
                }
                return true
            }
        }
    }

    fun bindStick(view: View, name: String, clickName: String, tilt: (Float, Float) -> Unit, click: (Boolean) -> Unit) {
        clear(view)
        if (!exploring(view.context)) return
        val binding = StickBinding(view, name, clickName, tilt, click)
        sticks[view] = binding
        makeFocusable(view, clickable = true)
        view.contentDescription = name
        view.accessibilityDelegate = object : QuietDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                val context = host.context
                info.isClickable = true
                info.isSelected = binding.held
                info.addAction(action(host, R.id.a11y_pad_click, context.getString(R.string.a11y_pad_stick_click, clickName)))
                info.addAction(action(host, R.id.a11y_pad_neutral, R.string.a11y_pad_neutral))
                info.addAction(action(host, R.id.a11y_pad_release, R.string.a11y_pad_release))
                for (direction in DIRECTIONS) {
                    info.addAction(action(host, direction.holdId, direction.label(context)))
                    info.addAction(action(host, direction.nudgeId, context.getString(R.string.a11y_pad_nudge, direction.label(context))))
                }
            }

            override fun performAccessibilityAction(host: View, actionId: Int, args: Bundle?): Boolean {
                when (actionId) {
                    AccessibilityNodeInfo.ACTION_CLICK, R.id.a11y_pad_click -> binding.pulseClick()
                    R.id.a11y_pad_neutral, R.id.a11y_pad_release -> binding.neutral()
                    else -> {
                        DIRECTIONS.firstOrNull { it.holdId == actionId }?.let { binding.hold(it); return true }
                        DIRECTIONS.firstOrNull { it.nudgeId == actionId }?.let { binding.nudge(it); return true }
                        return super.performAccessibilityAction(host, actionId, args)
                    }
                }
                return true
            }
        }
    }

    fun bindDpad(view: View, set: (Int) -> Unit) {
        clear(view)
        if (!exploring(view.context)) return
        val binding = DpadBinding(view, set)
        dpads[view] = binding
        makeFocusable(view, clickable = false)
        if (view.contentDescription.isNullOrBlank()) view.contentDescription = view.context.getString(R.string.a11y_pad_dpad)
        val provider = DpadProvider(view, binding)
        view.accessibilityDelegate = object : QuietDelegate() {
            override fun getAccessibilityNodeProvider(host: View): AccessibilityNodeProvider = provider
        }
    }

    /** The pad's own container: one "Release all" action so nothing stays stuck. */
    fun bindContainer(view: View, releaseAll: () -> Unit) {
        containers[view] = releaseAll
        if (!exploring(view.context)) {
            view.accessibilityDelegate = null
            if (view.contentDescription == view.context.getString(R.string.a11y_pad_surface)) view.contentDescription = null
            view.isFocusable = false
            return
        }
        view.isFocusable = true
        ViewCompat.setScreenReaderFocusable(view, true)
        ensureId(view)
        if (view.contentDescription.isNullOrBlank()) view.contentDescription = view.context.getString(R.string.a11y_pad_surface)
        view.accessibilityDelegate = object : QuietDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.addAction(action(host, R.id.a11y_pad_release_all, R.string.a11y_pad_release_all))
            }

            override fun performAccessibilityAction(host: View, actionId: Int, args: Bundle?): Boolean {
                if (actionId != R.id.a11y_pad_release_all) return super.performAccessibilityAction(host, actionId, args)
                releaseAll()
                return true
            }
        }
    }

    /** Links the pad's views in [rank] order so a swipe walks the pad the way a controller is laid out. */
    fun applyTraversal(canvas: ViewGroup, elements: List<InputSurfaceElement>) {
        if (!exploring(canvas.context)) return
        var previous: View? = null
        elements.mapIndexed { index, element -> element to canvas.getChildAt(index) }
            .filter { it.second != null }
            .sortedBy { rank(it.first) }
            .forEach { (_, view) ->
                ensureId(view)
                previous?.let {
                    view.accessibilityTraversalAfter = it.id
                    it.accessibilityTraversalBefore = view.id
                }
                previous = view
            }
    }

    /** Said once when the pad appears, not on every press. */
    fun announceShown(view: View) {
        if (!exploring(view.context) || view.visibility != View.VISIBLE) return
        if (announced[view] == true) return
        announced[view] = true
        A11yCues.announce(view, view.context.getString(R.string.a11y_pad_shown))
    }

    fun clearAnnouncement(view: View) {
        announced.remove(view)
    }

    fun releaseAll(root: View) {
        val views = mutableListOf<View>()
        collect(root, views)
        for (view in views) {
            buttons[view]?.release()
            sticks[view]?.neutral()
            dpads[view]?.release()
        }
    }

    private fun collect(view: View, into: MutableList<View>) {
        into += view
        if (view is ViewGroup) for (i in 0 until view.childCount) collect(view.getChildAt(i), into)
    }

    fun reset(view: View) {
        buttons.remove(view)?.cancelTap()
        sticks.remove(view)?.cancelTap()
        dpads.remove(view)?.cancelTap()
    }

    fun hasHoldAction(view: View): Boolean = view in buttons || view in sticks || view in dpads
    fun isButtonHeld(view: View): Boolean = buttons[view]?.held == true
    fun dpadProvider(view: View): AccessibilityNodeProvider? = if (view in dpads) view.accessibilityNodeProvider else null
    fun performButtonTap(view: View): Boolean = buttons[view]?.tap() != null
    fun performButtonHold(view: View): Boolean = buttons[view]?.hold() != null
    fun performButtonRelease(view: View): Boolean = buttons[view]?.release() != null
    fun performDpadAction(view: View, virtualId: Int, actionId: Int): Boolean = dpads[view]?.perform(virtualId, actionId) == true
    fun performStickClick(view: View): Boolean = sticks[view]?.pulseClick() != null
    fun performStickHold(view: View, direction: Direction): Boolean = sticks[view]?.hold(direction) != null
    fun performStickNeutral(view: View): Boolean = sticks[view]?.neutral() != null
    fun performStickNudge(view: View, direction: Direction): Boolean = sticks[view]?.nudge(direction) != null
}

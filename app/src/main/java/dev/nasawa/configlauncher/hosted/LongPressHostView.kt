package dev.nasawa.configlauncher.hosted

import android.appwidget.AppWidgetHostView
import android.content.Context
import android.view.MotionEvent
import android.view.ViewConfiguration
import kotlin.math.abs

/**
 * #300: an `AppWidgetHostView` whose long-press is ours (like Launcher3's CheckLongPressHelper): after the system
 * long-press timeout with the finger still within touch slop, [onLongPress] runs and the widget's children get
 * ACTION_CANCEL, so the widget's own click never fires. A move past slop cancels the timer, so a horizontal swipe can
 * go to the pager and a scrolling list keeps scrolling.
 */
@android.annotation.SuppressLint("ClickableViewAccessibility")   // taps belong to the widget's own views; ours is the long-press only
open class LongPressHostView(context: Context) : AppWidgetHostView(context) {
    var onLongPress: (() -> Unit)? = null
    /** #460: true while [onLongPress] runs for a keyboard or accessibility long-click, false for the touch timer. */
    var assistedLong = false
        private set

    init {
        // TalkBack / Switch Access: the long-press action opens the same sheet.
        // A non-touch long-click (held Enter on the focused view, TalkBack, Switch Access): #460 marks it so the sheet gets Move / Resize steppers.
        setOnLongClickListener { assistedLong = true; onLongPress?.invoke(); onLongPress != null }
    }
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var fired = false
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val check = Runnable { fired = true; assistedLong = false; onLongPress?.invoke() }

    /** For tests: the timeout used (the system long-press timeout). */
    /** ux.md §16.5 (#309 review nit 1): appended to what TalkBack reads, e.g. `, size may be wrong`; null = none. */
    var sizeCue: String? = null

    /** #303 ux.md §16.7.3: TalkBack custom actions (`Resize…`, `Move to…`, `Remove from home`), label → action. */
    var a11yActions: List<Pair<String, () -> Unit>> = emptyList()

    override fun createAccessibilityNodeInfo(): android.view.accessibility.AccessibilityNodeInfo =
        super.createAccessibilityNodeInfo().also { info ->
            sizeCue?.let { cue -> info.contentDescription = (info.contentDescription ?: contentDescription ?: "").toString() + cue }
            a11yActions.take(ACTION_IDS.size).forEachIndexed { i, (label, _) ->
                info.addAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction(ACTION_IDS[i], label))
            }
        }

    override fun performAccessibilityAction(action: Int, arguments: android.os.Bundle?): Boolean {
        val i = ACTION_IDS.indexOf(action)
        if (i >= 0) { a11yActions.getOrNull(i)?.second?.invoke() ?: return false; return true }
        return super.performAccessibilityAction(action, arguments)
    }

    companion object {
        private val ACTION_IDS = intArrayOf(dev.nasawa.configlauncher.R.id.a11y_custom_action_0, dev.nasawa.configlauncher.R.id.a11y_custom_action_1,
            dev.nasawa.configlauncher.R.id.a11y_custom_action_2, dev.nasawa.configlauncher.R.id.a11y_custom_action_3)
    }

    var timeoutMs: Long = ViewConfiguration.getLongPressTimeout().toLong()

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (fired) { if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) reset(); return true }
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> { reset(); downX = ev.x; downY = ev.y; handler.postDelayed(check, timeoutMs) }
            MotionEvent.ACTION_MOVE -> if (abs(ev.x - downX) > slop || abs(ev.y - downY) > slop) handler.removeCallbacks(check)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> handler.removeCallbacks(check)
        }
        return false
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        // Reached when no child took the touch (a non-clickable widget) or after we intercepted: keep the stream.
        if (fired) { if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) reset(); return true }
        onInterceptTouchEvent(ev)
        return true
    }

    /** dev1 fix (b): rounded corners like Launcher3 on API 31+ ([WidgetCorners]); re-checked after every layout. */
    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        WidgetCorners.enforce(this)
    }

    /** #460: the menu key opens the same sheet as a held Enter, even when a child of the widget has focus. */
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (event.keyCode == android.view.KeyEvent.KEYCODE_MENU) {
            if (event.action == android.view.KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                assistedLong = true
                onLongPress?.invoke()
            }
            return true
        }
        if (onLongPress != null && isConfirm(event.keyCode)) return confirmKey(event)
        return super.dispatchKeyEvent(event)
    }

    /** The DOWN of a confirm key that may still turn out to be a held press (#190); replayed to the widget on a short release. */
    private var pendingDown: android.view.KeyEvent? = null
    private var heldDone = false

    private fun isConfirm(code: Int) = code == android.view.KeyEvent.KEYCODE_ENTER || code == android.view.KeyEvent.KEYCODE_DPAD_CENTER ||
        code == android.view.KeyEvent.KEYCODE_NUMPAD_ENTER

    /**
     * #190: a held Enter, numpad Enter or centre key on a widget opens the launcher sheet (once, on the first repeat or a
     * key down with FLAG_LONG_PRESS), never the widget's own long-click or click. The key up of that hold is consumed. A
     * short press is held back and replayed to the widget on release, so its own Enter handling still runs as a click.
     */
    private fun confirmKey(e: android.view.KeyEvent): Boolean {
        when (e.action) {
            android.view.KeyEvent.ACTION_DOWN -> {
                val held = e.repeatCount > 0 || e.isLongPress
                if (!held) { pendingDown = android.view.KeyEvent(e); heldDone = false }
                else if (!heldDone && (pendingDown != null || e.repeatCount == 0)) {
                    heldDone = true; pendingDown = null
                    assistedLong = true
                    onLongPress?.invoke()
                }
            }
            android.view.KeyEvent.ACTION_UP -> {
                val down = pendingDown; val wasHeld = heldDone
                pendingDown = null; heldDone = false
                if (down != null && !wasHeld) { super.dispatchKeyEvent(down); return super.dispatchKeyEvent(e) }
            }
        }
        return true
    }

    override fun cancelLongPress() { super.cancelLongPress(); handler.removeCallbacks(check) }

    override fun onDetachedFromWindow() { super.onDetachedFromWindow(); reset() }

    private fun reset() { handler.removeCallbacks(check); fired = false }
}

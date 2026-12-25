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

    /**
     * Recheck 21 slice 5 (widget-stacks.md §7.3): inside a widget stack, the active member's node carries the stack
     * description (`%1$s, widget stack, %2$d of %3$d`, plus the size cue). Null for a standalone widget.
     */
    var stackA11y: String? = null

    /**
     * Recheck 22 slice 4: the stack container's swipe stop, as (Compose view, virtual view id). When set, this member
     * is traversed after that node, so a TalkBack swipe from the container reaches the member and the reverse swipe
     * returns to the container. Null outside a stack.
     */
    var traversalAfterNode: (() -> Pair<android.view.View, Int>?)? = null

    /** #303 ux.md §16.7.3: TalkBack custom actions (`Resize…`, `Move to…`, `Remove from home`), label → action. */
    var a11yActions: List<Pair<String, () -> Unit>> = emptyList()

    override fun createAccessibilityNodeInfo(): android.view.accessibility.AccessibilityNodeInfo =
        super.createAccessibilityNodeInfo().also { info ->
            sizeCue?.let { cue -> info.contentDescription = (info.contentDescription ?: contentDescription ?: "").toString() + cue }
            stackA11y?.let { info.contentDescription = it }
            a11yActions.take(ACTION_IDS.size).forEachIndexed { i, (label, _) ->
                info.addAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction(ACTION_IDS[i], label))
            }
            traversalAfterNode?.invoke()?.let { (v, id) -> info.setTraversalAfter(v, id) }
        }

    override fun performAccessibilityAction(action: Int, arguments: android.os.Bundle?): Boolean {
        val i = ACTION_IDS.indexOf(action)
        if (i >= 0) { a11yActions.getOrNull(i)?.second?.invoke() ?: return false; return true }
        return super.performAccessibilityAction(action, arguments)
    }

    companion object {
        private val ACTION_IDS = intArrayOf(dev.nasawa.configlauncher.R.id.a11y_custom_action_0, dev.nasawa.configlauncher.R.id.a11y_custom_action_1,
            dev.nasawa.configlauncher.R.id.a11y_custom_action_2, dev.nasawa.configlauncher.R.id.a11y_custom_action_3,
            dev.nasawa.configlauncher.R.id.a11y_custom_action_4, dev.nasawa.configlauncher.R.id.a11y_custom_action_5,
            dev.nasawa.configlauncher.R.id.a11y_custom_action_6)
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

    /**
     * dev1 fix (b): rounded corners like Launcher3 on API 31+ ([WidgetCorners]); re-checked after every layout.
     * #511 recheck 19: on API 31+ a widget with sized RemoteViews switches its layout here when its size changes (the compact
     * layout and back), which rebuilds its views without going through [updateAppWidget]; a size change while one of its
     * controls has focus parks focus on this view around it, as [updateAppWidget] does.
     */
    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val w = right - left
        val h = bottom - top
        val resized = w != laidW || h != laidH
        laidW = w; laidH = h
        if (resized && laidOnce) parkingFocus("resize") { super.onLayout(changed, left, top, right, bottom) }
        else super.onLayout(changed, left, top, right, bottom)
        laidOnce = true
        WidgetCorners.enforce(this)
    }
    private var laidW = -1
    private var laidH = -1
    private var laidOnce = false

    /** #511 recheck 19: a new RemoteViews from the provider may rebuild the views; focus inside them is parked around it. */
    override fun updateAppWidget(remoteViews: android.widget.RemoteViews?) {
        parkingFocus("update") { super.updateAppWidget(remoteViews) }
    }

    /**
     * #511 recheck 19 (Archimedes: prevent the loss instead of repairing it). When a control inside this widget has keyboard
     * focus and [block] may rebuild the widget's views, focus is parked on this view first (descendants blocked, so the
     * request lands here), so removing the focused control doesn't make the framework hand focus to another item (on the
     * A51: the next widget's search pill). Afterwards the previous descendant focusability is put back, and focus goes back
     * to the same control if it is still there, else to the control with its id in the new views, else it stays on this
     * view (the widget's own view). If this view can't take focus, nothing is parked and [block] runs as before.
     */
    private inline fun parkingFocus(why: String, block: () -> Unit) {
        val held = if (hasFocus() && !isFocused) findFocus() else null
        if (held == null) { block(); return }
        val id = held.id
        val was = descendantFocusability
        val wasFocusable = isFocusable
        var parked = false
        try {
            descendantFocusability = FOCUS_BLOCK_DESCENDANTS
            isFocusable = true
            parked = runCatching { requestFocus() }.getOrDefault(false) && isFocused
            dev.nasawa.configlauncher.ui.FocusTrace.log { "park " + why + (if (parked) " on " else " FAILED on ") + dev.nasawa.configlauncher.ui.FocusTrace.name(this) + " from " + dev.nasawa.configlauncher.ui.FocusTrace.name(held) }
            if (!parked) { descendantFocusability = was; isFocusable = wasFocusable }
            block()
        } finally {
            descendantFocusability = was
            if (parked) unpark(held, id, wasFocusable, why) else isFocusable = wasFocusable
        }
    }

    private fun unpark(held: android.view.View, id: Int, wasFocusable: Boolean, why: String) {
        if (!isFocused) { isFocusable = wasFocusable; return }   // something else moved focus meanwhile: leave it there
        fun ok(v: android.view.View?) = v != null && v !== this && v.isAttachedToWindow && v.isFocusable && v.isShown
        var inside = false
        var p: android.view.View? = held
        while (p != null) { if (p === this) { inside = true; break }; p = p.parent as? android.view.View }
        val back = held.takeIf { inside && ok(it) }
            ?: (if (id != NO_ID) findViewById<android.view.View>(id)?.takeIf { ok(it) } else null)
        // A control inflated in this layout pass isn't laid out yet: focus taken now is moved again by the framework when
        // the pass lays it out (to the first control, seen in the size-change test). Hand back once it is laid out.
        if (back != null && (back.isLayoutRequested || !back.isLaidOut)) {
            dev.nasawa.configlauncher.ui.FocusTrace.log { "unpark " + why + " deferred until " + dev.nasawa.configlauncher.ui.FocusTrace.name(back) + " is laid out" }
            post { if (isFocused && ok(back)) handBack(back, wasFocusable, why) else if (!isFocused) isFocusable = wasFocusable }
            return
        }
        handBack(back, wasFocusable, why)
    }

    private fun handBack(back: android.view.View?, wasFocusable: Boolean, why: String) {
        val moved = back != null && runCatching { back.requestFocus() }.getOrDefault(false) && back.hasFocus()
        dev.nasawa.configlauncher.ui.FocusTrace.log { "unpark " + why + " -> " + (if (moved) dev.nasawa.configlauncher.ui.FocusTrace.name(back) else "stays on " + dev.nasawa.configlauncher.ui.FocusTrace.name(this)) }
        // On a control again: this view is no stop of its own. Still on it (the control is gone): it keeps focus, as
        // focusHostItself leaves it.
        if (moved) isFocusable = wasFocusable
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

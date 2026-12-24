package dev.nasawa.configlauncher.ui

import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * #439: where TalkBack focus (and keyboard focus) goes back to when a card's sheet or detail page closes. The window
 * that held it is gone and TalkBack would start again at the top of home, so (as #428/#432 did for a secret row) the
 * stop's semantics id is captured before opening and focus is requested over several frames, so a later
 * window-dismiss reset cannot win.
 *
 * [key] is the card's stop in the page chain (`l:<id>`, `t:<id>`); [neighbours] are the stops around it at the time it
 * opened, nearest first (the next stop, then the ones before it), for when the card is gone ([removed]).
 */
internal class FocusReturn(val key: String, val neighbours: List<String>, val removed: Boolean = false,
                           /** #469: [key] (or one of [neighbours], its other possible kinds) is not on screen yet: wait for it to arrive (an Undo that puts a card back). */
                           val arriving: Boolean = false,
                           /** Recheck 21 slice 2: with [arriving], wait for [key] itself (not a neighbour that is already there), e.g. the approved card after `Allow`. */
                           val awaitSelf: Boolean = false) {
    fun removing() = FocusReturn(key, neighbours, removed = true)
}

internal fun HomeTab.focusReturnFor(key: String) = FocusReturn(key, neighbours(key))

/**
 * Recheck 21 slice 3 (Grace #550 W3): the focus return after a consent prompt closes, as a pure function.
 * [fr] is the return recorded when the prompt (or the tile's sheet) opened, [tileAttached] whether the tile t:<id> is
 * still attached, [allowed] whether the consent store already has that card as allowed. A removed return (Remove from
 * home, or Move to… another page) is kept as it is, so focus goes to a neighbour at once. A tile that is still there and
 * not allowed (the prompt was dismissed), or a return that is not a tile, keeps the usual rules. Otherwise Allow turned
 * the tile into the live card l:<id>, so focus goes to it and waits for it (awaitSelf), even if it is not registered or
 * attached yet.
 *
 * Recheck 22 slice 1: the store marks the card allowed at once, but the screen reads that change a little later, so when
 * the prompt closes the approved tile can still be attached (seen with another card still waiting for OK, with the
 * needs-OK banner dismissed or shown). The tile then left a frame later and focus went on to a neighbouring tile. So an
 * allowed card goes to its live card even while its tile is still attached.
 */
internal fun afterConsentReturn(fr: FocusReturn, tileAttached: Boolean, allowed: Boolean = false): FocusReturn {
    if (fr.removed) return fr
    if (!fr.key.startsWith("t:") || (tileAttached && !allowed)) return fr
    val live = "l:" + fr.key.removePrefix("t:")
    return FocusReturn(live, fr.neighbours, arriving = true, awaitSelf = true)
}

/**
 * Where focus goes back to (#439, #443). One rule for every way a stop leaves or is left: the stop itself while it is
 * there (a closed sheet, a cancelled Move or Resize); once it is gone, the next stop on its page, else the one before
 * it, else the page itself (its label, then its dots), else the top bar (its first button). Next-first matches the Tab and TalkBack order.
 */
internal fun FocusReturn.order(): List<String> =
    (if (removed) neighbours else listOf(key) + neighbours) + listOf(HomeTab.PAGE, HomeTab.DOTS, HomeTab.TOP)

/**
 * Wait (for a removed stop) until its node has left the tree, then ask for focus on the stop, or on the first of its
 * neighbours (see [order]) that is still attached, for [frames] frames. Accessibility focus is only asked for while an
 * accessibility service is on; input focus (Tab, D-pad) while a keyboard or a service is in use.
 */
/** Test hook: the [FocusReturn] a sheet-close or Remove is about to restore with. */
internal var restoreFocusSeen: ((FocusReturn) -> Unit)? = null

/** Test hook: the stops attached, nearest first, when a restore asks for input focus, and the stop that took it (null if none). */
internal var restoreFocusTried: ((List<String>, String?) -> Unit)? = null

internal suspend fun HomeTab.restoreFocus(fr: FocusReturn, accessibility: Boolean, inputFocus: Boolean, frames: Int = FOCUS_RESTORE_FRAMES) {
    restoreFocusSeen?.invoke(fr)
    if (fr.removed) { var n = 0; while (holder(fr.key).attached && n++ < GONE_WAIT_FRAMES) withFrameNanos { } }
    if (fr.arriving) {
        var n = 0
        // Recheck 21 slice 2: after `Allow` a neighbour is attached from the start, so waiting for any stop ended at once and
        // focus went to that neighbour while the approved card was still on its way. Wait for the card itself instead.
        val arrived = { if (fr.awaitSelf) holder(fr.key).attached else (listOf(fr.key) + fr.neighbours).any { holder(it).attached } }
        while (!arrived() && n++ < GONE_WAIT_FRAMES) withFrameNanos { }
    }
    repeat(frames) {
        withFrameNanos { }
        val order = fr.order()
        val target = order.firstOrNull { holder(it).attached }
        if (inputFocus) {
            // Try each still-attached stop that can take input focus; a bound widget with no control fails
            // `requestFocus` and must not be the only attempt. The dots are not keyboard-focusable and the
            // label only with two pages: the top bar is the last resort.
            var took: String? = null
            val ok = order.any { k ->
                if (!holder(k).attached) return@any false
                took = k
                // #507 / #515: a bound hosted widget takes focus on its own view, not on a view inside it (its search field),
                // with TalkBack on or off.
                val widget = hostView(k)
                val got = (widget != null && focusHostItself(widget)) || inputEntry(k)?.let { r -> runCatching { r.requestFocus() }.getOrDefault(false) } == true
                if (!got) took = null
                got
            }
            restoreFocusTried?.invoke(order.filter { holder(it).attached }, took)
            if (!ok) runCatching { top.requestFocus() }
        }
        val h = target?.let { holder(it) }
        val v = h?.view
        if (accessibility && target != null) {
            // #465: a bound hosted widget is focused through its own view (see [HomeTab.hostView]).
            val widget = hostView(target)
            if (widget != null) widget.performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
            else if (h != null && v != null) requestAccessibilityFocus(h)
        }
    }
}

/**
 * #507: focus [host] itself, never a descendant: descendants are blocked while it asks, then unblocked again. The host is made
 * focusable only for as long as it holds that focus: a one-shot focus listener puts its focusable flag back when it
 * loses focus, so Shift+Tab back into the widget enters its last control (#447) instead of stopping on the container.
 */
internal fun focusHostItself(host: android.view.View): Boolean {
    val g = host as? android.view.ViewGroup ?: return runCatching { host.requestFocus() }.getOrDefault(false)
    val was = g.descendantFocusability
    val focusable = g.isFocusable
    var ok = false
    try {
        g.descendantFocusability = android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS
        g.isFocusable = true
        ok = g.requestFocus() && g.isFocused
    } finally {
        g.descendantFocusability = was
        if (!ok) g.isFocusable = focusable
    }
    if (ok && !focusable) {
        // Chain, don't replace, a listener the host already has.
        val previous = g.onFocusChangeListener
        lateinit var ours: android.view.View.OnFocusChangeListener
        ours = object : android.view.View.OnFocusChangeListener {
            override fun onFocusChange(v: android.view.View, hasFocus: Boolean) {
                previous?.onFocusChange(v, hasFocus)
                if (!hasFocus) {
                    v.isFocusable = false
                    if (v.onFocusChangeListener === ours) v.onFocusChangeListener = previous
                }
            }
        }
        g.onFocusChangeListener = ours
    }
    return ok
}


internal const val FOCUS_RESTORE_FRAMES = 8
internal const val GONE_WAIT_FRAMES = 90

/**
 * #459: wait until the pager has settled on [want], or give up. An interrupted page turn must not restore focus later
 * if the user later arrives at [want] by another route. [settleTimeoutMs] is the bound; tests may shorten it and must
 * use a test dispatcher (never the real clock).
 */
internal object PageListFocus {
    var settleTimeoutMs: Long = 2_000L
    suspend fun awaitSettled(settled: () -> Int, want: Int): Boolean =
        withTimeoutOrNull(settleTimeoutMs) { snapshotFlow { settled() }.first { it == want } } != null

    /** A newer page-list pick cancels the previous settle-and-restore job so it cannot move focus later. */
    fun start(scope: CoroutineScope, previous: Job?, block: suspend CoroutineScope.() -> Unit): Job {
        previous?.cancel()
        return scope.launch(block = block)
    }
}

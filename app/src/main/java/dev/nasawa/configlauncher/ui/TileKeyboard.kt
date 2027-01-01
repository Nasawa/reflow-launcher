package dev.nasawa.configlauncher.ui

import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.awaitFirstDown

/**
 * #440: keyboard Tab order on home. Compose walks Tab in composition order, which puts every card after every icon.
 * TalkBack's order (#429/#432) is the grid row by row, a card where it sits, then the dock, so each page lays an
 * explicit chain over its stops: [keys] in that order, one [FocusRequester] each. [after] is where Tab goes past the
 * last stop (the dock's first item); the first stop's Previous and the last's Next fall back to the tree otherwise.
 */
internal class TabChain(val keys: List<String>) {
    private val requesters = keys.associateWith { FocusRequester() }
    var after: () -> FocusRequester? = { null }
    /** #491: told which stop has focus (the home screen's [HomeTab.noteFocus]). */
    var note: (FocusRequester, Boolean) -> Unit = { _, _ -> }
    /** Where Shift+Tab goes before the first stop: the page label, or the last top-bar button (#453). */
    var before: () -> FocusRequester? = { null }

    /** #442: a card's tail (its zero-size last target) and `rev` (where Shift+Tab enters it), per card key. */
    private val tails = mutableMapOf<String, FocusRequester>()
    private val revs = mutableMapOf<String, FocusRequester>()
    /** Cards whose tail and rev targets are composed. A card the renderer can't parse has neither. */
    internal val cardEnds = mutableSetOf<String>()
    /** Set by `rev` just before it hands focus to the tail, so the tail goes back into the card instead of on. */
    internal val reversing = mutableSetOf<String>()
    /**
     * #442 S1: keys Tab must not land on. Bound hosted widgets (`h:`) start here, because their `AndroidView` often
     * has no focusable control (a clock, a photo); pointing `next`/`previous` at that requester makes `requestFocus`
     * fail and dead-ends the chain (the dock is skipped, Shift+Tab sticks on the last dock item).
     * [setCanFocus] takes a key out once a descendant can take focus.
     */
    private val unfocusable = keys.filter { it.startsWith("h:") }.toMutableSet()
    /** Observed by the page so [tabStop] recomposes `next`/`previous` when a widget gains or loses a control. */
    var canFocusTick by androidx.compose.runtime.mutableStateOf(0); private set
    fun setCanFocus(key: String, can: Boolean) {
        val changed = if (can) unfocusable.remove(key) else unfocusable.add(key)
        if (changed) canFocusTick++
    }
    fun tailOf(key: String) = tails.getOrPut(key) { FocusRequester() }
    fun revOf(key: String) = revs.getOrPut(key) { FocusRequester() }

    fun entry(key: String): FocusRequester? = requesters[key]
    /**
     * #442: where Shift+Tab lands on [key]'s stop coming from the stop after it. A card is entered at its last focusable
     * (its Reload button, say), the reverse of the forward order stop, buttons, next; everything else at its stop.
     */
    fun backEntry(key: String): FocusRequester? = if (key in cardEnds) revOf(key) else requesters[key]
    val first: FocusRequester? get() = keys.firstOrNull { it !in unfocusable }?.let(requesters::get)
    val last: FocusRequester? get() = keys.lastOrNull { it !in unfocusable }?.let(::backEntry)
    fun next(key: String): FocusRequester {
        val i = keys.indexOf(key).takeIf { it >= 0 } ?: return FocusRequester.Default
        return keys.drop(i + 1).firstOrNull { it !in unfocusable }?.let(requesters::get) ?: after() ?: FocusRequester.Default
    }
    fun previous(key: String): FocusRequester {
        val i = keys.indexOf(key).takeIf { it >= 0 } ?: return FocusRequester.Default
        return keys.take(i).asReversed().firstOrNull { it !in unfocusable }?.let(::backEntry) ?: before() ?: FocusRequester.Default
    }

    /**
     * Ask for focus on the first still-focusable stop after [key], then [after]; remember a failed `requestFocus`.
     * The direction goes with the request (#453): a bound widget is entered at its first control going forward and at
     * its last going back, however the request was made.
     */
    fun requestAfter(key: String): Boolean {
        val i = keys.indexOf(key).takeIf { it >= 0 } ?: return false
        for (k in keys.drop(i + 1)) {
            if (k in unfocusable) continue
            if (ask(requesters.getValue(k), FocusDirection.Next)) return true
            setCanFocus(k, false)
        }
        return after()?.let { ask(it, FocusDirection.Next) } == true
    }

    /** Ask for focus on the first still-focusable stop before [key], then [before]. */
    fun requestBefore(key: String): Boolean {
        val i = keys.indexOf(key).takeIf { it >= 0 } ?: return false
        for (k in keys.take(i).asReversed()) {
            if (k in unfocusable) continue
            val r = backEntry(k) ?: continue
            if (ask(r, FocusDirection.Previous)) return true
            setCanFocus(k, false)
        }
        return before()?.let { ask(it, FocusDirection.Previous) } == true
    }

    companion object {
        /**
         * How [requestAfter] and [requestBefore] ask for focus (#453). Tests replace this to pin that the forward
         * path passes [FocusDirection.Next] (the Previous side is also covered by the hosted-widget walk).
         */
        var ask: (FocusRequester, FocusDirection) -> Boolean =
            { r, d -> runCatching { r.requestFocus(d) }.getOrDefault(false) }
    }
}


/**
 * #509 / #511: a count of the user's keys and finger-downs, bumped by the activity before anything handles them (and by the
 * home screen's own key and touch hooks, and touch-mode changes). Focus that moves while it stays the same moved without the
 * user: the framework's fallback, a widget's relayout, a late Compose callback.
 */
/** #512 audit: how long a widget marked as leaving may stay blocked from focus while still attached. */
internal const val LEAVING_BLOCK_MS = 2_000L

/** Recheck 17: how many times a restore that landed may run again for the same relayout when focus is moved off it. */
private const val MAX_RESTORES_AGAIN = 2

internal object UserInput {
    var count = 0
        private set
    /** What the last pulse was (key, touch, touchmode, input), for the focus trace only. */
    var lastKind = "none"
        private set
    fun pulse(kind: String = "input") {
        count++; lastKind = kind
        // Recheck 24 group 3: the last key or touch, not counting touch-mode changes, across every window.
        if (kind == "key" || kind == "touch") lastReal = kind
    }
    /** Recheck 24 group 3 (C, 490, 451): "key" or "touch" of the last real user input in any window, or "none". */
    var lastReal by androidx.compose.runtime.mutableStateOf("none")
        private set
}

/** What the dock and the pages share: the dock's first item, and the current page's chain to come back to. */
internal class HomeTab {
    val dockFirst = FocusRequester()
    /**
     * The last stop of the top bar before the grid: `⋮`, or `Done` in the edit bar. On a rail posture the head (`Apps`, `⋮`)
     * is TalkBack's first stop but composes after the pager. #453: Tab from here goes to the page label, or the page's first
     * stop, and Shift+Tab from the page's first stop comes back to the label or here, never by tree order.
     */
    val headLast = FocusRequester()
    /** #453: the page label can take keyboard focus (two pages or more, no title bar in its place). */
    var labelStop = false
    /** The first tappable `{page}` slot is composed, so [pageLabel] is attached. A date/time-only bar leaves this false. */
    var pageSlot = false
    /** The first top-bar button (`Apps`, or the first edit-bar button): where Tab wraps to from the end. */
    val top = FocusRequester()
    /** The dock's last item (#442): Shift+Tab from [top] wraps back to it. */
    val dockLast = FocusRequester()
    /** #443: the page label (the page itself, keyboard-focusable with two pages or more); the dots have a semantics id only. */
    val pageLabel = FocusRequester()
    var rail = false
    /** The dock has an item to land on; an empty dock leaves Tab to the tree. */
    var hasDock = false
    /**
     * #448: the Undo snackbar (icon, folder, dock item, card or hosted widget) is a Tab stop while it is shown: after
     * the last dock item (or the page's last stop with no dock), before the wrap to the first top-bar button.
     * Undo comes first, then ✕. Focus never moves onto it by itself.
     */
    val snackUndo = FocusRequester()
    val snackDismiss = FocusRequester()
    var snackShown by androidx.compose.runtime.mutableStateOf(false)
    /** The snackbar had keyboard focus when it left (dismissed or timed out, not undone): focus goes on to [top]. */
    var snackHeldFocus = false
    /** The snackbar went away because Undo was pressed: the restore-focus rule applies instead. */
    var snackUndone = false

    /**
     * #469: the permissions banner (B9) is two Tab stops, `Review` then `×`, between the last top-bar button and the page
     * (its label, or its first stop), while it is shown. Shift+Tab goes back the same way.
     */
    val bannerReview = FocusRequester()
    val bannerDismiss = FocusRequester()
    var bannerShown by androidx.compose.runtime.mutableStateOf(false)
    private var reviewFocused = false
    private var dismissFocused = false
    /** #497: a banner button gained or lost keyboard focus ([noteFocus] does the same for every stop outside the banner). */
    fun noteBannerFocus(review: Boolean, focused: Boolean) {
        val was = bannerHasFocus()
        if (review) reviewFocused = focused else dismissFocused = focused
        if (focused) { lost = null; lostHeld = null; lastHeld = HeldFocus(banner = true) }
        // Grace #567 B1b: a banner button has no rotation key, so forget the saved stop; the restore then falls back to
        // the first grid item instead of returning to the stop focused before the banner.
        if (focused) clearSavedKeyboardStop()
        else if (was && nothingFocused()) { lost = LostFocus(null, downs); lostHeld = HeldFocus(banner = true); lostHeldAt = downs }
        else if (was) focusMaybeLost()
    }
    /** The dismiss button was pressed with keyboard focus on the banner: focus goes on to the page once the banner is gone. */
    var bannerHeldFocus by androidx.compose.runtime.mutableStateOf(false)
    /** #491: the dismiss button was pressed with focus elsewhere (a dock icon, a tile): focus stays on that stop once the banner is gone. */
    var bannerKeepFocus by androidx.compose.runtime.mutableStateOf(false)
    /** Keyboard focus is on one of the banner's buttons right now. */
    fun bannerHasFocus() = reviewFocused || dismissFocused
    /** The banner left the screen (its composable left the composition). */
    fun bannerLeft() { bannerBlocksFocus = false; bannerShown = false; reviewFocused = false; dismissFocused = false; lost = null; lostHeld = null; if (lastHeld?.banner == true) lastHeld = null; bannerPressEnded() }

    /**
     * #491: the stop outside the banner that has keyboard focus right now (a grid stop, a dock item, the top bar's first button
     * or the page label), noted by [noteFocus]. A touch on a banner button saves it as the finger goes down, so a touch that costs
     * the keyboard its focus can give it back.
     */
    /**
     * #509 / #510 (Archimedes, recheck 13): what had keyboard focus, as references rather than a category. [view] is the focused
     * Android view when it is inside a hosted widget, [node] the focused Compose focus target otherwise; [ownerKey] is the grid
     * stop (hosted widget or card) the focused control sits in, if any; [stop] is the requester noted for a Compose stop, used
     * when the exact node can't be read; [banner] when focus was on the banner itself.
     */
    internal class HeldFocus(
        val view: android.view.View? = null,
        val stop: FocusRequester? = null,
        val ownerKey: String? = null,
        val ownerViewId: Int = android.view.View.NO_ID,
        val banner: Boolean = false,
        /** Grace #516 should-fix 1: something inside home had focus that no record names (edit mode's + Page, say). */
        val unknown: Boolean = false,
    )
    /** The home screen's root view (the Compose view), for reading what has focus. */
    var rootView: android.view.View? = null
    /** The last thing that had keyboard focus, with the stop noted for it. */
    private var lastHeld: HeldFocus? = null

    /**
     * #510 (Archimedes, #516 rework): a card's inner Compose controls (Reload data, Open) have no stop of their own, so each gets
     * a FocusRequester and reports its focus here. [focusedInner] is the inner control that has focus now, if any.
     */
    private val innerReqs = mutableMapOf<String, FocusRequester>()
    private class InnerFocus(val cardKey: String, val id: String, val req: FocusRequester)
    private var focusedInner: InnerFocus? = null
    fun innerRequester(cardKey: String, id: String): FocusRequester = innerReqs.getOrPut("$cardKey/$id") { FocusRequester() }
    /** Grace #516 nit (#512 audit): a card control left composition; its requester is dropped so the map does not grow forever. */
    fun forgetInner(cardKey: String, id: String) {
        val r = innerReqs.remove("$cardKey/$id") ?: return
        if (focusedInner?.req === r) focusedInner = null
    }
    internal fun innerRequesterCount(): Int = innerReqs.size
    fun noteInnerFocus(cardKey: String, id: String, req: FocusRequester, focused: Boolean) {
        if (focused) reportKeyboardFocus(cardKey)
        if (focused) {
            focusedInner = InnerFocus(cardKey, id, req)
            lastHeld = HeldFocus(stop = req, ownerKey = cardKey)
            lostHeld = null
        } else if (focusedInner?.req === req) {
            val was = lastHeld
            focusedInner = null
            if (anythingFocused()) return
            lostHeld = was ?: HeldFocus(stop = req, ownerKey = cardKey); lostHeldAt = downs
            lastHeld = null
        }
    }
    private fun hostKeyOf(v: android.view.View?): Pair<String, android.view.View>? {
        if (v == null) return null
        for ((k, h) in hostViews) { var p: android.view.View? = v; while (p != null) { if (p === h) return k to h; p = p.parent as? android.view.View } }
        return null
    }
    /** The card or hosted widget stop whose requester is [r], if [r] is one. */
    private fun ownerKeyOfStop(r: FocusRequester): String? =
        holders.keys.firstOrNull { (it.startsWith("l:") || it.startsWith("h:")) && entry(it) === r }
    /**
     * #511 (recheck 15 row 267): the control inside a hosted widget that focus is to be kept on: where the user's own key or
     * touch put it ([claimInputs] is [UserInput.count] then). Focus that arrives in another widget's control with no input in
     * between (the framework's fallback while a relayout hides the claimed control, or a restore) does not take the claim, so
     * only one widget's control is ever restored. Before, the fallback target was claimed too, and the two restores took
     * turns: focus bounced between W1's control and W2's search pill several times a second.
     */
    private var claimView: android.view.View? = null
    private var claimKey: String? = null
    private var claimId = android.view.View.NO_ID
    private var claimInputs = -1
    private fun viewFocused(v: android.view.View, key: String) {
        // Recheck 24 group 1 (Claw 463): remember the hosted widget that holds keyboard focus, with the input count, so a
        // reload that removes it can be answered by id even after its view is gone.
        if (key.startsWith("h:")) { heldHostMember = key; heldHostMemberInputs = UserInput.count }
        if (claimInputs != UserInput.count || claimKey == null || claimKey == key) {
            claimView = v; claimKey = key; claimId = v.id; claimInputs = UserInput.count
        }
        lastHeld = HeldFocus(view = v, ownerKey = key, ownerViewId = v.id)
        lostHeld = null
    }
    /** Something lost focus: if nothing has it now, remember what had it, with the touch count at that moment. */
    private fun focusMaybeLost() {
        if (anythingFocused()) return
        val l = lastHeld ?: return
        lostHeld = l; lostHeldAt = downs
        lastHeld = null
    }
    internal fun anythingFocusedPublic(): Boolean = anythingFocused()
    internal fun pageLabelHasFocus(): Boolean = pageLabelFocused
    internal fun topHasFocus(): Boolean = top in focusedStops
    /** A banner hand-off (or the keep-nothing clearing) is still to run or running. */
    internal var bannerHanding = false
    /** The banner just left and its hand-off has not finished: where focus goes is still being decided there. */
    internal fun bannerHandOffPending(): Boolean = bannerHanding || bannerKeepFocus || bannerHeldFocus || bannerKeepNothing
    private fun anythingFocused(): Boolean {
        if (focusedStops.isNotEmpty() || bannerHasFocus() || focusedInner != null) return true
        val root = rootView ?: return focusedView != null
        val f = root.rootView.findFocus() ?: return false
        // A hosted widget's view (the widget itself or a control inside it) holds focus.
        if (hostKeyOf(f) != null) return f.hasFocus()
        // The Compose view keeps window focus even when no Compose node has it: only the records above say so.
        return !isComposeView(f) && f.isFocused
    }
    private fun isComposeView(v: android.view.View) = v === rootView
    private var lostHeld: HeldFocus? = null
    private var lostHeldAt = -1

    private val focusedStops = LinkedHashSet<FocusRequester>()
    private fun current(): FocusRequester? = focusedStops.lastOrNull()
    private fun nothingFocused() = focusedStops.isEmpty() && !bannerHasFocus()

    /**
     * #497: the last stop to lose keyboard focus, when that left nothing focused, and how many touches had started by then
     * ([downs]); [stop] is null when it was a banner button. On the A51 a finger going down costs the focused stop its focus
     * BEFORE the first pointer event reaches the banner button, so [bannerPressed] finds nothing focused and has to look at what
     * was lost a moment ago. It only counts while no touch has started since: a touch somewhere else that dropped focus earlier
     * is a touch with nothing focused, and a banner touch after it moves nothing.
     */
    private class LostFocus(val stop: FocusRequester?, val atDown: Int, val view: android.view.View? = null, val owner: FocusRequester? = null)
    private var lost: LostFocus? = null
    private var downs = 0
    /** #504: fingers on the home screen right now. */
    private var pointersDown = 0
    /** #504: fingers that were already down when the banner button's own finger went down. */
    private var othersAtPress = 0
    /** A finger went down somewhere on the home screen (counted after the banner's own button has seen it, see [countTouches]). */
    fun touchStarted() {
        downs++; pointersDown++; touchesSinceTouchMode++; UserInput.pulse("touch")
        // Recheck 23 group 8 (Claw 441/486): a touch forgets the remembered rotation stop.
        keyboardFocusChanged?.invoke(null)
    }

    /** Recheck 22 slice 9 (Grace #567 B2): finger-downs so far, so a pending rotation restore can see a new touch. */
    fun touchCount(): Int = downs

    /** The key press that only showed focus ([firstKey]): its key code and down time. */
    private var showingPress: Pair<Int, Long>? = null

    /**
     * The first key on home while nothing has focus only shows focus. Enter, numpad Enter, centre and Space: on the first
     * grid item of the current page, and that press, its repeats and its release do nothing else, however long it is held.
     * Tab and the arrows: on the first top-bar button, and holding them goes on from there; Shift+Tab goes back from there.
     * True when [e] is used up. [HomeFocusRoot] calls this for every key the window gets.
     */
    fun firstKey(e: android.view.KeyEvent, nothingFocused: Boolean): Boolean {
        val down = e.action == android.view.KeyEvent.ACTION_DOWN
        showingPress?.let { (key, time) ->
            // A release carries the down time of the last key that went down, which need not be its own: match it by the key.
            if (e.keyCode == key) {
                if (down && e.downTime == time) return true
                showingPress = null
                if (!down) return true
                // A new press of the same key: the first one's release went to another window (a touch opened the drawer).
            }
        }
        if (!down || !nothingFocused) return false
        fun show(r: FocusRequester?) = r != null && runCatching { r.requestFocus() }.getOrDefault(false)
        if (!HeldActivationKeys.isActivation(e.keyCode)) return isFocusMove(e.keyCode) && show(top) && !e.isShiftPressed
        if (!show(firstGridStop()?.let(::inputEntry))) return false
        showingPress = e.keyCode to e.downTime
        return true
    }

    /** A key went down in home's window ([HomeFocusRoot]). */
    fun keyStarted() { keysSeen++; UserInput.pulse("key") }

    private var keysSeen = 0

    /** Grace #567 B4: key presses seen by the home screen so far, so a pending rotation restore can see a new key. */
    fun keyCount(): Int = keysSeen
    /** No finger is pressed any more: the count is 0 whatever ups were missed. */
    fun touchesAllUp() { if (pointersDown != 0) { pointersDown = 0; if (nothingFocused()) { lost = null; lostHeld = null } } }
    /** #504: a finger lifted or its touch was cancelled. When the last one is up and nothing has focus, a lost focus is stale. */
    fun touchEnded() {
        if (pointersDown > 0) pointersDown--
        if (pointersDown == 0 && nothingFocused()) { lost = null; lostHeld = null }
    }

    /**
     * #505 (row 195): the view that has keyboard focus inside a hosted widget, and the requester of the widget's grid stop ([owner]).
     * Noted when focus is lost, like a stop, so a touch on the banner can give it back.
     */
    private var focusedView: android.view.View? = null
    private var focusedViewOwner: FocusRequester? = null
    fun noteViewFocus(v: android.view.View?, owner: FocusRequester?) {
        if (v != null && owner != null) reportKeyboardFocus(keyOfRequester(owner))
        if (v != null) { focusedView = v; focusedViewOwner = owner; lost = null }
        else if (focusedView != null) {
            val was = focusedView; val own = focusedViewOwner
            focusedView = null; focusedViewOwner = null
            if (nothingFocused()) lost = LostFocus(null, downs, was, own)
        }
    }
    private var keptView: android.view.View? = null
    private var keptOwner: FocusRequester? = null

    /**
     * Recheck 22 slice 9 (ux §1.5): told the stop key that has keyboard focus, or null when keyboard focus is gone because
     * the window went into touch mode. A plain focus loss (the activity being recreated) is not reported, so the last key
     * survives the rotation.
     */
    var keyboardFocusChanged: ((String?) -> Unit)? = null

    /**
     * Recheck 22 slice 9: a hardware key was pressed since the window last entered touch mode, or a rotation gave keyboard
     * focus back. Focus that arrives without a key (a dialog closing) is not keyboard focus, so it is not remembered, and
     * the window's default focus is refused until then (see [HomeFocusRoot]).
     */
    var keyboardUsed = false
        private set
    private var lastKeyboardKey: String? = null

    /** Recheck 23 group 6 (Claw 451): a hardware key was used at some point in this run, even if touch mode came later. */
    var keyboardEverUsed = false
        private set

    /** A rotation put keyboard focus back on its stop: the keyboard is still what is in use. */
    fun keyboardRestored() { keyboardUsed = true }

    /** A key went down that moves focus or acts on what has it ([HomeFocusRoot]). */
    fun noteKeyboardKey() {
        keyboardUsed = true
        // A stop can hold focus from before the window entered touch mode, which forgot it: record the stop focused now.
        if (lastKeyboardKey == null) focusedStops.lastOrNull()?.let { r -> keyOfRequester(r)?.let { lastKeyboardKey = it } }
        keyboardEverUsed = true
        lastKeyboardKey?.let { keyboardFocusChanged?.invoke(it) }
    }

    private fun keyOfRequester(r: FocusRequester): String? {
        for (c in pages.values) for (k in c.keys) if (c.entry(k) === r) return k
        dockKeys.firstOrNull { dockReqs[it] === r }?.let { return it }
        if (r === pageLabel) return PAGE
        if (r === top) return TOP
        if (r === headLast) return MORE
        return null
    }

    /** Grace #567 B1b: keyboard focus is on a stop with no rotation key (More options is keyed; banner and snackbar are not). */
    private fun clearSavedKeyboardStop() {
        if (rootView?.isInTouchMode == true) return
        lastKeyboardKey = null
        if (!keyboardUsed) return
        keyboardFocusChanged?.invoke(UNKEYED)
    }

    private fun reportKeyboardFocus(key: String?) {
        if (key == null) return
        // Focus given in touch mode (the approved card after a touch on Allow): noteKeyboardKey reports it if a key follows.
        if (rootView?.isInTouchMode == true) { lastKeyboardKey = key; return }
        lastKeyboardKey = key
        if (!keyboardUsed) return
        keyboardFocusChanged?.invoke(key)
    }

    /** Recheck 22 slice 9: the first grid stop of the current page, for when the remembered item is gone. */
    fun firstGridStop(): String? = currentPage()?.let { pages[it]?.keys?.firstOrNull() }

    fun noteFocus(r: FocusRequester, focused: Boolean) {
        if (focused && keyOfRequester(r) == null) clearSavedKeyboardStop()
        if (focused) reportKeyboardFocus(keyOfRequester(r))
        if (focused) { lastHeld = HeldFocus(stop = r, ownerKey = ownerKeyOfStop(r), banner = false); lostHeld = null }
        if (focused) { focusedStops.remove(r); focusedStops.add(r); lost = null }
        else if (focusedStops.remove(r) && nothingFocused()) lost = LostFocus(r, downs)
        if (!focused && lastHeld?.stop === r && lastHeld?.view == null) {
            if (!anythingFocused()) { lostHeld = lastHeld; lostHeldAt = downs }
            lastHeld = null
        }
    }
    private var pressInside = false
    private var pressSaved: FocusRequester? = null
    private var keptViewSaved: android.view.View? = null
    private var keptOwnerSaved: FocusRequester? = null

    /**
     * Finger down on a banner button: was focus on the banner, and if not, which stop had it. Focus lost by this very touch counts
     * as held ([lost]); the banner is the only "inside".
     */
    /** #509: the focus held at the banner touch's first down, as references (null: nothing had focus). */
    private var pressHeld: HeldFocus? = null
    private var pressCaptured = false
    private var keptHeld: HeldFocus? = null
    /**
     * What has focus right now, public API only: the focused view from findFocus() when it is a hosted widget's view, else the
     * Compose stop or card inner control recorded by onFocusChanged, else the banner. Null when nothing has focus.
     */
    /** Grace #516 should-fix 1: keyboard focus is somewhere inside the home screen (its root's onFocusChanged hasFocus). */
    private var homeHasFocus = false
    fun noteHomeFocus(has: Boolean) { homeHasFocus = has; if (has) focusGained() }

    /**
     * #509 (row 191) / #510: the number of touches ([downs]) when this window last entered touch mode, and what had keyboard
     * focus just before it did. The window enters touch mode as a finger goes down, before that touch is delivered; the
     * framework then moves or drops the keyboard focus (a control inside a hosted widget can't keep focus in touch mode, and
     * Compose's clickables stop being focusable), and Compose reports its part a frame or more later. So what the records say
     * at the banner button's first down depends on timing; what they said when touch mode was entered does not.
     */
    /**
     * Grace #560 B2: finger-downs counted since the window last entered touch mode (the touch that entered it is counted after
     * it, in the Final pass). 0 at a pill's finger-down (Initial pass) means no earlier touch has happened since, so this
     * finger-down is the one that put the window in touch mode.
     */
    private var touchesSinceTouchMode = 0
    /** Grace #560 B2: true when the finger-down being handled now is the one that put the window in touch mode. */
    fun touchModeEnteredByThisDown(): Boolean = touchModeAt >= 0 && touchesSinceTouchMode == 0 && !touchModeEnteredElsewhere
    private var touchModeAt = -1
    /** Grace #560: the window entered touch mode while home did not have window focus. */
    private var touchModeEnteredElsewhere = false
    private var touchModeHeld: HeldFocus? = null
    fun touchModeChanged(inTouch: Boolean) {
        UserInput.pulse("touchmode")
        if (inTouch) {
            keyboardUsed = false
            lastKeyboardKey = null
            // Recheck 23 group 8 (Claw 441/486): a rotation can put the new window in touch mode without any touch, which
            // forgot the remembered stop after the first restore. Only a touch or a new key press forgets it.
            touchModeAt = downs
            touchModeHeld = focusedNow()
            touchesSinceTouchMode = 0
            // Grace #560: a touch-mode change while home does not have window focus came from another window
            // (a sheet, the IME or the shade). The next home finger-down is not the one that entered touch mode.
            touchModeEnteredElsewhere = rootView?.hasWindowFocus() == false
        } else { touchModeAt = -1; touchModeHeld = null; touchModeEnteredElsewhere = false }
    }
    /** A hosted widget's view that holds real (view-system) focus right now, if any. */
    private fun widgetViewFocusedNow(): HeldFocus? {
        val f = rootView?.rootView?.findFocus() ?: return null
        val host = hostKeyOf(f) ?: return null
        if (!f.isFocused) return null
        return if (f !== host.second) HeldFocus(view = f, ownerKey = host.first, ownerViewId = f.id) else HeldFocus(view = f, stop = entry(host.first), ownerKey = host.first)
    }

    private fun focusedNow(): HeldFocus? {
        val root = rootView ?: return lastHeld
        val f = root.rootView.findFocus()
        if (f != null) {
            val host = hostKeyOf(f)
            if (host != null && f !== host.second) return HeldFocus(view = f, ownerKey = host.first, ownerViewId = f.id)
            if (host != null) return HeldFocus(view = f, stop = entry(host.first), ownerKey = host.first)
            if (!isComposeView(f) && f.isFocused) return lastHeld
        }
        focusedInner?.let { return HeldFocus(stop = it.req, ownerKey = it.cardKey) }
        if (bannerHasFocus()) return HeldFocus(banner = true)
        focusedStops.lastOrNull()?.let { r -> return HeldFocus(stop = r, ownerKey = ownerKeyOfStop(r)) }
        if (homeHasFocus) return HeldFocus(unknown = true)
        return null
    }

    /**
     * Finger down on a banner button: capture what had keyboard focus at this first down event ([HeldFocus]), or null.
     * Focus lost by this very touch (before its down reached the button) counts as held; the banner is the only "inside".
     */
    fun bannerPressed() {
        // #504: only focus present at this very touch's first down counts as held. This button's own finger is not counted yet
        // (counted in the Final pass, see [countTouches]). If another finger was already down (row 192), its own down is what
        // cleared focus, and nothing is held; an earlier touch that already cleared focus and lifted likewise leaves nothing.
        othersAtPress = pointersDown
        pressCaptured = true
        val fresh = lostHeld?.takeIf { it === lostHeld && lostHeldAt == downs && othersAtPress == 0 }
        val root = rootView
        val held = when {
            othersAtPress > 0 -> null
            // #510: this very touch put the window in touch mode: what had focus just before (the framework moves it right after).
            root != null && touchModeAt >= 0 && touchModeAt == downs -> touchModeHeld
            // #509 row 191: the window was already in touch mode from an earlier touch, which took keyboard focus away (Compose may
            // report that loss only after this down). Only a hosted widget's view that really holds view focus counts.
            root != null && root.isInTouchMode -> widgetViewFocusedNow()
            else -> focusedNow() ?: fresh
        }
        pressHeld = held
        pressInside = held?.banner == true || (root == null && bannerHasFocus())
        // #509: nothing had focus: block the banner's buttons from taking focus from this first down on, not only after the click.
        if (held == null) { bannerBlocksFocus = true; pressBlocked = true }
        pressSaved = if (pressInside) null else held?.stop
        keptView = if (pressInside) null else held?.view
        keptOwner = null
    }

    /** The touch that started in [bannerPressed] is over (after its click, if it was one): nothing is left over for a later click. */
    fun bannerPressEnded() {
        pressInside = false; pressSaved = null; pressCaptured = false; pressHeld = null
        // A touch that blocked the banner at its first down and did not end in a keep-nothing collapse lifts the block again.
        if (pressBlocked && !bannerKeepNothing) bannerBlocksFocus = false
        pressBlocked = false
    }
    private var pressBlocked = false

    /** Where focus goes once a banner button's action is done (#491). */
    enum class BannerFocus { NONE, PAGE, KEEP }

    /**
     * A banner button was activated. Focus was on the banner (now, or when the finger went down): [BannerFocus.PAGE], the stop
     * the banner led on to. Focus was elsewhere: [BannerFocus.KEEP], right where it was, even if the touch took it.
     */
    private var kept: FocusRequester? = null
    fun bannerActed(): BannerFocus {
        val touched = pressCaptured
        val focus = when {
            // A touch decides by what it captured at its first down (#509): the banner itself, something else, or nothing.
            // Focus the banner button may have gained later in the same touch does not turn "nothing" into the page.
            touched -> when {
                pressInside -> BannerFocus.PAGE
                // Grace #516 should-fix 1: focus was on a control nothing names; a held focus that can't be given back goes to the page.
                pressHeld?.unknown == true -> BannerFocus.PAGE
                pressHeld != null -> BannerFocus.KEEP
                else -> BannerFocus.NONE
            }
            bannerHasFocus() -> BannerFocus.PAGE
            pressSaved != null || keptView != null -> BannerFocus.KEEP
            else -> BannerFocus.NONE
        }
        keptHeld = if (focus == BannerFocus.KEEP) pressHeld else null
        if (focus == BannerFocus.NONE && touched) {
            bannerBlocksFocus = true
            bannerKeepNothing = true
            holdNothingAt = UserInput.count
            if (bannerHasFocus()) clearFocus()
        }
        kept = pressSaved
        keptViewSaved = keptView; keptOwnerSaved = keptOwner
        bannerPressEnded()
        return focus
    }

    /**
     * #509 (a): the × touch started with nothing focused, so nothing is refocused. Set before the banner collapses, so the
     * banner's buttons stop being focusable and the framework's focus search (when the focused × leaves) can't pick Apps.
     */
    var bannerBlocksFocus by androidx.compose.runtime.mutableStateOf(false)
    /** Clears keyboard focus (the home screen's focus manager), used when nothing may be focused afterwards. */
    var clearFocus: () -> Unit = {}
    /** #509: the × touch started with nothing focused: after the collapse nothing may be focused (the hand-off clears what the framework picked). */
    var bannerKeepNothing = false

    /**
     * #509: after a × touch that found nothing focused, nothing may take focus until the user's next key or touch ([UserInput]),
     * however late it comes (on the A51, Apps took focus again 0.1 to 0.3 s after the collapse). [holdNothingClear] (set by the
     * home screen) clears it. Only while the window is in touch mode, where clearing focus stays cleared; out of touch mode a key
     * has come, which ends the hold anyway.
     */
    private var holdNothingAt = -1
    internal fun holdingNothing(): Boolean = holdNothingAt >= 0 && holdNothingAt == UserInput.count
    var holdNothingClear: () -> Unit = {}
    private fun focusGained() {
        if (holdNothingAt < 0) return
        if (holdNothingAt != UserInput.count) { holdNothingAt = -1; return }
        if (rootView?.isInTouchMode != false) holdNothingClear()
    }

    /** The dismiss button: the banner collapses to the chip, then [bannerActed] decides where focus ends up. */
    fun bannerDismissed() {
        when (bannerActed()) {
            BannerFocus.PAGE -> bannerHeldFocus = true
            BannerFocus.KEEP -> bannerKeepFocus = true
            BannerFocus.NONE -> Unit
        }
    }

    /** #491: Review opened the review list from the banner; what to do with focus when the list closes. */
    var reviewReturn = BannerFocus.NONE
    fun bannerReviewOpened() { reviewReturn = bannerActed() }

    /** #449: dock items by stop key (`d:<id>`), in dock order, for focus return after a dock-item removal. */
    private val dockKeys = mutableListOf<String>()
    private val dockReqs = mutableMapOf<String, FocusRequester>()
    fun setDock(ids: List<String>) { dockKeys.clear(); ids.mapTo(dockKeys) { DOCK + it } }
    fun dockReq(key: String): FocusRequester = dockReqs.getOrPut(key) { FocusRequester() }
    private fun afterDock(): FocusRequester? = if (snackShown) snackUndo else top
    private fun beforeTop(): FocusRequester = when {
        snackShown -> snackDismiss
        hasDock -> dockLast
        else -> currentPage()?.let { pages[it]?.last } ?: FocusRequester.Default
    }
    private val pages = mutableMapOf<String, TabChain>()
    var currentPage: () -> String? = { null }

    private val holders = mutableMapOf<String, SemanticsIdHolder>()
    /** The semantics id of a stop's node (#439), kept across recompositions; cleared when the node detaches. */
    fun holder(key: String): SemanticsIdHolder = holders.getOrPut(key) { SemanticsIdHolder() }

    /**
     * #465: a bound hosted widget's own view, by stop key (`h:<id>`). TalkBack puts accessibility focus on the widget through
     * this view: the Compose cell around it has no content of its own, so asking for focus on the cell's semantics id lands
     * on the next focusable stop instead of the widget.
     */
    private val hostViews = mutableMapOf<String, android.view.View>()
    /** Drop references to views inside [old], a widget view that is gone or whose focus was released. */
    private fun forgetViewsInside(old: android.view.View) {
        fun inside(x: android.view.View?): Boolean { var p = x; while (p != null) { if (p === old) return true; p = p.parent as? android.view.View }; return false }
        if (inside(focusedView)) { focusedView = null; focusedViewOwner = null }
        if (inside(claimView)) claimView = null
        if (inside(settledOld)) { settledOld = null; settledKey = null }
        // Recheck 18: a rebuild restore that landed on the widget's own view keeps the detached old control (for its id); drop
        // it with the widget it belonged to.
        settledKey?.let { k -> hostViews[k].let { if (it == null || it === old) { settledOld = null; settledKey = null } } }
        if (inside(keptViewSaved)) { keptViewSaved = null; keptOwnerSaved = null }
        if (inside(keptView)) { keptView = null; keptOwner = null }
        if (inside(lost?.view)) lost = null
        // Grace #508 nit: drop only the view; the widget it belonged to stays, so a pending × touch still returns to its stop.
        fun withoutView(h: HeldFocus?) = if (h?.view != null && inside(h.view)) HeldFocus(stop = h.stop, ownerKey = h.ownerKey, ownerViewId = h.ownerViewId, banner = h.banner) else h
        pressHeld = withoutView(pressHeld)
        keptHeld = withoutView(keptHeld)
        lastHeld = withoutView(lastHeld)
        lostHeld = withoutView(lostHeld)
        touchModeHeld = withoutView(touchModeHeld)
        if (inside(focusedHostChild)) watchHostChild(null, null)
    }
    fun setHostView(key: String, v: android.view.View?) {
        if (v == null) {
            // Recheck 23 group 5: a stack's crossfade can release an older view of the same member after the current one
            // registered. That late release must not drop the view that is still on screen.
            if (hostViews[key]?.isAttachedToWindow == true) return
            // The widget's view is gone: drop references to views inside it.
            hostViews.remove(key)?.let { forgetViewsInside(it); watchHostSize(it, false) }
        } else {
            hostViews[key]?.takeIf { it !== v }?.let { forgetViewsInside(it); watchHostSize(it, false) }
            hostViews[key] = v
            watchHostSize(v, true)
        }
    }
    /** Recheck 24 group 1 (Claw 463): the hosted widget (h:<id>) that last held keyboard focus, if no key or touch came since. */
    private var heldHostMember: String? = null
    private var heldHostMemberInputs = -1
    fun heldHostMember(): String? = heldHostMember?.takeIf { heldHostMemberInputs == UserInput.count }
    fun clearHeldHostMember() { heldHostMember = null }

    fun hostView(key: String): android.view.View? = hostViews[key]?.takeIf { it.isAttachedToWindow }

    /**
     * #511: the view inside a hosted widget that has keyboard focus, followed through the widget's view hierarchy. A rebuild
     * (RemoteViews re-inflated) detaches it without a window focus change we can rely on, so its detach is watched directly.
     */
    private var focusedHostChild: android.view.View? = null
    private var focusedHostKey: String? = null
    private val detachWatch = object : android.view.View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: android.view.View) {}
        override fun onViewDetachedFromWindow(v: android.view.View) {
            v.removeOnAttachStateChangeListener(this)
            val key = focusedHostKey
            if (focusedHostChild !== v || key == null) return
            focusedHostChild = null; focusedHostKey = null
            val h = hostViews[key] ?: return
            // #517: a widget that is leaving (or already gone) gets no focus back; its nodes are detaching.
            if (!h.isAttachedToWindow || isLeaving(h)) return
            val id = v.id
            // #511 (recheck 15): a rebuild is a relayout event of its own; its restore supersedes any pending one.
            relayouts++
            FocusTrace.log { "rebuild " + key + ": focused " + FocusTrace.name(v) + " detached; rebuild restore scheduled" }
            val token = ++restoreToken
            val at = UserInput.count
            fun current() = token == restoreToken && UserInput.count == at
            // Removing the old views can run posted work, animation callbacks and idle handlers before the new views are
            // added, so wait for the widget's next layout pass, which follows the new views being added.
            val g = h as? android.view.ViewGroup
            if (g == null) { h.post { if (current() && h.isAttachedToWindow && hostViews[key] === h) restoreAfterRebuild(h, key, id, v) }; return }
            lateinit var layoutWatch: android.view.ViewTreeObserver.OnGlobalLayoutListener
            var ran = false
            fun go() {
                if (ran) return
                ran = true
                if (g.viewTreeObserver.isAlive) g.viewTreeObserver.removeOnGlobalLayoutListener(layoutWatch)
                if (current() && g.isAttachedToWindow && hostViews[key] === g && !isLeaving(g)) restoreAfterRebuild(g, key, id, v)
                else {
                    FocusTrace.log { "rebuild restore " + key + " skipped: " + (if (!current()) "superseded or input since" else "widget gone or leaving") }
                    // Recheck 23 group 5 (Claw 463): a reload replaced or removed the focused hosted member of a stack. If the
                    // stack is still there, focus goes to its container instead of wherever the framework moved it.
                    if (current()) stackMemberGone?.invoke(key)
                }
            }
            layoutWatch = android.view.ViewTreeObserver.OnGlobalLayoutListener { go() }
            // Recheck 18: as for the relayout restore, the widget may be laid out again inside Compose with no window layout
            // pass, so the next frame counts as that pass too.
            // Recheck 23 group 5 (Claw 463): a reload that removes the focused member detaches this widget before the next
            // frame, and a detached view drops what is posted on it, so the check never ran. Once detached, run it on the
            // main handler instead; while attached, the order is unchanged.
            g.postOnAnimation {
                if (g.isAttachedToWindow) g.post { go() }
                else android.os.Handler(android.os.Looper.getMainLooper()).post { go() }
            }
            g.viewTreeObserver.addOnGlobalLayoutListener(layoutWatch)
            g.requestLayout()
        }
    }

    /** The focus trace's last seen [UserInput.count] (trace only; never read by focus logic). */
    private var tracedInputs = -1
    /** #511: our own release of a widget's focus is under way (not a relayout to undo). */
    private var releasing = 0
    /**
     * #511 (recheck 15): one restore at a time. Scheduling a restore (after a relayout or a rebuild) supersedes any restore
     * still pending; a restore runs only if it is still the latest and no key or touch came since it was scheduled.
     */
    private var restoreToken = 0
    /**
     * The token of a relayout restore scheduled during the layout pass that is still running, or -1 once that pass is over
     * (Grace #525 should-fix). Size changes delivered in that same pass belong to the relayout the restore is for (the other
     * widgets of the grid are laid out in it too, after focus moved); a size change in any later pass is newer.
     */
    private var samePassToken = -1
    /** Relayout events of hosted widgets: a widget laid out at another size, or the focused control's views rebuilt. */
    private var relayouts = 0
    /** [UserInput.count] and [relayouts] when the last restore settled: no restore may move focus again until either changes. */
    private var settledInputs = -1
    private var settledRelayouts = -1
    /**
     * Recheck 17: the widget and the claimed control of the last relayout or rebuild restore (recheck 18) that landed (on that
     * control, or on the widget's own view). If something that is not the user moves focus off that widget afterwards, with no key, touch or
     * relayout since, the claimed control may be restored again, at most [MAX_RESTORES_AGAIN] times until the next key,
     * touch or relayout, so a target that keeps losing focus is not retried forever.
     */
    private var settledKey: String? = null
    private var settledOld: android.view.View? = null
    private var restoresAgain = 0
    private fun restoreSettled(key: String? = null, old: android.view.View? = null) {
        if (mayRestore()) restoresAgain = 0
        settledInputs = UserInput.count; settledRelayouts = relayouts
        settledKey = key; settledOld = old
    }
    private fun mayRestore(): Boolean = settledInputs != UserInput.count || settledRelayouts != relayouts
    private fun mayRestoreAgain(key: String): Boolean = settledKey == key && restoresAgain < MAX_RESTORES_AGAIN
    /**
     * #512: what this object holds on to, for the banner-cycle test (a fresh process against an aged one): each count must stay
     * flat however many cycles run.
     */
    internal fun heldCountsForTest(): Map<String, Int> = linkedMapOf(
        "focusedStops" to focusedStops.size, "holders" to holders.size, "innerRequesters" to innerReqs.size,
        "dockRequesters" to dockReqs.size, "pages" to pages.size, "hostViews" to hostViews.size,
        "blockedHosts" to blockedHosts.size, "hostSizeWatches" to hostSizeWatches.size,
    )
    /** Counts [relayouts] for each bound widget view; removed when the view is replaced or gone (#512: nothing piles up). */
    private val hostSizeWatches = HashMap<android.view.View, android.view.View.OnLayoutChangeListener>()
    private fun watchHostSize(v: android.view.View?, on: Boolean) {
        if (v == null) return
        if (!on) { hostSizeWatches.remove(v)?.let { v.removeOnLayoutChangeListener(it) }; return }
        if (v in hostSizeWatches) return
        val l = android.view.View.OnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            if (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop) {
                relayouts++
                FocusTrace.log { "relayout " + FocusTrace.name(v) + " " + (oldRight - oldLeft) + "x" + (oldBottom - oldTop) + " -> " + (right - left) + "x" + (bottom - top) + (if (samePassToken == restoreToken) " (same pass as the pending restore)" else "") }
                // Grace #524 should-fix: a newer size-only relayout also supersedes a restore scheduled earlier (a rebuild's
                // restore waits for its layout pass and checks the token), unless it is the very layout pass the pending
                // relayout restore was scheduled in (Grace #525 should-fix: only that pass, not the whole time it is pending).
                if (samePassToken != restoreToken) restoreToken++
            }
        }
        hostSizeWatches[v] = l
        v.addOnLayoutChangeListener(l)
    }
    /**
     * #511: give focus back to [old] (or the control with its id, else the widget's own view) after a relayout moved it away while
     * the views stayed attached. Runs on the widget's next layout pass, or a frame later; nothing happens if the user has pressed
     * a key or touched since, if the widget is leaving, or if focus is already back inside it.
     */
    private fun restoreAfterRelayout(key: String, h: android.view.View, old: android.view.View) {
        val fresh = mayRestore()
        if (!fresh && !mayRestoreAgain(key)) {
            FocusTrace.log { "relayout restore " + key + " for " + FocusTrace.name(old) + " skipped: settled, " + (if (settledKey == key) "run-again used up" else "no run-again for this widget") }
            return
        }
        if (!fresh) restoresAgain++
        FocusTrace.log { "relayout restore " + key + " for " + FocusTrace.name(old) + " scheduled" + (if (fresh) "" else " (run-again " + restoresAgain + ")") }
        val token = ++restoreToken
        samePassToken = token
        // The current layout pass (the looper message running now) ends before anything posted now runs.
        h.post { if (samePassToken == token) samePassToken = -1 }
        val at = UserInput.count
        val id = old.id
        fun stillWanted(): Boolean {
            if (token != restoreToken || UserInput.count != at || hostViews[key] !== h || !h.isAttachedToWindow || isLeaving(h) || holdingNothing()) return false
            val now = rootView?.rootView?.findFocus()
            return !(now != null && now !== h && hostKeyOf(now)?.first == key)
        }
        fun candidate(): android.view.View? =
            old.takeIf { it.isAttachedToWindow && it.isFocusable && it.isShown && hostKeyOf(it)?.first == key }
                ?: (if (id != android.view.View.NO_ID) h.findViewById<android.view.View>(id)?.takeIf { it.isFocusable && it.isAttachedToWindow && it.isShown } else null)
        // After the relayout's next layout pass (and the work it posts), up to a few passes while the control is still hidden
        // or can't take focus yet. Recheck 17: a widget inside Compose is often laid out again without a window layout pass
        // (its requestLayout becomes a Compose remeasure), so the next frame also counts as that pass.
        fun attempt(left: Int) {
            val vto = h.viewTreeObserver
            var ran = false
            lateinit var watch: android.view.ViewTreeObserver.OnGlobalLayoutListener
            fun run() {
                if (ran) return
                ran = true
                if (vto.isAlive) vto.removeOnGlobalLayoutListener(watch)
                if (!stillWanted()) {
                    FocusTrace.log {
                        val now = rootView?.rootView?.findFocus()
                        "relayout restore " + key + " skipped: " + when {
                            token != restoreToken -> "superseded"
                            UserInput.count != at -> "input since (" + UserInput.lastKind + ")"
                            hostViews[key] !== h || !h.isAttachedToWindow -> "widget gone"
                            isLeaving(h) -> "widget leaving"
                            holdingNothing() -> "holding nothing"
                            else -> "focus already in the widget (" + FocusTrace.name(now) + ")"
                        }
                    }
                    return
                }
                val target = candidate()
                if (target == null && left > 0) { attempt(left - 1); h.requestLayout(); return }
                toKeyboardMode()
                // Recheck 17: settled only once focus is on the claimed control, or on the widget's own view.
                val landed = (target != null && runCatching { target.requestFocus() }.getOrDefault(false) && target.hasFocus()) || focusHostItself(h)
                FocusTrace.log { "relayout restore " + key + " ran (" + left + " passes left): " + (if (landed) "landed on " + FocusTrace.name(rootView?.rootView?.findFocus()) else if (target == null) "no control" else "nothing took focus") }
                if (!landed && left > 0) { attempt(left - 1); h.requestLayout(); return }
                restoreToken++
                if (landed) { restoreSettled(key, old); return }
                // Out of passes and neither the claimed control nor the widget's own view took focus: stop here, and leave it
                // unsettled (Archimedes, #527: the restore does nothing and doesn't settle), so the next relayout or rebuild
                // gets a fresh try. No fallback to the grid stop, the page label or another widget: for a bound widget the grid
                // stop enters the view and lands on its first control, a sibling of the held one, never a valid end.
            }
            watch = android.view.ViewTreeObserver.OnGlobalLayoutListener { h.post { run() } }
            vto.addOnGlobalLayoutListener(watch)
            h.postOnAnimation { h.post { run() } }
        }
        attempt(3)
        h.requestLayout()
    }

    /**
     * #511: after a rebuild of the focused control's views, focus goes to the control with its [id] in the new views, else to
     * the widget's own view. Recheck 18: like the relayout restore, it settles only once focus landed on one of those, and
     * records the widget, so focus moved off it afterwards with no key or touch is restored again (bounded). While the new
     * control isn't there yet or nothing can take focus, it tries again on the next frame, up to [left] more times; out of
     * tries, it leaves focus where it is (never on another control of the widget).
     */
    private fun restoreAfterRebuild(h: android.view.View, key: String, id: Int, old: android.view.View, left: Int = 3) {
        val token = ++restoreToken
        val at = UserInput.count
        fun again() {
            h.postOnAnimation { h.post { if (token == restoreToken && UserInput.count == at && h.isAttachedToWindow && hostViews[key] === h && !isLeaving(h)) restoreAfterRebuild(h, key, id, old, left - 1) } }
        }
        val now = rootView?.rootView?.findFocus()
        FocusTrace.log { "rebuild restore " + key + " runs (" + left + " tries left), focus on " + FocusTrace.name(now) }
        // Focus already landed back on a control inside this widget: leave it (it counts as landed only if it is the claimed control).
        if (now != null && now !== h && hostKeyOf(now)?.first == key) {
            if (id != android.view.View.NO_ID && now.id == id) restoreSettled(key, now) else restoreSettled()
            return
        }
        toKeyboardMode()
        val same = if (id != android.view.View.NO_ID) h.findViewById<android.view.View>(id)?.takeIf { it !== old && it.isFocusable && it.isAttachedToWindow && it.isShown } else null
        if (same != null && runCatching { same.requestFocus() }.getOrDefault(false) && same.hasFocus()) {
            FocusTrace.log { "rebuild restore " + key + " landed on " + FocusTrace.name(same) }
            restoreSettled(key, same); return
        }
        if (same == null && id != android.view.View.NO_ID && left > 0) { FocusTrace.log { "rebuild restore " + key + ": no control with the id yet, tries again" }; again(); return }
        if (focusHostItself(h)) { FocusTrace.log { "rebuild restore " + key + " landed on the widget's own view" }; restoreSettled(key, old); return }
        FocusTrace.log { "rebuild restore " + key + ": nothing took focus" + (if (left > 0) ", tries again" else ", gives up unsettled") }
        if (left > 0) { again(); return }
        // Out of tries and neither the control with the id nor the widget's own view took focus: leave it unsettled
        // (Archimedes, #527), so the next relayout or rebuild gets a fresh try; no fallback to the grid stop, the page label
        // or another widget.
    }

    private fun watchHostChild(v: android.view.View?, key: String?) {
        focusedHostChild?.removeOnAttachStateChangeListener(detachWatch)
        focusedHostChild = v; focusedHostKey = key
        v?.addOnAttachStateChangeListener(detachWatch)
    }

    /**
     * #505 (row 195): keyboard focus moved from [old] to [new] (the window's global focus listener). Focus inside a bound hosted
     * widget's views is noted with the widget's own grid stop as its owner, so a banner touch can give it back to the same view,
     * or to that stop if the view is gone.
     */
    fun noteGlobalFocus(old: android.view.View?, new: android.view.View?) {
        fun ownerOf(v: android.view.View?): Pair<String, android.view.View>? {
            if (v == null) return null
            for ((k, h) in hostViews) { var p: android.view.View? = v; while (p != null) { if (p === h) return k to h; p = p.parent as? android.view.View } }
            return null
        }
        val n = ownerOf(new)
        FocusTrace.log {
            val cause = if (UserInput.count != tracedInputs) UserInput.lastKind else "none"
            tracedInputs = UserInput.count
            "focus " + FocusTrace.name(old) + " -> " + FocusTrace.name(new) + " cause=" + cause + (n?.let { " in " + it.first } ?: "")
        }
        if (new != null) focusGained()
        // #511 (widened): focus left a control inside a hosted widget whose views stay attached (a relayout of the widget area,
        // e.g. the snackbar entering or leaving), with no key or touch since it got there: the same control gets it back.
        // The framework's own fallback (a focused view hidden or disabled) reports the old focus as null: use the watched control.
        val prev = old ?: focusedHostChild?.takeIf { !it.isFocused }
        val o = ownerOf(prev)
        if (o != null && prev != null && prev !== o.second && (n == null || n.first != o.first) && prev.isAttachedToWindow &&
            claimed(o.first, prev) && releasing == 0 && !holdingNothing()) restoreAfterRelayout(o.first, o.second, prev)
        // Recheck 17: a restore that landed on the widget's own view (its control was gone): focus moved off that view to another
        // item, with no key or touch since. The claimed control (or the widget's own view again) may be restored.
        val so = settledOld
        if (o != null && prev === o.second && settledKey == o.first && so != null && (n == null || n.first != o.first) &&
            claimed(o.first, so) && releasing == 0 && !holdingNothing()) restoreAfterRelayout(o.first, o.second, so)
        if (n != null) {
            if (new !== n.second) { noteViewFocus(new, entry(n.first)); viewFocused(new!!, n.first); watchHostChild(new, n.first) } else { noteViewFocus(null, null); watchHostChild(null, null); hostItselfFocused(n.first) }
            return
        }
        // Focus moved somewhere else (not into a widget's views): stop watching, unless the watched view just left the tree.
        focusedHostChild?.let { if (it.isAttachedToWindow && !it.hasFocus()) watchHostChild(null, null) }
        if (ownerOf(old) != null) {
            noteViewFocus(null, null)
            // #511: focus left the widget's views. If they were rebuilt, the detach watch on the old view keeps focus in
            // the widget; otherwise the watch ends here so a later removal of that view doesn't pull focus back.
            if (old == null || old.isAttachedToWindow) watchHostChild(null, null)
            focusMaybeLost()
        }
    }

    /** #511 (recheck 15): [v] in widget [key] is the claimed control, and no key or touch came since it was claimed. */
    private fun claimed(key: String, v: android.view.View): Boolean =
        claimInputs == UserInput.count && claimKey == key && (v === claimView || (claimId != android.view.View.NO_ID && v.id == claimId))

    private fun hostItselfFocused(key: String) {
        if (key.startsWith("h:")) { heldHostMember = key; heldHostMemberInputs = UserInput.count }
        reportKeyboardFocus(key)
        lastHeld = HeldFocus(view = hostViews[key], stop = entry(key), ownerKey = key)
        lostHeld = null
    }


    /**
     * #478: take focus off a bound widget's views before the widget is removed. A focused view inside an AndroidView
     * that leaves the tree makes the platform move focus while Compose is detaching nodes, and the next layout pass can
     * then place a node that is no longer attached ("LayoutNode should be attached to an owner"). Cleared here, on the
     * main thread outside composition and layout, focus is restored by the usual focus return once the write lands.
     * True when a view of the widget held focus and it was cleared (the caller may need to put focus back).
     */
    fun releaseHostFocus(key: String): Boolean {
        hostViews[key]?.let { forgetViewsInside(it) }
        val held = hostView(key)?.findFocus() ?: return false
        releasing++
        try { held.clearFocus() } finally { releasing-- }
        hostViews[key]?.let { forgetViewsInside(it) }
        hostFocusReleased?.invoke(key)
        return true
    }

    /**
     * #517: hosted widgets that are leaving this page together (a layout write replaced or moved them). Before any focus is
     * released, each leaving widget's views are blocked from taking focus, so clearing focus in one of them can't hand focus to
     * another one that is leaving too: the framework's own fallback (the first focusable in the window) used to pick the next
     * widget's first control, which then left the tree while focused ("LayoutNode should be attached to an owner"). The block is
     * lifted when that view detaches. When a leaving widget held focus, [leavingFocusReturn] sends it on by the usual rules.
     */
    fun releaseLeavingHosts(keys: Collection<String>) {
        if (keys.isEmpty()) return
        val leaving = keys.mapNotNull { k -> hostView(k)?.let { k to it } }
        leaving.forEach { (_, v) -> blockLeaving(v) }
        var released: String? = null
        leaving.forEach { (k, _) -> if (releaseHostFocus(k) && released == null) released = k }
        released?.let { k -> leavingFocusReturn(FocusReturn(k, neighbours(k).filter { it !in keys }, removed = true)) }
    }
    /** #517: set by the home screen: give focus back by the usual rules after a leaving widget's focus was released. */
    var leavingFocusReturn: (FocusReturn) -> Unit = {}
    /** Recheck 23 group 5 (Claw 463): a rebuild restore found its hosted widget gone or leaving; [key] is its stop key. */
    var stackMemberGone: ((String) -> Unit)? = null
    /** #517: leaving widgets' views whose descendants are blocked from focus, with the value to put back once they detach. */
    private val blockedHosts = HashMap<android.view.View, Int>()
    internal fun isLeaving(v: android.view.View): Boolean = v in blockedHosts
    private fun blockLeaving(v: android.view.View) {
        val g = v as? android.view.ViewGroup ?: return
        if (g in blockedHosts) return
        blockedHosts[g] = g.descendantFocusability
        g.descendantFocusability = android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS
        g.addOnAttachStateChangeListener(object : android.view.View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: android.view.View) {}
            override fun onViewDetachedFromWindow(v: android.view.View) {
                v.removeOnAttachStateChangeListener(this)
                blockedHosts.remove(g)?.let { g.descendantFocusability = it }
            }
        })
        // #512 audit: a widget that was marked leaving but stayed (the write did not land, or it was composed again) must not stay
        // blocked from focus for the rest of the process. Its nodes are long gone by then if it was really leaving.
        g.postDelayed({ if (g.isAttachedToWindow) blockedHosts.remove(g)?.let { g.descendantFocusability = it } }, LEAVING_BLOCK_MS)
    }

    /**
     * #479: the same for every bound widget on screen, before a page turn takes pages out of the tree (a widget's page
     * leaves composition while one of its views holds focus). Cheap: a widget with no focused view is skipped.
     */
    fun releaseAllHostFocus() {
        hostViews.keys.toList().forEach { releaseHostFocus(it) }
    }

    /** The input-focus requester of a stop on any page that is on screen. */
    fun entry(key: String): FocusRequester? = pages.values.firstNotNullOfOrNull { it.entry(key) }
        ?: dockReqs[key]?.takeIf { key in dockKeys }

    /** [key] is a stop of a page that is on screen. */
    fun has(key: String): Boolean = pages.values.any { key in it.keys } || key in dockKeys

    /**
     * Recheck 22 slice 9 (Grace #567 B1): [has], plus the top-bar stops that rotation can restore: the first top-bar button
     * (Apps, [TOP]) and the page label ([PAGE]) while it is a stop.
     */
    fun hasRotationStop(key: String): Boolean = has(key) || key == TOP || key == MORE || (key == PAGE && (labelStop || pageSlot))

    /** The page label, as a focus-return fallback ([PAGE]) and with its semantics id. */
    /** #512: the page label had focus and left composition because it moved (count chip came or went); give it back. */
    var pageLabelRefocus = false
    var pageLabelFocused = false
    private var pageLabelDisposedFocused = false
    private fun pageLabelLeftComposition() {
        if (pageLabelDisposedFocused) { pageLabelDisposedFocused = false; pageLabelRefocus = true }
    }

    fun pageStop(): Modifier = Modifier
        .onFocusChanged { pageLabelDisposedFocused = it.isFocused || (pageLabelDisposedFocused && !anythingFocused()); pageLabelFocused = it.isFocused }
        .then(PageLabelDispose { pageLabelLeftComposition() })
        .focusProperties { next = firstOfPage() ?: FocusRequester.Default; previous = beforePage() }
        .focusRequester(pageLabel).onFocusChanged { noteFocus(pageLabel, it.isFocused) }.semanticsId(holder(PAGE))

    /** The stop Shift+Tab comes back to from the page: the banner's `×` while it is shown (#469), else the last top-bar button. */
    fun beforePage(): FocusRequester = if (bannerShown) bannerDismiss else headLast

    /** Where Tab goes on from the top bar's last button or from the banner: the page label, or the page's first stop. */
    private fun intoPage(): FocusRequester = when {
        labelStop || pageSlot -> pageLabel
        else -> firstOfPage() ?: FocusRequester.Default
    }

    private fun firstOfPage(): FocusRequester? = currentPage()?.let { pages[it]?.first }

    /**
     * #453: where Shift+Tab goes from the page's first stop: the label when it is a stop, else the last top-bar button.
     * When a tappable `{page}` slot is attached, this stays [FocusRequester.Default] so Shift+Tab from the first icon
     * walks the remaining page buttons; that slot's `previous` is [headLast], which takes Shift+Tab on to `⋮`.
     * A title bar with no such slot (date/time only) uses [headLast], same as no title bar.
     */
    fun headBefore(): FocusRequester = when {
        labelStop -> pageLabel
        pageSlot -> FocusRequester.Default
        else -> beforePage()
    }

    /** What [restoreFocus] asks for input focus for: a stop, or the page label. */
    fun inputEntry(key: String): FocusRequester? = entry(key) ?: when (key) { PAGE -> pageLabel; TOP -> top; MORE -> headLast; else -> null }

    /** The stops around [key] on its page, nearest first: those after it, then those before it, going back. */
    fun neighbours(key: String): List<String> {
        // #449: a dock item's neighbours are the other dock items, next first, then previous.
        if (key.startsWith(DOCK)) {
            val i = dockKeys.indexOf(key)
            if (i < 0) return emptyList()
            return dockKeys.drop(i + 1) + dockKeys.take(i).reversed()
        }
        val keys = pages.values.firstOrNull { key in it.keys }?.keys ?: return emptyList()
        val i = keys.indexOf(key)
        return keys.drop(i + 1) + keys.take(i).reversed()
    }

    companion object {
        /** Test hook (#491): where focus was sent after a banner button was used: page, keep, or either marked (not focused). */
        internal var bannerFocusSeen: ((String) -> Unit)? = null

        /** Test hook (#497): the home screen's focus manager, so a test can take focus away from every stop the way the A51's touch does. */
        internal var focusManagerSeen: ((androidx.compose.ui.focus.FocusManager) -> Unit)? = null

        /** Test hook (Grace #516 nit, mutant R01): the home screen's [HomeTab], so a test can swap a widget's host view mid-touch. */
        internal var homeTabSeen: ((HomeTab) -> Unit)? = null

        /** Test hook (#479): the stop key of a widget whose views just had focus cleared by [releaseHostFocus]. */
        internal var hostFocusReleased: ((String) -> Unit)? = null

        /** #443: fallback stops once a page has no stop left: the page label, then its dots (TalkBack only). */
        const val PAGE = "page"
        const val DOTS = "dots"
        /** #455: the last fallback, the top bar's first button (`Apps`), for TalkBack when a page has no label and no dots. */
        const val TOP = "top"
        /** Grace #567 B1b: the last top-bar button (More options, or Done in the edit bar). */
        const val MORE = "more"
        /** Grace #567 B1b: saved in place of a key when keyboard focus is on a stop that has none. */
        const val UNKEYED = "unkeyed"
        /** #449: prefix of a dock item's focus-return key. */
        const val DOCK = "d:"

        /** A key that moves keyboard focus: Tab or an arrow. */
        fun isFocusMove(keyCode: Int): Boolean = keyCode == android.view.KeyEvent.KEYCODE_TAB ||
            keyCode in android.view.KeyEvent.KEYCODE_DPAD_UP..android.view.KeyEvent.KEYCODE_DPAD_RIGHT
    }

    fun register(pageId: String, chain: TabChain) {
        pages[pageId] = chain; chain.note = ::noteFocus; chain.after = { if (hasDock) dockFirst else if (snackShown) snackUndo else top }; chain.before = ::headBefore
    }

    /**
     * The last top-bar stop (`⋮`, or `Done` in the edit bar): Tab goes on to the page label, or the page's first stop.
     * When a tappable `{page}` slot is attached, `next` is [pageLabel]. Leaving it to the tree is right on a phone
     * (the bar is composed after the head) but loops `⋮` into the dock on a rail, where the head is composed after
     * the pager. The remaining page buttons stay on the tree. A title bar with no such slot must not aim at
     * [pageLabel] (it is unattached); Tab goes to [firstOfPage] instead.
     */
    fun headLastStop(): Modifier =
        Modifier.focusProperties { next = if (bannerShown) bannerReview else intoPage() }.focusRequester(headLast)
            .onFocusChanged { noteFocus(headLast, it.isFocused) }

    /** #469: the banner's `Review` button: after the top bar, before `×`. */
    fun bannerReviewStop(): Modifier = Modifier.bannerTouch(this).then(if (bannerBlocksFocus) Modifier.focusProperties { canFocus = false } else Modifier)
        .focusProperties { next = bannerDismiss; previous = headLast }
        .focusRequester(bannerReview).onFocusChanged { noteBannerFocus(review = true, focused = it.isFocused) }

    /** #469: the banner's `×`: after `Review`, before the page. */
    fun bannerDismissStop(): Modifier = Modifier.bannerTouch(this).then(if (bannerBlocksFocus) Modifier.focusProperties { canFocus = false } else Modifier)
        .focusProperties { next = intoPage(); previous = bannerReview }
        .focusRequester(bannerDismiss).onFocusChanged { noteBannerFocus(review = false, focused = it.isFocused) }

    /** #469: `×` took the banner away with focus on it: focus goes to the stop that followed it. */
    fun bannerLeaveTo(): Boolean = runCatching { intoPage().requestFocus(FocusDirection.Next) }.getOrDefault(false)

    /**
     * #491 / #497: one try at sending focus where [BannerFocus] says once a banner button is done. [fallback] lets a failed
     * [BannerFocus.KEEP] (its stop is gone) end on the page, and a failed page end on the top bar's first button: never nothing.
     * Returns the name of where it landed, or null when no request took.
     */
    fun bannerFocusTo(to: BannerFocus, fallback: Boolean = false): String? = when (to) {
        BannerFocus.NONE -> null
        BannerFocus.PAGE -> when {
            bannerLeaveTo() -> "page"
            fallback && runCatching { top.requestFocus() }.getOrDefault(false) -> "page (top)"
            else -> null
        }
        BannerFocus.KEEP -> when {
            bannerKeep() -> "keep"
            fallback && bannerFocusTo(BannerFocus.PAGE, true) != null -> "keep (page)"
            else -> null
        }
    }

    /**
     * #497: [bannerFocusTo] every frame until it takes (the banner's row, the page label's chip row or the kept stop may not be
     * attached a frame after the banner left), allowing the fallbacks for the last two tries. The result goes to the test hook once.
     */
    suspend fun bannerHandOff(to: BannerFocus, persist: Boolean = false) {
        if (to == BannerFocus.NONE) return
        var told = false
        repeat(FOCUS_RESTORE_FRAMES) { i ->
            // The touch put the window in touch mode, where a focusable cannot take focus; the focus being given back is the keyboard's.
            toKeyboardMode()
            val landed = bannerFocusTo(to, fallback = i >= FOCUS_RESTORE_FRAMES - 2)
            if (landed != null && !told) { told = true; bannerFocusSeen?.invoke(landed) }
            // Persist: a window that closes moves focus itself a frame or two later, so go on asking each frame (#491).
            if (landed != null && !persist) return
            androidx.compose.runtime.withFrameNanos { }
        }
        if (!told) bannerFocusSeen?.invoke((if (to == BannerFocus.PAGE) "page" else "keep") + " (not focused)")
    }

    /** #491: [bannerActed] came out [BannerFocus.KEEP]: the stop that had focus when the finger went down gets it back. */
    internal fun keptStop(): FocusRequester? = kept
    /** #497: puts input back in keyboard mode, in which a stop can take focus again (set by the home screen from its input mode manager). */
    var toKeyboardMode: () -> Unit = {}
    fun bannerKeep(): Boolean {
        val h = keptHeld
        if (h != null && rootView != null) {
            // (b) the exact control, if it is still attached and can take focus.
            val v = h.view
            // The hosted widget's own view held focus itself: give it back to the host, not to its first control.
            if (v != null && hostViews[h.ownerKey] === v && v.isAttachedToWindow && focusHostItself(v)) return true
            if (v != null && v.isAttachedToWindow && v.isFocusable && runCatching { v.requestFocus() }.getOrDefault(false) && v.hasFocus()) return true
            if (v == null) {
                // A Compose stop, or a card's inner control through its own FocusRequester.
                if (h.stop?.let { r -> runCatching { r.requestFocus() }.getOrDefault(false) } == true) return true
            }
            // (c) otherwise the nearest grid stop it sat in: the hosted widget's or card's own stop.
            h.ownerKey?.let { k ->
                val host = hostViews[k]
                if (host != null && host.isAttachedToWindow && focusHostItself(host)) return true
                entry(k)?.let { r -> if (runCatching { r.requestFocus() }.getOrDefault(false)) return true }
            }
            // (d) only then the page label.
            return false
        }
        kept?.let { r -> return runCatching { r.requestFocus() }.getOrDefault(false) }
        // #505 (row 195): the exact view first; if it can't take focus any more (rebuilt), its own grid stop. Never another stop.
        val v = keptViewSaved
        if (v != null && v.isAttachedToWindow && runCatching { v.requestFocus() }.getOrDefault(false) && v.hasFocus()) return true
        return keptOwnerSaved?.let { r -> runCatching { r.requestFocus() }.getOrDefault(false) } ?: false
    }
    fun unregister(pageId: String, chain: TabChain) { if (pages[pageId] === chain) pages.remove(pageId) }

    /** For dock item [index] of [count]: the first goes back (Shift+Tab) to the page's last stop, the last wraps to the top bar. */
    fun dockItem(index: Int, count: Int, id: String? = null): Modifier {
        var m: Modifier = Modifier
        if (index == 0) m = m.focusProperties { previous = currentPage()?.let { pages[it]?.last } ?: FocusRequester.Default }.focusRequester(dockFirst)
        if (index == count - 1 && count > 0) m = m.focusProperties { next = afterDock() ?: FocusRequester.Default }.focusRequester(dockLast)
        if (id != null) {
            val key = DOCK + id
            val req = dockReq(key)
            m = m.focusRequester(req).noteFocusAs(req, ::noteFocus).semanticsId(holder(key))
        }
        return m
    }

    /** #448: the snackbar's Undo button. */
    fun snackUndoStop(): Modifier = Modifier.focusRequester(snackUndo).onFocusChanged { noteFocus(snackUndo, it.isFocused) }.focusProperties {
        next = snackDismiss
        previous = if (hasDock) dockLast else currentPage()?.let { pages[it]?.last } ?: FocusRequester.Default
    }

    /** #448: the snackbar's ✕ button, the last stop before the wrap to the top bar. */
    fun snackDismissStop(): Modifier = Modifier.focusRequester(snackDismiss).onFocusChanged { noteFocus(snackDismiss, it.isFocused) }.focusProperties {
        next = top
        previous = snackUndo
    }

    /**
     * #442: the first top-bar button. Tab wraps to it from the end ([dockItem]); Shift+Tab wraps back the same way,
     * to the dock's last item (or the page's last stop when there is no dock).
     */
    fun topStop(): Modifier = Modifier.focusProperties {
        previous = beforeTop()
    }.focusRequester(top).onFocusChanged { noteFocus(top, it.isFocused) }.semanticsId(holder(TOP))
}

/**
 * A grid stop in [chain]: Tab's next and Shift+Tab's previous go to the neighbouring stops. A [card] has its own
 * focusables inside (its stop, then its buttons, in tree order), so only its entry is set here (the stop, where Tab
 * from the previous stop lands and Shift+Tab leaves) and [tabTail] sends Tab on once it has passed the last of them.
 * Apply before the node's own `focusable`/`onKeyEvent`.
 */
internal fun Modifier.tabStop(chain: TabChain?, key: String, card: Boolean = false): Modifier {
    val entry = chain?.entry(key) ?: return this
    return this
        .focusProperties {
            if (!card) next = chain.next(key)
            previous = chain.previous(key)
        }
        .focusRequester(entry)
        .noteFocusAs(entry) { r, f -> chain.note(r, f) }
}

/**
 * #512 (recheck 15 row 272): reports a stop's focus to [note] under [r], the requester it has now. Compose's onFocusChanged only
 * reports a change of focus state, so when a layout write gave the focused stop a new requester (a new [TabChain]) the old one
 * stayed noted as focused for the life of the process. In a long session these piled up, the home screen believed something
 * else had focus, and the page label was not given focus back when the banner returned (focus stayed on Apps). Here a new
 * requester takes over the focus noted for the old one, and a stop that leaves the tree while focused reports that it lost it.
 */
internal fun Modifier.noteFocusAs(r: FocusRequester, note: (FocusRequester, Boolean) -> Unit): Modifier = this.then(NoteFocusElement(r, note))

private class NoteFocusElement(val r: FocusRequester, val note: (FocusRequester, Boolean) -> Unit) : androidx.compose.ui.node.ModifierNodeElement<NoteFocusNode>() {
    override fun create() = NoteFocusNode(r, note)
    // Nothing to retarget when neither the requester nor the callback changed (update also runs for a reused node).
    override fun update(node: NoteFocusNode) { if (node.r !== r || node.note !== note) node.retarget(r, note) }
    override fun equals(other: Any?) = other is NoteFocusElement && other.r === r && other.note === note
    override fun hashCode() = System.identityHashCode(r) * 31 + System.identityHashCode(note)
}

private class NoteFocusNode(var r: FocusRequester, var note: (FocusRequester, Boolean) -> Unit) : Modifier.Node(), androidx.compose.ui.focus.FocusEventModifierNode {
    private var focused = false
    override fun onFocusEvent(focusState: androidx.compose.ui.focus.FocusState) {
        val f = focusState.isFocused
        if (f != focused) { focused = f; note(r, f) }
    }
    fun retarget(nr: FocusRequester, nn: (FocusRequester, Boolean) -> Unit) {
        val old = r; val oldNote = note
        r = nr; note = nn
        // The new requester is noted first, so nothing reads "nothing focused" in between.
        if (focused && nr !== old) { nn(nr, true); oldNote(old, false) }
    }
    override fun onDetach() { if (focused) { focused = false; note(r, false) } }
}

/**
 * #491: tells [tab] a finger went down on a banner button (before the button sees it; nothing is consumed), and when that
 * touch is over. A touch can cost the keyboard its focus; [HomeTab.bannerPressed] remembers where it was.
 */
internal fun Modifier.bannerTouch(tab: HomeTab): Modifier = this.pointerInput(tab) {
    while (true) {
        awaitPointerEventScope {
            awaitFirstDown(requireUnconsumed = false, pass = androidx.compose.ui.input.pointer.PointerEventPass.Initial)
            tab.bannerPressed()
            // Until every finger is up. (waitForUpOrCancellation would stop at the down's own Final pass: the button consumed it.)
            do { val e = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Final) } while (e.changes.any { it.pressed })
        }
        // The click is delivered after that pass, so the state is cleared a frame later (a press dragged off the button never clicks).
        withFrameNanos { }
        tab.bannerPressEnded()
    }
}

/**
 * #497: counts every finger-down on the home screen for [HomeTab.touchStarted], in the Final pass (after every button under it,
 * the banner's included, has seen the event), without consuming anything.
 */
internal fun Modifier.countTouches(tab: HomeTab): Modifier = this.pointerInput(tab) {
    awaitPointerEventScope {
        while (true) {
            val e = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Final)
            e.changes.forEach { c ->
                if (c.pressed && !c.previousPressed) tab.touchStarted()
                else if (!c.pressed && c.previousPressed) tab.touchEnded()
            }
            // A missed up must not leave the finger count stuck: no finger pressed means none is down.
            if (e.changes.none { it.pressed }) tab.touchesAllUp()
        }
    }
}

/** Records the node's semantics id under [key] (#439), to ask TalkBack for focus on it later. */
internal fun Modifier.stopId(tab: HomeTab?, key: String): Modifier = if (tab == null) this else this.semanticsId(tab.holder(key))

/**
 * The end of a card's focus order (a zero-size target, its last child). Compose's Tab visits a card's own stop and its
 * buttons in tree order and would then continue with whatever follows the card in the tree; arriving here instead
 * hands focus to the stop after the card in the chain (or lets the tree continue when the chain ends).
 * #442: when [tabRev] put focus here, the card is being entered backwards, so focus goes on to the card's last focusable.
 */
@Composable
internal fun Modifier.tabTail(chain: TabChain?, key: String): Modifier {
    if (chain?.entry(key) == null) return this
    val manager = androidx.compose.ui.platform.LocalFocusManager.current
    var arrived by remember { mutableStateOf(false) }
    androidx.compose.runtime.DisposableEffect(chain, key) { chain.cardEnds += key; onDispose { chain.cardEnds -= key } }
    LaunchedEffect(arrived) {
        if (!arrived) return@LaunchedEffect
        arrived = false
        if (chain.reversing.remove(key)) { manager.moveFocus(FocusDirection.Previous); return@LaunchedEffect }
        if (!chain.requestAfter(key)) manager.moveFocus(FocusDirection.Next)
    }
    return this.focusRequester(chain.tailOf(key)).onFocusChanged { if (it.isFocused) arrived = true }.focusTarget()
}

/**
 * #442: where Shift+Tab enters a card: a zero-size target (the card's last child, after its tail). It is reached only
 * by [TabChain.previous] of the stop after the card, never by the tree, and hands focus to the tail, which turns back
 * into the card: Shift+Tab visits the card's last focusable first, the forward order in reverse.
 */
@Composable
internal fun Modifier.tabRev(chain: TabChain?, key: String): Modifier {
    if (chain?.entry(key) == null) return this
    var arrived by remember { mutableStateOf(false) }
    LaunchedEffect(arrived) {
        if (!arrived) return@LaunchedEffect
        arrived = false
        chain.reversing += key
        if (runCatching { chain.tailOf(key).requestFocus() }.getOrDefault(false).not()) chain.reversing -= key
    }
    return this.focusRequester(chain.revOf(key)).onFocusChanged { if (it.isFocused) arrived = true }.focusTarget()
}

/**
 * #442: a bound hosted widget's stop. [hostedEntry] goes on the `AndroidView`: Tab from the stop before it lands on
 * the widget's first control and Shift+Tab from the stop after it on its last (Compose passes the direction on to the
 * view). Leaving the view by Tab or Shift+Tab reaches [hostedEdge] ([forward] after it, not forward before it), a
 * zero-size target that sends focus to the stop after or before the widget in the chain; without it Compose would
 * continue in tree order and flip the pager.
 */
internal fun Modifier.hostedEntry(chain: TabChain?, key: String): Modifier {
    val entry = chain?.entry(key) ?: return this
    return this.focusProperties { next = chain.next(key); previous = chain.previous(key) }.focusRequester(entry)
}

@Composable
internal fun Modifier.hostedEdge(chain: TabChain?, key: String, forward: Boolean): Modifier {
    if (chain?.entry(key) == null) return this
    val manager = androidx.compose.ui.platform.LocalFocusManager.current
    var arrived by remember { mutableStateOf(false) }
    LaunchedEffect(arrived) {
        if (!arrived) return@LaunchedEffect
        arrived = false
        val ok = if (forward) chain.requestAfter(key) else chain.requestBefore(key)
        if (!ok) manager.moveFocus(if (forward) FocusDirection.Next else FocusDirection.Previous)
    }
    return this.onFocusChanged { if (it.isFocused) arrived = true }.focusTarget()
}

/**
 * #440: an icon or dock item is keyboard-focusable: a focus ring when focused, Enter / numpad Enter / centre taps
 * ([onTap]) and a held press opens the long-press sheet ([onLong]), as on the cards (#173 L2). [stop] is its place in
 * the Tab order ([tabStop] or [HomeTab.dockItem]). The tile's own touch and TalkBack semantics are unchanged.
 */
@Composable
internal fun Modifier.tileKeys(onTap: () -> Unit, onLong: () -> Unit, stop: Modifier = Modifier): Modifier {
    val focus = remember { MutableInteractionSource() }
    val focused by focus.collectIsFocusedAsState()
    val tap by rememberUpdatedState(onTap)
    val long by rememberUpdatedState(onLong)
    val keys = remember { CenterKey(onTap = { tap() }, onLong = { long() }) }
    return this
        .then(stop)
        .then(if (focused) Modifier.focusRing() else Modifier)
        .onKeyEvent(keys::onKey)
        .focusable(interactionSource = focus)
}

/** #512: reports when the page label's modifier leaves composition (the label moved between rows). */
private data class PageLabelDispose(val onDispose: () -> Unit) : androidx.compose.ui.node.ModifierNodeElement<PageLabelDisposeNode>() {
    override fun create() = PageLabelDisposeNode(onDispose)
    override fun update(node: PageLabelDisposeNode) { node.onDispose = onDispose }
}
private class PageLabelDisposeNode(var onDispose: () -> Unit) : Modifier.Node() {
    override fun onDetach() { onDispose() }
}

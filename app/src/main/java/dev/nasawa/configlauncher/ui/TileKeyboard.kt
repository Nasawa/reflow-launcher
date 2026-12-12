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
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.onKeyEvent

/**
 * #440: keyboard Tab order on home. Compose walks Tab in composition order, which puts every card after every icon.
 * TalkBack's order (#429/#432) is the grid row by row, a card where it sits, then the dock, so each page lays an
 * explicit chain over its stops: [keys] in that order, one [FocusRequester] each. [after] is where Tab goes past the
 * last stop (the dock's first item); the first stop's Previous and the last's Next fall back to the tree otherwise.
 */
internal class TabChain(val keys: List<String>) {
    private val requesters = keys.associateWith { FocusRequester() }
    var after: () -> FocusRequester? = { null }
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
    /** `×` was pressed with keyboard focus on the banner: focus goes on to the page once the banner is gone. */
    var bannerHeldFocus by androidx.compose.runtime.mutableStateOf(false)
    /** Keyboard focus is on one of the banner's buttons right now. */
    fun bannerHasFocus() = reviewFocused || dismissFocused
    /** The banner left the screen (its composable left the composition). */
    fun bannerLeft() { bannerShown = false; reviewFocused = false; dismissFocused = false }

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
    fun setHostView(key: String, v: android.view.View?) { if (v == null) hostViews.remove(key) else hostViews[key] = v }
    fun hostView(key: String): android.view.View? = hostViews[key]?.takeIf { it.isAttachedToWindow }

    /**
     * #478: take focus off a bound widget's views before the widget is removed. A focused view inside an AndroidView
     * that leaves the tree makes the platform move focus while Compose is detaching nodes, and the next layout pass can
     * then place a node that is no longer attached ("LayoutNode should be attached to an owner"). Cleared here, on the
     * main thread outside composition and layout, focus is restored by the usual focus return once the write lands.
     * True when a view of the widget held focus and it was cleared (the caller may need to put focus back).
     */
    fun releaseHostFocus(key: String): Boolean {
        val held = hostView(key)?.findFocus() ?: return false
        held.clearFocus()
        hostFocusReleased?.invoke(key)
        return true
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

    /** The page label, as a focus-return fallback ([PAGE]) and with its semantics id. */
    fun pageStop(): Modifier = Modifier
        .focusProperties { next = firstOfPage() ?: FocusRequester.Default; previous = beforePage() }
        .focusRequester(pageLabel).semanticsId(holder(PAGE))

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
    fun inputEntry(key: String): FocusRequester? = entry(key) ?: when (key) { PAGE -> pageLabel; TOP -> top; else -> null }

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
        /** Test hook (#479): the stop key of a widget whose views just had focus cleared by [releaseHostFocus]. */
        internal var hostFocusReleased: ((String) -> Unit)? = null

        /** #443: fallback stops once a page has no stop left: the page label, then its dots (TalkBack only). */
        const val PAGE = "page"
        const val DOTS = "dots"
        /** #455: the last fallback, the top bar's first button (`Apps`), for TalkBack when a page has no label and no dots. */
        const val TOP = "top"
        /** #449: prefix of a dock item's focus-return key. */
        const val DOCK = "d:"
    }

    fun register(pageId: String, chain: TabChain) {
        pages[pageId] = chain; chain.after = { if (hasDock) dockFirst else if (snackShown) snackUndo else top }; chain.before = ::headBefore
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

    /** #469: the banner's `Review` button: after the top bar, before `×`. */
    fun bannerReviewStop(): Modifier = Modifier.focusProperties { next = bannerDismiss; previous = headLast }
        .focusRequester(bannerReview).onFocusChanged { reviewFocused = it.isFocused }

    /** #469: the banner's `×`: after `Review`, before the page. */
    fun bannerDismissStop(): Modifier = Modifier.focusProperties { next = intoPage(); previous = bannerReview }
        .focusRequester(bannerDismiss).onFocusChanged { dismissFocused = it.isFocused }

    /** #469: `×` took the banner away with focus on it: focus goes to the stop that followed it. */
    fun bannerLeaveTo(): Boolean = runCatching { intoPage().requestFocus(FocusDirection.Next) }.getOrDefault(false)
    fun unregister(pageId: String, chain: TabChain) { if (pages[pageId] === chain) pages.remove(pageId) }

    /** For dock item [index] of [count]: the first goes back (Shift+Tab) to the page's last stop, the last wraps to the top bar. */
    fun dockItem(index: Int, count: Int, id: String? = null): Modifier {
        var m: Modifier = Modifier
        if (index == 0) m = m.focusProperties { previous = currentPage()?.let { pages[it]?.last } ?: FocusRequester.Default }.focusRequester(dockFirst)
        if (index == count - 1 && count > 0) m = m.focusProperties { next = afterDock() ?: FocusRequester.Default }.focusRequester(dockLast)
        if (id != null) {
            val key = DOCK + id
            m = m.focusRequester(dockReq(key)).semanticsId(holder(key))
        }
        return m
    }

    /** #448: the snackbar's Undo button. */
    fun snackUndoStop(): Modifier = Modifier.focusRequester(snackUndo).focusProperties {
        next = snackDismiss
        previous = if (hasDock) dockLast else currentPage()?.let { pages[it]?.last } ?: FocusRequester.Default
    }

    /** #448: the snackbar's ✕ button, the last stop before the wrap to the top bar. */
    fun snackDismissStop(): Modifier = Modifier.focusRequester(snackDismiss).focusProperties {
        next = top
        previous = snackUndo
    }

    /**
     * #442: the first top-bar button. Tab wraps to it from the end ([dockItem]); Shift+Tab wraps back the same way,
     * to the dock's last item (or the page's last stop when there is no dock).
     */
    fun topStop(): Modifier = Modifier.focusProperties {
        previous = beforeTop()
    }.focusRequester(top).semanticsId(holder(TOP))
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

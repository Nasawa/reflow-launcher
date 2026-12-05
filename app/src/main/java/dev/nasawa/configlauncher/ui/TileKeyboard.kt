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
    /** Where Shift+Tab goes before the first stop (the rail's `⋮`, on a rail posture). */
    var before: () -> FocusRequester? = { null }

    fun entry(key: String): FocusRequester? = requesters[key]
    val first: FocusRequester? get() = keys.firstOrNull()?.let(requesters::get)
    val last: FocusRequester? get() = keys.lastOrNull()?.let(requesters::get)
    fun next(key: String): FocusRequester {
        val i = keys.indexOf(key).takeIf { it >= 0 } ?: return FocusRequester.Default
        return keys.getOrNull(i + 1)?.let(requesters::get) ?: after() ?: FocusRequester.Default
    }
    fun previous(key: String): FocusRequester {
        val i = keys.indexOf(key).takeIf { it >= 0 } ?: return FocusRequester.Default
        return keys.getOrNull(i - 1)?.let(requesters::get) ?: before() ?: FocusRequester.Default
    }
}

/** What the dock and the pages share: the dock's first item, and the current page's chain to come back to. */
internal class HomeTab {
    val dockFirst = FocusRequester()
    /** On a rail posture the head (`Apps`, `⋮`) is TalkBack's first stop but composes after the pager. */
    val railMenu = FocusRequester()
    /** The first top-bar button (`Apps`, or the first edit-bar button): where Tab wraps to from the end. */
    val top = FocusRequester()
    var rail = false
    /** The dock has an item to land on; an empty dock leaves Tab to the tree. */
    var hasDock = false
    private val pages = mutableMapOf<String, TabChain>()
    var currentPage: () -> String? = { null }

    private val holders = mutableMapOf<String, SemanticsIdHolder>()
    /** The semantics id of a stop's node (#439), kept across recompositions; cleared when the node detaches. */
    fun holder(key: String): SemanticsIdHolder = holders.getOrPut(key) { SemanticsIdHolder() }

    /** The input-focus requester of a stop on any page that is on screen. */
    fun entry(key: String): FocusRequester? = pages.values.firstNotNullOfOrNull { it.entry(key) }

    /** The stops around [key] on its page, nearest first: those after it, then those before it, going back. */
    fun neighbours(key: String): List<String> {
        val keys = pages.values.firstOrNull { key in it.keys }?.keys ?: return emptyList()
        val i = keys.indexOf(key)
        return keys.drop(i + 1) + keys.take(i).reversed()
    }

    fun register(pageId: String, chain: TabChain) {
        pages[pageId] = chain; chain.after = { if (hasDock) dockFirst else top }; chain.before = { if (rail) railMenu else null }
    }

    /** The rail's last head stop: Tab goes on to the page's first stop. */
    fun railMenuStop(): Modifier =
        Modifier.focusProperties { next = currentPage()?.let { pages[it]?.first } ?: FocusRequester.Default }.focusRequester(railMenu)
    fun unregister(pageId: String, chain: TabChain) { if (pages[pageId] === chain) pages.remove(pageId) }

    /** For dock item [index] of [count]: the first goes back (Shift+Tab) to the page's last stop, the last wraps to the top bar. */
    fun dockItem(index: Int, count: Int): Modifier {
        var m: Modifier = Modifier
        if (index == 0) m = m.focusProperties { previous = currentPage()?.let { pages[it]?.last } ?: FocusRequester.Default }.focusRequester(dockFirst)
        if (index == count - 1 && count > 0) m = m.focusProperties { next = top }
        return m
    }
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
 */
@Composable
internal fun Modifier.tabTail(chain: TabChain?, key: String): Modifier {
    if (chain?.entry(key) == null) return this
    val manager = androidx.compose.ui.platform.LocalFocusManager.current
    var arrived by remember { mutableStateOf(false) }
    LaunchedEffect(arrived) {
        if (!arrived) return@LaunchedEffect
        arrived = false
        val next = chain.next(key)
        if (next === FocusRequester.Default) manager.moveFocus(FocusDirection.Next) else runCatching { next.requestFocus() }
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

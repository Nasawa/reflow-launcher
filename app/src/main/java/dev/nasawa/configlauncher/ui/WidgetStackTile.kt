package dev.nasawa.configlauncher.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.nasawa.configlauncher.R
import dev.nasawa.configlauncher.hosted.HostedWidgets

/** Recheck 21 slice 5: test hook (nullable lambda) that hears each stack switch announcement that was spoken. */
internal var stackSwitchAnnounced: ((String) -> Unit)? = null

/** Recheck 22 slice 8: test hook. When true, parking TalkBack focus on the incoming member fails, so the one fallback announcement is sent. */
internal var stackMemberA11yParkFails: Boolean = false

/** Recheck 22 slice 8: test hook, counts incoming-member park requests so a test can see the retries stop. */
internal var stackMemberParkRequests: (() -> Unit)? = null

/** Recheck 22 slice 8: test tags, so tests can find the stack container and the dots pill, which TalkBack no longer sees. */
internal const val STACK_CONTAINER_TAG = "stack-container"
internal const val STACK_PILL_TAG = "stack-pill"

private val StackPillBg = Color(0x99000000)
private val StackDotActive = Color.White
private val StackDotInactive = Color(0x66FFFFFF)

/**
 * #474 S4 (§7.1, §7.2): bottom-center translucent dark pill with dots; one hit target cycling to next member wrapping.
 * Hidden when [count] <= 1. Non-Tab-focusable so keyboard Tab stays on the stack container and active member controls (§7.4).
 */
@Composable
internal fun StackDotsPill(
    count: Int,
    activeIndex: Int,
    spanH: Int,
    onNext: () -> Unit,
    modifier: Modifier = Modifier,
    /** Recheck 21 slice 5: called on the finger-down (Initial pass), before the touch can drop focus and before the click. */
    onPress: () -> Unit = {},
) {
    val geom = WidgetStackUi.pillGeometry(count, spanH)
    if (!geom.visible) return
    val press by rememberUpdatedState(onPress)
    Box(
        modifier = modifier
            .padding(bottom = geom.bottomOffsetDp.dp)
            .size(geom.hitWidthDp.dp, geom.hitHeightDp.dp)
            .focusProperties { canFocus = false }
            // Recheck 21 slice 5: note where focus is on the finger-down (Initial pass), before the touch can drop it.
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val e = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                        if (e.changes.any { it.pressed && !it.previousPressed }) press()
                    }
                }
            }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onNext,
            )
            .testTag(STACK_PILL_TAG)
            // Recheck 22 slice 8 (Pragma): the pill is hidden from TalkBack; its action is covered by Next / Previous widget.
            .semantics { hideFromAccessibility() },
        contentAlignment = Alignment.BottomCenter,
    ) {
        Row(
            modifier = Modifier
                .height(geom.pillHeightDp.dp)
                .background(StackPillBg, RoundedCornerShape(percent = 50))
                .padding(horizontal = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(geom.dotGapDp.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            repeat(count) { i ->
                val active = i == activeIndex
                val sz = if (active) geom.activeDotDp.dp else geom.inactiveDotDp.dp
                Box(Modifier.size(sz).background(if (active) StackDotActive else StackDotInactive, CircleShape))
            }
        }
    }
}

/**
 * #474 S4 (§6, §7.1–§7.7): stack container composing ONLY the active member, with:
 * - 150 ms crossfade (0 ms when [reducedMotion] is true), outgoing frame non-focusable and invisible to a11y
 * - TalkBack description `%1$s, widget stack, %2$d of %3$d`, `Next widget` / `Previous widget` actions before
 *   `Move to…` / `Remove from home`, and polite `%1$s, %2$d of %3$d` announcement on switch
 * - Keyboard Left/Right (RTL-aware) when focus is on the stack container itself, keeping focus parked on the stack
 * - Dots pill overlaid at bottom center when shown member count > 1
 */
@Composable
internal fun WidgetStackCell(
    stack: WidgetStackUi.StackTile,
    cellWDp: Dp,
    cellHDp: Dp,
    baseXDp: Dp,
    baseYDp: Dp,
    columns: Int,
    reducedMotion: Boolean,
    runtime: dev.nasawa.configlauncher.hosted.WidgetRuntime?,
    cards: CardHost?,
    stops: TabChain?,
    tab: HomeTab?,
    onPage: Boolean,
    onSelect: (stackId: String, memberId: String) -> Unit,
    onStackLong: (WidgetStackUi.StackTile) -> Unit,
    onTileTap: (dev.nasawa.configlauncher.consent.ConsentUi.Tile) -> Unit,
    onHostedTap: (HostedWidgets.Tile) -> (() -> Unit)?,
    onPermissions: (String) -> Unit,
    elementActions: (String, ElementKind) -> List<CustomAccessibilityAction>,
    memberLabel: (String) -> String,
) {
    val p = stack.placement
    val res = LocalResources.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val shownIds = stack.shownMemberIds
    val shownCount = shownIds.size
    val activeLabel = WidgetStackUi.activeLabel(stack.active, stack.id, stringResource(R.string.stack_member_not_installed))

    val containerFocus = remember(stack.id) { FocusRequester() }
    val focusManager = LocalFocusManager.current
    /** Recheck 22 slice 3 (b): the arrow pressed while focus was inside the hosted member's controls, until it is handled. */
    var arrowLeftMember by remember(stack.id) { mutableStateOf<FocusDirection?>(null) }
    /** Grace #560 B1: [UserInput.count] when the arrow set the note. Any later key or touch changes the count, so a note
     * whose count no longer matches belongs to an earlier event and is stale. */
    val arrowLeftMemberInput = remember(stack.id) { intArrayOf(-1) }
    /** Grace #560 k11: bumped on the arrow's key-up so the note is dropped one frame later. */
    var arrowKeyUpSeq by remember(stack.id) { mutableIntStateOf(0) }
    LaunchedEffect(arrowKeyUpSeq) {
        if (arrowKeyUpSeq == 0) return@LaunchedEffect
        androidx.compose.runtime.withFrameNanos { }
        arrowLeftMember = null
    }
    var containerFocused by remember(stack.id) { mutableStateOf(false) }
    var hasFocus by remember(stack.id) { mutableStateOf(false) }
    var parkPending by remember(stack.id) { mutableStateOf(false) }
    val stackKeyEarly = "s:" + stack.id
    val longStack by rememberUpdatedState(onStackLong)
    val latestStack by rememberUpdatedState(stack)
    val menuKeys = remember(stack.id) { CenterKey(onTap = {}, onLong = { LongSource.fromKeyboard { longStack(latestStack) } }) }
    // Recheck 21 slice 5: whether focus was in the stack when the pill was last pressed (a touch can clear focus before the click).
    val focusAtPillPress = remember(stack.id) { booleanArrayOf(false) }
    val announceView = androidx.compose.ui.platform.LocalView.current
    val containerHolder = tab?.holder(stackKeyEarly)
    /** Recheck 22 slice 8: bumped to park TalkBack focus on the incoming member after a TalkBack switch. */
    var a11yParkSeq by remember(stack.id) { mutableIntStateOf(0) }
    /** Recheck 22 slice 8: the incoming member's TalkBack description, which the park looks for and the fallback announces. */
    val pendingMemberDesc = remember(stack.id) { arrayOfNulls<String>(1) }
    // Recheck 21 slice 5: the hosted member's view, to see whether focus (keyboard or TalkBack) is inside it.
    var memberHost by remember(stack.id) { mutableStateOf<android.view.View?>(null) }
    var stackCoords by remember(stack.id) { mutableStateOf<androidx.compose.ui.layout.LayoutCoordinates?>(null) }

    fun insideView(v: android.view.View?, x: android.view.View?): Boolean {
        if (v == null || x == null) return false
        var p: android.view.View? = x
        while (p != null) { if (p === v) return true; p = p.parent as? android.view.View }
        return false
    }

    fun a11yInsideMember(): Boolean {
        val host = memberHost ?: return false
        fun walk(v: android.view.View): Boolean {
            if (v.isAccessibilityFocused) return true
            val g = v as? android.view.ViewGroup ?: return false
            return (0 until g.childCount).any { walk(g.getChildAt(it)) }
        }
        return walk(host)
    }

    /** Recheck 21 slice 5 (§6): keyboard focus is on the stack or inside its active member. TalkBack focus is not meant. */
    fun focusInStack(): Boolean = hasFocus || containerFocused || insideView(memberHost, memberHost?.findFocus())

    /**
     * Recheck 22 slice 3: focus (keyboard or TalkBack) was in the stack, and nothing else has taken it since. A touch puts the
     * window in touch mode, which can clear focus inside a hosted member's views before the pill sees the finger-down, so the
     * pill's finger-down record also counts this.
     */
    val focusWasInStack = remember(stack.id) { booleanArrayOf(false) }
    /** Grace #560 B2: the pill's finger-down put the window in touch mode while focus was not (or no longer) in the stack. */
    var pillDownEnteredTouchMode by remember(stack.id) { mutableStateOf(false) }
    // Grace #560 B2: forget the remembered focus when home stops (background), so it can't outlive the session.
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(lifecycleOwner, stack.id) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e -> if (e == androidx.lifecycle.Lifecycle.Event.ON_STOP) focusWasInStack[0] = false }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }
    fun nothingFocused(): Boolean {
        val root = announceView.rootView ?: announceView
        return root.findFocus() == null &&
            root.accessibilityNodeProvider?.findFocus(android.view.accessibility.AccessibilityNodeInfo.FOCUS_ACCESSIBILITY) == null
    }

    /** Park focus on the stack container before the active member leaves (keyboard, and TalkBack when it was inside). */
    fun parkOnContainer() {
        parkPending = true
        runCatching { containerFocus.requestFocus() }
    }

    /** Grace #553 B1: TalkBack focus is somewhere inside this stack (the container, the member, or a control inside it). */
    fun a11yFocusInStack(): Boolean {
        if (a11yInsideMember()) return true
        val root = announceView
        val focused = root.accessibilityNodeProvider?.findFocus(android.view.accessibility.AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)
            ?: return false
        val b = android.graphics.Rect().also { focused.getBoundsInScreen(it) }
        val loc = IntArray(2).also { root.getLocationOnScreen(it) }
        val stackBounds = containerHolder?.let { h ->
            // The container's own bounds, from its semantics holder when it is laid out.
            runCatching { h.node?.boundsInWindow() }.getOrNull()
        }
        if (stackBounds != null && !stackBounds.isEmpty) {
            val l = stackBounds.left + loc[0]; val t = stackBounds.top + loc[1]
            return b.centerX() >= l && b.centerX() <= l + stackBounds.width && b.centerY() >= t && b.centerY() <= t + stackBounds.height
        }
        // Recheck 21 slice 6 (Grace #553 note 3): no holder (tests without a HomeTab): use this stack's own laid-out bounds,
        // which are locale-independent and specific to this stack (the old fallback matched the English "widget stack").
        val cb = stackCoords?.takeIf { it.isAttached }?.boundsInWindow() ?: return false
        if (cb.isEmpty) return false
        val l = cb.left + loc[0]; val t = cb.top + loc[1]
        return b.centerX() >= l && b.centerX() <= l + cb.width && b.centerY() >= t && b.centerY() <= t + cb.height
    }

    /** Recheck 22 slice 8: TalkBack (touch exploration) is on. */
    fun talkBackOn(): Boolean {
        val am = announceView.context.getSystemService(android.content.Context.ACCESSIBILITY_SERVICE) as? android.view.accessibility.AccessibilityManager
        return am?.isEnabled == true && am.isTouchExplorationEnabled
    }

    fun announce(text: String) {
        @Suppress("DEPRECATION")
        announceView.announceForAccessibility(text)
        stackSwitchAnnounced?.invoke(text)
    }

    fun switchMember(delta: Int, parkFocus: Boolean, fromA11yAction: Boolean = false, fromKeyboard: Boolean = false) {
        val nextId = WidgetStackUi.stepMemberId(shownIds, stack.active.id, delta) ?: return
        if (nextId == stack.active.id) return
        val nextIdx = shownIds.indexOf(nextId).coerceAtLeast(0)
        // #511 focus-parking discipline (§6): before the old member leaves composition, park keyboard focus on the stack
        // container so removing/replacing the active member never drops focus to a neighbouring widget or the page label.
        // Recheck 22 slice 8 (Pragma): TalkBack focus is not parked on the container any more. After a TalkBack switch it
        // goes to the incoming member's own node, whose focus speech is the switch announcement. So a TalkBack switch parks
        // nothing unless keyboard focus is in the stack: asking for keyboard focus here, when nothing on home had it, gave it
        // to the whole Compose view, and TalkBack followed it to the first grid item (437/438).
        val a11y = fromA11yAction || a11yFocusInStack()
        if (parkFocus || focusInStack()) parkOnContainer()
        (stack.active as? WidgetStackUi.ActiveMember.Hosted)?.let { h ->
            if (insideView(memberHost, memberHost?.findFocus())) tab?.releaseHostFocus("h:" + h.tile.id)
        }
        // Recheck 23 group 3 (Claw 437/438, 442/467): the description names the incoming member without a size cue. The
        // cue, if that member has one, is part of the member's own node text, which its focus speech reads. Taking the cue
        // from the outgoing member made the park look for a label the incoming member does not have (or miss its cue), so
        // the park counted as failed and the fallback spoke the position a second time, with the wrong cue.
        val memberDesc = res.getString(R.string.stack_a11y, memberLabel(nextId), nextIdx + 1, shownCount)
        if (fromKeyboard) {
            // Keyboard Left/Right on the container: focus stays on the container, and TalkBack users hear the position once.
            if (talkBackOn()) announce(memberDesc)
        } else if (a11y) {
            pendingMemberDesc[0] = memberDesc
            a11yParkSeq++
        }
        onSelect(stack.id, nextId)
    }

    LaunchedEffect(stack.active.id, parkPending) {
        if (parkPending) {
            runCatching { containerFocus.requestFocus() }
            parkPending = false
        }
    }

    fun a11yFocusLabel(): String? {
        val focused = announceView.accessibilityNodeProvider?.findFocus(android.view.accessibility.AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)
        val composeLabel = focused?.let { (it.contentDescription ?: it.text)?.toString() }
        if (composeLabel != null) return composeLabel
        val host = memberHost ?: return null
        fun walk(v: android.view.View): android.view.View? {
            if (v.isAccessibilityFocused) return v
            val g = v as? android.view.ViewGroup ?: return null
            for (i in 0 until g.childCount) walk(g.getChildAt(i))?.let { return it }
            return null
        }
        val hit = walk(host) ?: return null
        return (hit.createAccessibilityNodeInfo().contentDescription ?: hit.contentDescription)?.toString()
    }

    /** Grace #561: accessibility focus is unset, or is on this stack (its active member). */
    fun a11yFocusUnsetOrOnStack(): Boolean {
        if (a11yInsideMember()) return true
        val focused = announceView.accessibilityNodeProvider?.findFocus(android.view.accessibility.AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)
        // Unset: nothing in the Compose tree has accessibility focus, and nothing inside this member's views does.
        if (focused == null) {
            if (a11yFocusLabel() != null) return false
            // A hosted widget carries accessibility focus on its own view, which the Compose provider does not report.
            // If such a view outside this stack has it, focus is not unset.
            fun anyFocused(v: android.view.View): Boolean {
                if (v.isAccessibilityFocused && !insideView(memberHost, v)) return true
                val g = v as? android.view.ViewGroup ?: return false
                return (0 until g.childCount).any { anyFocused(g.getChildAt(it)) }
            }
            return !anyFocused(announceView.rootView)
        }
        // Grace #562 N6: scope on this stack by bounds, not by a label that any stack's member contains.
        return a11yFocusInStack()
    }

    fun memberHasA11yFocus(want: String): Boolean {
        val host = memberHost
        if (host != null && host.isAttachedToWindow && host.isAccessibilityFocused) return true
        if (a11yInsideMember()) return true
        val label = a11yFocusLabel() ?: return false
        return label == want || (label.startsWith(want) && label.contains("widget stack", ignoreCase = true))
    }

    /** Park TalkBack focus on the incoming member's own node: its hosted view, or its Compose node inside this stack. */
    fun requestMemberA11yFocus(want: String): Boolean {
        stackMemberParkRequests?.invoke()
        if (stackMemberA11yParkFails) return false
        val host = memberHost
        if (host != null && host.isAttachedToWindow) {
            val d = (host.createAccessibilityNodeInfo().contentDescription ?: host.contentDescription)?.toString()
            if (d != null && d.startsWith(want.substringBefore(", widget stack"))) {
                return host.performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
            }
        }
        // Card, consent tile or placeholder member: its node is Compose. Find the node with the incoming description.
        val view = announceView
        val provider = view.accessibilityNodeProvider ?: return false
        val owner = (view as? androidx.compose.ui.node.RootForTest)?.semanticsOwner ?: return false
        val loc = IntArray(2).also { view.getLocationOnScreen(it) }
        val cb = stackCoords?.takeIf { it.isAttached }?.boundsInWindow()
        fun inStack(n: androidx.compose.ui.semantics.SemanticsNode): Boolean {
            if (cb == null || cb.isEmpty) return true
            val b = n.boundsInWindow
            val cx = b.center.x + loc[0]; val cy = b.center.y + loc[1]
            val l = cb.left + loc[0]; val t = cb.top + loc[1]
            return cx >= l - 1f && cx <= l + cb.width + 1f && cy >= t - 1f && cy <= t + cb.height + 1f
        }
        var hit: androidx.compose.ui.semantics.SemanticsNode? = null
        fun walk(n: androidx.compose.ui.semantics.SemanticsNode) {
            if (hit != null) return
            val d = n.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.ContentDescription)?.joinToString(" ").orEmpty()
            if (d.isNotEmpty() && (d == want || d.startsWith("$want,")) && inStack(n)) { hit = n; return }
            n.children.forEach { walk(it) }
        }
        walk(owner.unmergedRootSemanticsNode)
        val h = hit ?: return false
        return provider.performAction(h.id, android.view.accessibility.AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
    }

    // Recheck 22 slice 8 (Pragma): after Next widget / Previous widget, park TalkBack focus on the incoming member's own
    // node. Its focus speech is the switch announcement, so nothing else is spoken. Retry over a few frames while the
    // crossfade swaps members. If it still cannot take focus, leave focus where it is and send one polite announcement
    // with the same string, and only while accessibility focus is still unset or still on this stack.
    LaunchedEffect(a11yParkSeq) {
        if (a11yParkSeq == 0) return@LaunchedEffect
        val want = pendingMemberDesc[0] ?: return@LaunchedEffect
        var landed = false
        for (attempt in 0 until 6) {
            androidx.compose.runtime.withFrameNanos { }
            if (requestMemberA11yFocus(want)) {
                androidx.compose.runtime.withFrameNanos { }
                if (memberHasA11yFocus(want)) { landed = true; break }
            }
        }
        // The outgoing member leaving after the crossfade can clear accessibility focus set before it left. Wait past the
        // crossfade, then park again if the incoming member lost it and nothing else took it.
        kotlinx.coroutines.delay(250)
        if (!memberHasA11yFocus(want) && a11yFocusUnsetOrOnStack()) {
            for (attempt in 0 until 4) {
                requestMemberA11yFocus(want)
                androidx.compose.runtime.withFrameNanos { }
                if (memberHasA11yFocus(want)) { landed = true; break }
            }
        }
        // N1 (Grace #567): once the incoming member took TalkBack focus, the switch was spoken by that focus. A later loss
        // within the crossfade window must not add the fallback announcement, so never both.
        if (!landed && !memberHasA11yFocus(want)) {
            // Fallback: leave focus where it is and say the position once, only while focus is unset or still on this stack.
            if (a11yFocusUnsetOrOnStack()) announce(want)
        }
        pendingMemberDesc[0] = null
    }

    val nextActionLabel = stringResource(R.string.stack_action_next)
    val prevActionLabel = stringResource(R.string.stack_action_prev)
    val activeKind = when (stack.active) {
        is WidgetStackUi.ActiveMember.Hosted -> ElementKind.APP_WIDGET
        is WidgetStackUi.ActiveMember.LiveCard -> ElementKind.LIVE_CARD
        is WidgetStackUi.ActiveMember.ConsentPlaceholder -> ElementKind.CONSENT_TILE
    }
    val stackActions = buildList {
        if (shownCount > 1) {
            add(CustomAccessibilityAction(nextActionLabel) { switchMember(+1, parkFocus = false, fromA11yAction = true); true })
            add(CustomAccessibilityAction(prevActionLabel) { switchMember(-1, parkFocus = false, fromA11yAction = true); true })
        }
        addAll(elementActions(stack.id, activeKind))
    }

    val baseDesc = stringResource(R.string.stack_a11y, activeLabel, stack.shownIndex + 1, shownCount)
    val sizeCueA11y = if ((stack.active as? WidgetStackUi.ActiveMember.Hosted)?.tile?.range != null) {
        stringResource(R.string.hosted_size_cue_a11y)
    } else null
    val stackDesc = if (sizeCueA11y != null) "$baseDesc$sizeCueA11y" else baseDesc

    val slotW = cellWDp * p.w
    val slotH = cellHDp * p.h
    val stackKey = stackKeyEarly

    Box(
        modifier = Modifier
            .offset(baseXDp + cellWDp * p.x, baseYDp + cellHDp * p.y)
            .size(slotW, slotH)
            .onGloballyPositioned { stackCoords = it }
            .focusRequester(containerFocus)
            .onFocusChanged {
                containerFocused = it.isFocused
                hasFocus = it.hasFocus
                // Recheck 22 slice 3: remember that focus was in the stack until something else takes it.
                if (it.hasFocus) focusWasInStack[0] = true
                else if (!nothingFocused()) focusWasInStack[0] = false
                // Recheck 22 slice 3 (b): an arrow that left a hosted member's controls landed on the container. The container
                // is a Tab stop, not an arrow stop, so carry focus on in the same direction, as from a plain widget.
                val dir = arrowLeftMember
                // Grace #560 B1: only for the arrow key event that set the note. The focus hand-off to the container comes after
                // that key's up, but before any later input, so the input count still matches. A later Tab onto the container
                // (after focus left the stack some other way) has a newer count and lands on the container.
                if (it.isFocused && dir != null && arrowLeftMemberInput[0] == UserInput.count) {
                    arrowLeftMember = null
                    focusManager.moveFocus(dir)
                } else if (it.isFocused) arrowLeftMember = null
            }
            // Recheck 22 slice 3 (b): note an arrow key pressed while focus is inside the hosted member's own controls.
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyDown) {
                    val dir = when (ev.key) {
                        Key.DirectionLeft -> FocusDirection.Left
                        Key.DirectionRight -> FocusDirection.Right
                        Key.DirectionUp -> FocusDirection.Up
                        Key.DirectionDown -> FocusDirection.Down
                        else -> null
                    }
                    val f = memberHost?.findFocus()
                    arrowLeftMember = if (dir != null && f != null && f !== memberHost && insideView(memberHost, f)) dir else null
                    arrowLeftMemberInput[0] = UserInput.count
                } else if (ev.type == KeyEventType.KeyUp && arrowLeftMember != null) {
                    arrowKeyUpSeq++
                }
                false
            }
            .onKeyEvent { ev ->
                if (!containerFocused) return@onKeyEvent false
                // Recheck 21 slice 5 (§7.5): Menu, and a held Enter / centre, on the stack container open the stack sheet,
                // as on every other home item (CenterKey). Shift+F10 is left alone. A short Enter does nothing.
                if (menuKeys.onKey(ev)) return@onKeyEvent true
                if (ev.type != KeyEventType.KeyDown || shownCount <= 1) return@onKeyEvent false
                when (ev.key) {
                    Key.DirectionLeft -> { switchMember(WidgetStackUi.keyStepDelta(isLeft = true, rtl = rtl), parkFocus = true, fromKeyboard = true); true }
                    Key.DirectionRight -> { switchMember(WidgetStackUi.keyStepDelta(isLeft = false, rtl = rtl), parkFocus = true, fromKeyboard = true); true }
                    else -> false
                }
            }
            .tabStop(stops, stackKey)
            .stopId(tab, stackKey)
            .focusable()
            // Recheck 23 group 7 (Claw A): the container is a keyboard stop, so it shows the focus ring while it has focus.
            // Grace #569 B2: only in keyboard mode, as for the live card, so touch mode shows no ring.
            .testTag(STACK_CONTAINER_TAG)
            .semantics {
                isTraversalGroup = true
                traversalIndex = gridTraversalIndex(p.x, p.y, columns)
                // Recheck 22 slice 8 (Pragma): the container stays a keyboard Tab stop with its focus ring, but TalkBack
                // skips it: no label and no TalkBack stop. Only the active member says "<member>, widget stack, n of m".
                // (hideFromAccessibility() is not used here: on a parent it would hide the member's node too.)
            },
    ) {
        // §7.7: 150 ms crossfade (0 ms when reduced motion is on). Read currentActiveId via State so Crossfade's
        // cached outgoing frame recomposes immediately with canFocus = false and hideFromAccessibility().
        val currentActiveId = rememberUpdatedState(stack.active.id)
        Crossfade(
            targetState = stack.active,
            animationSpec = tween(WidgetStackUi.crossfadeMs(reducedMotion)),
            label = "widget-stack-${stack.id}",
            modifier = Modifier.fillMaxSize(),
        ) { target ->
            val isCurrent = target.id == currentActiveId.value
            // Recheck 21 slice 5: each frame describes its own member (the outgoing one keeps its label during the crossfade).
            val frameDesc = if (isCurrent) stackDesc else {
                val idx = shownIds.indexOf(target.id).coerceAtLeast(0)
                val cue = if ((target as? WidgetStackUi.ActiveMember.Hosted)?.tile?.range != null) sizeCueA11y else null
                stringResource(R.string.stack_a11y, WidgetStackUi.activeLabel(target, stack.id, stringResource(R.string.stack_member_not_installed)), idx + 1, shownCount) + (cue ?: "")
            }
            val frameMod = if (isCurrent) Modifier.fillMaxSize()
            else Modifier.fillMaxSize().focusProperties { canFocus = false }.semantics { hideFromAccessibility() }
            Box(frameMod, contentAlignment = Alignment.Center) {
                when (target) {
                    is WidgetStackUi.ActiveMember.Hosted -> {
                        val t = target.tile
                        key(t.id) {
                            val bound = t.state == HostedWidgets.State.BOUND && t.appWidgetId != null && runtime != null
                            val hostKey = "h:" + t.id
                            if (!bound && isCurrent) stops?.setCanFocus(hostKey, true)
                            val (provMinW, provMinH) = runtime?.providerMinDp(t.pkg, t.cls) ?: (0f to 0f)
                            val (hostW, hostH) = HomeGeometry.widgetHostSizeDp(p.w, p.h, cellWDp.value, cellHDp.value, provMinW, provMinH)
                            HostedWidgetCell(
                                t, runtime, hostW, hostH,
                                onLong = { onStackLong(stack) },
                                onTap = onHostedTap(t),
                                modifier = Modifier.size(hostW.dp, hostH.dp),
                                actions = stackActions,
                                stackA11y = frameDesc,
                                entry = if (isCurrent) Modifier.hostedEntry(stops, hostKey) else Modifier,
                                before = if (isCurrent) Modifier.hostedEdge(stops, hostKey, forward = false) else Modifier,
                                after = if (isCurrent) Modifier.hostedEdge(stops, hostKey, forward = true) else Modifier,
                                onTabFocusable = { if (isCurrent) stops?.setCanFocus(hostKey, it) },
                                onPage = onPage && isCurrent,
                                onHostView = { v -> if (isCurrent) {
                                    tab?.setHostView(hostKey, v)
                                    memberHost = v
                                } },
                            )
                        }
                    }
                    is WidgetStackUi.ActiveMember.ConsentPlaceholder -> {
                        val t = target.tile
                        val (hostW, hostH) = HomeGeometry.consentTileSizeDp(p.w, p.h, cellWDp.value, cellHDp.value)
                        ConsentTile(
                            t, onReview = { onTileTap(t) },
                            modifier = Modifier.size(hostW.dp, hostH.dp),
                            onLongPress = { onStackLong(stack) },
                            actions = stackActions,
                            stackA11y = frameDesc,
                        )
                    }
                    is WidgetStackUi.ActiveMember.LiveCard -> {
                        val l = target.live
                        val (hostW, hostH) = HomeGeometry.widgetHostSizeDp(p.w, p.h, cellWDp.value, cellHDp.value)
                        val view = cards?.view(l.id)
                        if (cards != null && view != null) {
                            CardTile(
                                view, minOf(cellWDp.value, cellHDp.value),
                                focusTrack = if (isCurrent) tab?.let { it to ("l:" + l.id) } else null,
                                modifier = Modifier.size(hostW.dp, hostH.dp),
                                tabStop = Modifier,
                                tabTail = Modifier,
                                tabRev = Modifier,
                                pictures = cards.pictures,
                                onLongPress = { onStackLong(stack) },
                                onPermissions = { onPermissions(l.id) },
                                onReload = { cards.reload(l.id) },
                                onTap = { t, path -> cards.tap(l.id, t, path) },
                                appIcon = cards::appIcon,
                                actions = stackActions,
                                stackA11y = frameDesc,
                            )
                        } else LiveCardTarget(
                            l, onLongPress = { onStackLong(stack) }, onPermissions = { onPermissions(l.id) },
                            modifier = Modifier.size(hostW.dp, hostH.dp),
                            actions = stackActions,
                            stackA11y = frameDesc,
                        )
                    }
                }
            }
        }

        // §7.1 / §7.2: dots pill overlaid at bottom center when shownCount > 1.
        StackDotsPill(
            count = shownCount,
            activeIndex = stack.shownIndex,
            spanH = p.h,
            onPress = {
                // Grace #560 B2: remembered focus counts only when this finger-down is the one that put the window in touch
                // mode (it clears focus inside a hosted member before the pill sees the down). An earlier touch session's
                // memory is stale: a later finger tap must not pull focus in or leave touch mode.
                val thisDownEnteredTouchMode = tab?.touchModeEnteredByThisDown() ?: !announceView.isInTouchMode
                pillDownEnteredTouchMode = thisDownEnteredTouchMode && !focusInStack()
                focusAtPillPress[0] = focusInStack() || (focusWasInStack[0] && nothingFocused() && thisDownEnteredTouchMode)
                if (insideView(memberHost, memberHost?.findFocus())) focusAtPillPress[0] = true
            },
            onNext = {
                val park = hasFocus || focusAtPillPress[0]
                // Recheck 22 slice 3 (a): the tap put the window in touch mode, where the container's focus request is refused
                // and focus is lost (the next Tab then starts from the first stop). Leave touch mode first, as the banner and
                // widget focus restores do (#497), so parking on the container holds.
                // Grace #560 B2: only when this tap is the one that entered touch mode and focus had been inside the member.
                // If focus is on the container in touch mode already, park as before without leaving touch mode.
                val enteredDuringPress = pillDownEnteredTouchMode || (tab?.touchModeEnteredByThisDown() ?: false)
                if (park && enteredDuringPress && announceView.isInTouchMode) tab?.toKeyboardMode?.invoke()
                pillDownEnteredTouchMode = false
                switchMember(+1, parkFocus = park)
            },
            modifier = Modifier.align(Alignment.BottomCenter),
        )
            // Recheck 24 group 4 (J): in landscape the slot is wider than the stack's drawn tile, so the ring is drawn on a
        // centered box of the active member's drawn size, not on the whole slot.
        if (containerFocused && androidx.compose.ui.platform.LocalInputModeManager.current.inputMode == androidx.compose.ui.input.InputMode.Keyboard && UserInput.lastReal != "touch") {
            val (ringW, ringH) = when (val a = stack.active) {
                is WidgetStackUi.ActiveMember.Hosted -> {
                    val (mw, mh) = runtime?.providerMinDp(a.tile.pkg, a.tile.cls) ?: (0f to 0f)
                    HomeGeometry.widgetHostSizeDp(p.w, p.h, cellWDp.value, cellHDp.value, mw, mh)
                }
                is WidgetStackUi.ActiveMember.ConsentPlaceholder -> HomeGeometry.consentTileSizeDp(p.w, p.h, cellWDp.value, cellHDp.value)
                is WidgetStackUi.ActiveMember.LiveCard -> HomeGeometry.widgetHostSizeDp(p.w, p.h, cellWDp.value, cellHDp.value)
            }
            Box(Modifier.align(Alignment.Center).size(ringW.dp, ringH.dp).focusRing())
        }
    }
}

/**
 * #474 S4 (§7.5): long-press sheet for a `widgetStack`.
 * Header: active member title (or stack id). Subtitle: `Widget stack · %1$d of %2$d · from launcher.json`.
 * Active member actions first, then stack-level actions below. `Remove "…" from stack` is absent at 1 member.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WidgetStackSheet(
    stack: WidgetStackUi.StackTile,
    activeLabel: String,
    actions: List<WidgetStackUi.StackSheetAction>,
    onAction: (WidgetStackUi.StackSheetAction) -> Unit,
    onDismiss: () -> Unit,
) {
    MenuOpenHaptic()
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismiss, sheetState = sheet, modifier = Modifier.ignoreHeldEnter()) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
            Text(activeLabel, style = MaterialTheme.typography.titleMedium)
            Text(
                stringResource(R.string.stack_sheet_subtitle, stack.shownIndex + 1, stack.shownMemberIds.size),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if ((stack.active as? WidgetStackUi.ActiveMember.Hosted)?.tile?.range != null) {
                Text(
                    stringResource(R.string.hosted_size_cue_sheet),
                    style = MaterialTheme.typography.bodySmall,
                    color = SizeCueAmber,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            Spacer(Modifier.height(12.dp))
            actions.forEach { action ->
                val label = when (action) {
                    WidgetStackUi.StackSheetAction.REVIEW -> stringResource(R.string.widget_action_review)
                    WidgetStackUi.StackSheetAction.PERMISSIONS -> stringResource(R.string.widget_action_permissions)
                    WidgetStackUi.StackSheetAction.RELOAD -> stringResource(R.string.widget_action_reload)
                    WidgetStackUi.StackSheetAction.RETRY -> stringResource(R.string.hosted_retry)
                    WidgetStackUi.StackSheetAction.RECONFIGURE -> stringResource(R.string.hosted_reconfigure)
                    WidgetStackUi.StackSheetAction.APP_INFO -> stringResource(R.string.action_app_info)
                    WidgetStackUi.StackSheetAction.NEXT_WIDGET -> stringResource(R.string.stack_action_next)
                    WidgetStackUi.StackSheetAction.PREV_WIDGET -> stringResource(R.string.stack_action_prev)
                    WidgetStackUi.StackSheetAction.REMOVE_MEMBER -> stringResource(R.string.stack_action_remove_member, activeLabel)
                    WidgetStackUi.StackSheetAction.EDIT_LAYOUT -> stringResource(R.string.action_edit_layout)
                    WidgetStackUi.StackSheetAction.RESIZE -> stringResource(R.string.menu_resize)
                    WidgetStackUi.StackSheetAction.MOVE_TO -> stringResource(R.string.a11y_move_to)
                    WidgetStackUi.StackSheetAction.REMOVE_STACK -> stringResource(R.string.stack_action_remove_stack)
                }
                TextButton(onClick = { onAction(action) }, modifier = Modifier.fillMaxWidth()) {
                    Text(label, modifier = Modifier.fillMaxWidth())
                }
            }
        }
    }
}

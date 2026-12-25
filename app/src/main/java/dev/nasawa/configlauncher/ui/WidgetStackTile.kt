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

/** Recheck 22 slice 4: test hook. When true, parking TalkBack focus on the container swipe stop fails, so the member fallback runs. */
internal var stackContainerA11yParkFails: Boolean = false

/** Recheck 22 slice 5: test hook, counts container swipe-stop park requests so a test can see the retries stop. */
internal var stackSwipeStopParkRequests: (() -> Unit)? = null

/** Recheck 22 slice 5: test hook. When true, the swipe stop is reported as not landed, so the park retries and the member fallback run. */
internal var stackSwipeStopLandedFails: Boolean = false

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
    val pillDesc = stringResource(R.string.stack_pill_a11y, activeIndex + 1, count)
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
            .semantics { contentDescription = pillDesc },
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
    val activeLabel = WidgetStackUi.activeLabel(stack.active, stack.id)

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
    /** Recheck 22 slice 4: the container's TalkBack swipe stop, a leaf node so it is in TalkBack's linear order. */
    val containerDesc = stringResource(R.string.stack_container_a11y, stack.shownIndex + 1, shownCount)
    val swipeStopHolder = remember(stack.id) { SemanticsIdHolder() }
    var a11yParkSeq by remember(stack.id) { mutableIntStateOf(0) }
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

    /** Recheck 21 slice 5 (§6): keyboard or TalkBack focus is on the stack or inside its active member. */
    fun focusInStack(): Boolean = hasFocus || containerFocused ||
        insideView(memberHost, memberHost?.findFocus()) || a11yInsideMember()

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
    fun parkOnContainer(a11y: Boolean) {
        parkPending = true
        runCatching { containerFocus.requestFocus() }
        if (a11y) a11yParkSeq++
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

    fun switchMember(delta: Int, parkFocus: Boolean, fromA11yAction: Boolean = false) {
        val nextId = WidgetStackUi.stepMemberId(shownIds, stack.active.id, delta) ?: return
        if (nextId == stack.active.id) return
        val nextIdx = shownIds.indexOf(nextId).coerceAtLeast(0)
        // #511 focus-parking discipline (§6): before the old member leaves composition, park focus on the stack container
        // so removing/replacing the active member never drops focus to a neighbouring widget or the page label.
        // Recheck 21 slice 5: focus inside a hosted member's own views (keyboard or TalkBack) counts too, and it is parked
        // on the container BEFORE the member is released, so the release never hands focus to a neighbour or folder label.
        // Grace #553 B1: a TalkBack action always parks TalkBack focus, for every member type; otherwise park it when
        // TalkBack focus is inside the stack (a card member's node is Compose, not a hosted View).
        val a11y = fromA11yAction || a11yFocusInStack()
        if (parkFocus || focusInStack() || a11y) parkOnContainer(a11y)
        (stack.active as? WidgetStackUi.ActiveMember.Hosted)?.let { h ->
            if (insideView(memberHost, memberHost?.findFocus())) tab?.releaseHostFocus("h:" + h.tile.id)
        }
        // Recheck 21 slice 5 (§7.3): the polite switch announcement is spoken through the host view. The old zero-size
        // live region node never changed its content in a way TalkBack spoke on a device.
        val said = res.getString(R.string.stack_switched_a11y, memberLabel(nextId), nextIdx + 1, shownCount)
        @Suppress("DEPRECATION")
        announceView.announceForAccessibility(said)
        stackSwitchAnnounced?.invoke(said)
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

    /** Grace #561: accessibility focus is unset, or is on this stack (its swipe stop, container, or active member). */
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

    fun swipeStopHasA11yFocus(): Boolean {
        if (stackSwipeStopLandedFails) return false
        if (a11yFocusLabel() != containerDesc) return false
        val focused = announceView.accessibilityNodeProvider?.findFocus(android.view.accessibility.AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)
            ?: return false
        val b = android.graphics.Rect().also { focused.getBoundsInScreen(it) }
        val want = swipeStopHolder.node?.boundsInWindow() ?: return false
        // The parent container has the same label but fills the stack. The swipe stop is the small leaf.
        return b.width() <= want.width + 2f && b.height() <= want.height + 2f
    }

    fun memberHasA11yFocus(): Boolean {
        if (a11yInsideMember()) return true
        val label = a11yFocusLabel() ?: return false
        return label.contains("widget stack", ignoreCase = true) && label != containerDesc
    }

    fun requestSwipeStopFocus(): Boolean {
        stackSwipeStopParkRequests?.invoke()
        if (stackContainerA11yParkFails) return false
        return runCatching { requestAccessibilityFocus(swipeStopHolder) }.getOrDefault(false)
    }

    fun requestMemberA11yFocus(): Boolean {
        val host = memberHost
        if (host != null && host.isAttachedToWindow) {
            return host.performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
        }
        // Card member: its node is Compose. Find the labelled member inside this stack and focus it.
        val view = announceView
        val provider = view.accessibilityNodeProvider ?: return false
        val owner = (view as? androidx.compose.ui.node.RootForTest)?.semanticsOwner ?: return false
        fun walk(n: androidx.compose.ui.semantics.SemanticsNode): androidx.compose.ui.semantics.SemanticsNode? {
            val d = n.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.ContentDescription)?.joinToString(" ").orEmpty()
            if (d.contains("widget stack", ignoreCase = true) && d != containerDesc && !d.startsWith("Next widget")) return n
            n.children.forEach { walk(it)?.let { hit -> return hit } }
            return null
        }
        val hit = walk(owner.unmergedRootSemanticsNode) ?: return false
        return provider.performAction(hit.id, android.view.accessibility.AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
    }

    // Recheck 22 slice 4: the first Next widget after start can fail to park TalkBack focus on the container, and focus
    // then falls to the top-left folder. Retry the container swipe stop over a few frames, checking that it landed.
    // If it still has not, park on the active member. Never leave focus to fall to the top of home.
    LaunchedEffect(a11yParkSeq) {
        if (a11yParkSeq == 0) return@LaunchedEffect
        var landed = false
        // Grace #561 P9: return@repeat only ends the current pass, so stop the retries with a real break once the
        // leaf has landed.
        for (attempt in 0 until 4) {
            androidx.compose.runtime.withFrameNanos { }
            if (requestSwipeStopFocus()) {
                androidx.compose.runtime.withFrameNanos { }
                if (swipeStopHasA11yFocus()) { landed = true; break }
            }
        }
        if (!landed && !swipeStopHasA11yFocus()) {
            // The old member can still be leaving (crossfade), which drops accessibility focus set too early.
            kotlinx.coroutines.delay(200)
            // Grace #561: if the user moved TalkBack focus elsewhere during that wait, do not pull it back to the member.
            // Fall back only while accessibility focus is still unset, or still on this stack.
            if (a11yFocusUnsetOrOnStack()) {
                for (attempt in 0 until 4) {
                    requestMemberA11yFocus()
                    androidx.compose.runtime.withFrameNanos { }
                    if (memberHasA11yFocus()) break
                }
            }
        }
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
            add(CustomAccessibilityAction(nextActionLabel) { switchMember(+1, parkFocus = true, fromA11yAction = true); true })
            add(CustomAccessibilityAction(prevActionLabel) { switchMember(-1, parkFocus = true, fromA11yAction = true); true })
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
    val memberHasNode = stack.active !is WidgetStackUi.ActiveMember.LiveCard || cards?.view(stack.active.id) != null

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
                    Key.DirectionLeft -> { switchMember(WidgetStackUi.keyStepDelta(isLeft = true, rtl = rtl), parkFocus = true); true }
                    Key.DirectionRight -> { switchMember(WidgetStackUi.keyStepDelta(isLeft = false, rtl = rtl), parkFocus = true); true }
                    else -> false
                }
            }
            .tabStop(stops, stackKey)
            .stopId(tab, stackKey)
            .focusable()
            .semantics {
                isTraversalGroup = true
                traversalIndex = gridTraversalIndex(p.x, p.y, columns)
                // Recheck 21 slice 5 (§7.3): the active member's own node carries the stack description and actions. A live
                // card member without a rendered view has no node of its own, so the container keeps them as a fallback.
                if (!memberHasNode) contentDescription = stackDesc
                // Grace #553 B1: the container is a keyboard Tab stop and the TalkBack park target, so it always has a
                // label of its own: "Widget stack, n of m". The member keeps the full "<member>, widget stack, n of m".
                else contentDescription = containerDesc
                if (!memberHasNode && stackActions.isNotEmpty()) customActions = stackActions
            },
    ) {
        // Recheck 22 slice 4: a leaf node with the container label. The container itself has accessible children, so
        // Compose does not treat it as screen-reader focusable and TalkBack's swipe order skips it. This leaf is the
        // swipe stop: TalkBack can land on it, the next swipe goes to the active member, and the reverse swipe returns.
        Box(
            Modifier
                .align(Alignment.TopStart)
                .size(1.dp)
                .semanticsId(swipeStopHolder)
                .semantics {
                    contentDescription = containerDesc
                    traversalIndex = -1f
                },
        )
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
                stringResource(R.string.stack_a11y, WidgetStackUi.activeLabel(target, stack.id), idx + 1, shownCount) + (cue ?: "")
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
                                    (v as? dev.nasawa.configlauncher.hosted.LongPressHostView)?.traversalAfterNode = {
                                        val id = semanticsIdOf(swipeStopHolder)
                                        val view = swipeStopHolder.view
                                        if (id >= 0 && view != null) view to id else null
                                    }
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

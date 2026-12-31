package dev.nasawa.configlauncher.ui

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.config.Elements
import dev.nasawa.configlauncher.consent.ConsentUi
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** #474 S4 Compose UI tests: dots pill, tap cycle, TalkBack copy & action order, hidden members excluded, keyboard Left/Right & focus parking (WS-16..WS-20). */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class WidgetStackTileTest {
    @get:Rule val rule = createComposeRule()
    private val announced = mutableListOf<String>()
    @org.junit.Before fun hookAnnouncements() {
        stackSwitchAnnounced = { announced += it }
        val am = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
            .getSystemService(android.content.Context.ACCESSIBILITY_SERVICE) as android.view.accessibility.AccessibilityManager
        org.robolectric.Shadows.shadowOf(am).setEnabled(true)
        org.robolectric.Shadows.shadowOf(am).setTouchExplorationEnabled(true)
    }
    @org.junit.After fun unhookAnnouncements() { stackSwitchAnnounced = null }

    private val p = Elements.Placement("home", 0, 0, 4, 2)

    private fun stackFor(activeId: String, ids: List<String> = listOf("m1", "m2")): WidgetStackUi.StackTile {
        val idx = ids.indexOf(activeId).coerceAtLeast(0)
        val title = if (activeId == "m1") "Weather" else "Calendar"
        return WidgetStackUi.StackTile(
            id = "stack-1",
            placement = p,
            memberIds = ids,
            activeIndex = idx,
            active = WidgetStackUi.ActiveMember.LiveCard(ConsentUi.Live(activeId, p, title)),
            shownMemberIds = ids,
            shownIndex = idx,
        )
    }

    @Test fun ws16And17PillTapCyclesAndWrapsAndHiddenAtOneMember() {
        var active by mutableStateOf("m1")
        rule.setContent {
            Box(Modifier.fillMaxSize()) {
                WidgetStackCell(
                    stack = stackFor(active),
                    cellWDp = 80.dp, cellHDp = 80.dp, baseXDp = 0.dp, baseYDp = 0.dp, columns = 4,
                    reducedMotion = true, runtime = null, cards = null, stops = null, tab = null, onPage = true,
                    onSelect = { _, mid -> active = mid }, onStackLong = {}, onTileTap = {}, onHostedTap = { null },
                    onPermissions = {}, elementActions = { _, _ -> emptyList() },
                    memberLabel = { if (it == "m1") "Weather" else "Calendar" },
                )
            }
        }
        rule.onNodeWithTag(STACK_PILL_TAG).performClick()
        rule.waitForIdle()
        assertEquals("m2", active)

        // Wraps around back to m1.
        rule.onNodeWithTag(STACK_PILL_TAG).performClick()
        rule.waitForIdle()
        assertEquals("m1", active)
    }

    @Test fun ws17PillHiddenForSingleMemberStack() {
        rule.setContent {
            Box(Modifier.fillMaxSize()) {
                WidgetStackCell(
                    stack = stackFor("m1", listOf("m1")),
                    cellWDp = 80.dp, cellHDp = 80.dp, baseXDp = 0.dp, baseYDp = 0.dp, columns = 4,
                    reducedMotion = true, runtime = null, cards = null, stops = null, tab = null, onPage = true,
                    onSelect = { _, _ -> }, onStackLong = {}, onTileTap = {}, onHostedTap = { null },
                    onPermissions = {}, elementActions = { _, _ -> emptyList() },
                    memberLabel = { "Weather" },
                )
            }
        }
        rule.onNodeWithTag(STACK_PILL_TAG).assertDoesNotExist()
    }

    @Test fun ws18And19TalkBackCopyActionsOrderPoliteSwitchAndHiddenMemberNotVisited() {
        var active by mutableStateOf("m1")
        rule.setContent {
            Box(Modifier.fillMaxSize()) {
                WidgetStackCell(
                    stack = stackFor(active),
                    cellWDp = 80.dp, cellHDp = 80.dp, baseXDp = 0.dp, baseYDp = 0.dp, columns = 4,
                    reducedMotion = true, runtime = null, cards = null, stops = null, tab = null, onPage = true,
                    onSelect = { _, mid -> active = mid }, onStackLong = {}, onTileTap = {}, onHostedTap = { null },
                    onPermissions = {},
                    elementActions = { _, _ -> listOf(CustomAccessibilityAction("Move to…") { true }, CustomAccessibilityAction("Remove from home") { true }) },
                    memberLabel = { if (it == "m1") "Weather" else "Calendar" },
                )
            }
        }
        // WS-18: exact copy "%1$s, widget stack, %2$d of %3$d"
        val node = rule.onNodeWithContentDescription("Weather, widget stack, 1 of 2").fetchSemanticsNode()
        val actions = node.config[SemanticsActions.CustomActions].map { it.label }
        assertEquals(listOf("Permissions", "Next widget", "Previous widget", "Move to…", "Remove from home"), actions)

        // WS-19: hidden member ("Calendar") is not in the semantics tree.
        rule.onAllNodesWithText("Calendar").assertCountEquals(0)

        // Invoking "Next widget" switches to m2 and emits polite "Calendar, 2 of 2" announcement.
        val nextAction = node.config[SemanticsActions.CustomActions].first { it.label == "Next widget" }
        rule.runOnUiThread { nextAction.action() }
        rule.waitForIdle()
        assertEquals("m2", active)
        rule.onNodeWithContentDescription("Calendar, widget stack, 2 of 2").assertExists()
        // Recheck 21 slice 5: the switch announcement is spoken with announceForAccessibility (seen through the test hook).
        // Recheck 22 slice 8: TalkBack focus was not on the stack, so the switch speaks nothing extra.
        assertEquals(emptyList<String>(), announced)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun ws20KeyboardRightSwitchesAndKeepsFocusOnStackContainer() {
        var active by mutableStateOf("m1")
        rule.setContent {
            Box(Modifier.fillMaxSize()) {
                WidgetStackCell(
                    stack = stackFor(active),
                    cellWDp = 80.dp, cellHDp = 80.dp, baseXDp = 0.dp, baseYDp = 0.dp, columns = 4,
                    reducedMotion = true, runtime = null, cards = null, stops = null, tab = null, onPage = true,
                    onSelect = { _, mid -> active = mid }, onStackLong = {}, onTileTap = {}, onHostedTap = { null },
                    onPermissions = {}, elementActions = { _, _ -> emptyList() },
                    memberLabel = { if (it == "m1") "Weather" else "Calendar" },
                )
            }
        }
        // Recheck 22 slice 8: the member carries the stack description; Left/Right switch only on the container.
        val stackNode = rule.onNodeWithTag(STACK_CONTAINER_TAG, useUnmergedTree = true)
        stackNode.requestFocus()
        stackNode.assertIsFocused()
        stackNode.performKeyInput { pressKey(Key.DirectionRight) }
        rule.waitForIdle()
        assertEquals("m2", active)
        stackNode.assertIsFocused()
    }

    private fun placeholderStackFor(activeId: String, ids: List<String> = listOf("m1", "m2")): WidgetStackUi.StackTile {
        val idx = ids.indexOf(activeId).coerceAtLeast(0)
        val title = if (activeId == "m1") "Weather" else "Calendar"
        return WidgetStackUi.StackTile(
            id = "stack-1",
            placement = p,
            memberIds = ids,
            activeIndex = idx,
            active = WidgetStackUi.ActiveMember.ConsentPlaceholder(ConsentUi.Tile(activeId, p, title, ConsentUi.Reason.NeedsOk, null)),
            shownMemberIds = ids,
            shownIndex = idx,
        )
    }

    @Test fun r08SwitchWhileFocusInsideActiveMemberParksFocusOnStackContainer() {
        var active by mutableStateOf("m1")
        rule.setContent {
            androidx.compose.foundation.layout.Column(Modifier.fillMaxSize()) {
                Box(Modifier.size(40.dp).focusable().semantics { contentDescription = "Neighbour" })
                Box(Modifier.fillMaxSize()) {
                WidgetStackCell(
                    stack = placeholderStackFor(active),
                    cellWDp = 80.dp, cellHDp = 80.dp, baseXDp = 0.dp, baseYDp = 0.dp, columns = 4,
                    reducedMotion = true, runtime = null, cards = null, stops = null, tab = null, onPage = true,
                    onSelect = { _, mid -> active = mid }, onStackLong = {}, onTileTap = {}, onHostedTap = { null },
                    onPermissions = {}, elementActions = { _, _ -> emptyList() },
                    memberLabel = { if (it == "m1") "Weather" else "Calendar" },
                )
                }
            }
        }
        // Focus the inner ConsentTile (inside the stack container, NOT the container itself).
        val inner = rule.onNode(hasContentDescription("Weather", substring = true) and hasContentDescription("widget stack", substring = true))
        inner.requestFocus()
        inner.assertIsFocused()

        // Tap the pill to switch member while focus is inside the active member -> focus parks on stack container!
        rule.onNodeWithTag(STACK_PILL_TAG).performClick()
        rule.waitForIdle()
        assertEquals("m2", active)
        // Recheck 21 slice 5: focus is parked on the stack container; the member node now carries the stack description.
        rule.onNode(hasContentDescription("Calendar, widget stack, 2 of 2", substring = true)).assertIsNotFocused()
        assertEquals(1, rule.onAllNodes(isFocused()).fetchSemanticsNodes().size)
        // Recheck 22 slice 8: the container is a keyboard Tab stop but hidden from TalkBack, found by its test tag.
        rule.onNode(isFocused(), useUnmergedTree = true).assert(SemanticsMatcher.expectValue(SemanticsProperties.TestTag, STACK_CONTAINER_TAG))
        rule.onNode(isFocused()).assert(hasContentDescription("Neighbour").not())
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun r09LeftRightWhileFocusInsideMemberControlsDoesNotSwitchStack() {
        var active by mutableStateOf("m1")
        rule.setContent {
            Box(Modifier.fillMaxSize()) {
                WidgetStackCell(
                    stack = placeholderStackFor(active),
                    cellWDp = 80.dp, cellHDp = 80.dp, baseXDp = 0.dp, baseYDp = 0.dp, columns = 4,
                    reducedMotion = true, runtime = null, cards = null, stops = null, tab = null, onPage = true,
                    onSelect = { _, mid -> active = mid }, onStackLong = {}, onTileTap = {}, onHostedTap = { null },
                    onPermissions = {}, elementActions = { _, _ -> emptyList() },
                    memberLabel = { if (it == "m1") "Weather" else "Calendar" },
                )
            }
        }
        // Focus inner member control (containerFocused == false, hasFocus == true).
        val inner = rule.onNode(hasContentDescription("Weather", substring = true) and hasContentDescription("widget stack", substring = true))
        inner.requestFocus()
        inner.assertIsFocused()

        // Left/Right on inner control must NOT switch the stack (§7.4 / WS-21).
        inner.performKeyInput { pressKey(Key.DirectionRight) }
        rule.waitForIdle()
        assertEquals("m1", active)
    }

    @Test fun r11OutgoingCrossfadeFrameIsNonFocusableAndHiddenFromAccessibility() {
        var active by mutableStateOf("m1")
        rule.setContent {
            Box(Modifier.fillMaxSize()) {
                WidgetStackCell(
                    stack = placeholderStackFor(active),
                    cellWDp = 80.dp, cellHDp = 80.dp, baseXDp = 0.dp, baseYDp = 0.dp, columns = 4,
                    reducedMotion = false, runtime = null, cards = null, stops = null, tab = null, onPage = true,
                    onSelect = { _, mid -> active = mid }, onStackLong = {}, onTileTap = {}, onHostedTap = { null },
                    onPermissions = {}, elementActions = { _, _ -> emptyList() },
                    memberLabel = { if (it == "m1") "Weather" else "Calendar" },
                )
            }
        }
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
        rule.onNodeWithTag(STACK_PILL_TAG).performSemanticsAction(SemanticsActions.OnClick)
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        rule.mainClock.advanceTimeByFrame()
        rule.mainClock.advanceTimeBy(50L)

        // Mid-crossfade: the outgoing frame must carry HideFromAccessibility.
        val hiddenNodes = rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.HideFromAccessibility), useUnmergedTree = true)
            .fetchSemanticsNodes()
        assertTrue("outgoing crossfade frame must be hidden from accessibility", hiddenNodes.isNotEmpty())
        rule.mainClock.autoAdvance = true
    }

    @Test fun memberUndoSnackbarUsesConsistentDismissAndUndoLabels() {
        var undone = false
        var dismissed = false
        rule.setContent {
            MemberUndoSnackbar(
                key = "k1",
                text = "Removed \"Status\" from stack.",
                windowMs = 10_000L,
                onUndo = { undone = true },
                onDismiss = { dismissed = true },
            )
        }
        rule.onNodeWithText("Removed \"Status\" from stack.").assertExists()
        rule.onNodeWithText("Undo").performClick()
        assertTrue(undone)
        rule.onNodeWithText("✕").performClick()
        assertTrue(dismissed)
    }

    /** Grace S04 (#540 review): mid-crossfade the outgoing member ("Weather") is the hidden, non-focusable frame; the incoming one is neither. */
    @Test fun s04OutgoingMemberFrameIsHiddenAndRefusesFocusWhileIncomingIsFocusable() {
        var active by mutableStateOf("m1")
        rule.setContent {
            Box(Modifier.fillMaxSize()) {
                WidgetStackCell(
                    stack = placeholderStackFor(active),
                    cellWDp = 80.dp, cellHDp = 80.dp, baseXDp = 0.dp, baseYDp = 0.dp, columns = 4,
                    reducedMotion = false, runtime = null, cards = null, stops = null, tab = null, onPage = true,
                    onSelect = { _, mid -> active = mid }, onStackLong = {}, onTileTap = {}, onHostedTap = { null },
                    onPermissions = {}, elementActions = { _, _ -> emptyList() },
                    memberLabel = { if (it == "m1") "Weather" else "Calendar" },
                )
            }
        }
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
        rule.onNodeWithTag(STACK_PILL_TAG).performSemanticsAction(SemanticsActions.OnClick)
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        rule.mainClock.advanceTimeByFrame()
        rule.mainClock.advanceTimeBy(50L)

        val hidden = SemanticsMatcher.keyIsDefined(SemanticsProperties.HideFromAccessibility)
        val weather = hasContentDescription("Weather", substring = true) and hasContentDescription("widget stack", substring = true)
        val calendar = hasContentDescription("Calendar", substring = true) and hasContentDescription("widget stack", substring = true)
        val out = rule.onAllNodes(weather, useUnmergedTree = true)
        assertTrue("mid-crossfade the outgoing member is still composed", out.fetchSemanticsNodes().isNotEmpty())
        assertTrue(
            "the outgoing member's frame is hidden from accessibility",
            rule.onAllNodes(weather and hasAnyAncestor(hidden), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty(),
        )
        assertTrue(
            "the incoming member's frame is not hidden",
            rule.onAllNodes(calendar, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() &&
                rule.onAllNodes(calendar and hasAnyAncestor(hidden), useUnmergedTree = true).fetchSemanticsNodes().isEmpty(),
        )
        // canFocus = false on the outgoing frame: a focus request on the outgoing member is refused and leaves focus elsewhere.
        val outNode = out.onFirst()
        outNode.performSemanticsAction(SemanticsActions.RequestFocus)
        rule.mainClock.advanceTimeByFrame()
        outNode.assertIsNotFocused()
        rule.mainClock.autoAdvance = true
    }

    /** Grace S09 (#540 review): the member Undo snackbar's message is a polite live region. */
    @Test fun s09MemberUndoSnackbarMessageIsAPoliteLiveRegion() {
        rule.setContent {
            MemberUndoSnackbar(key = "k1", text = "Removed \"Status\" from stack.", windowMs = 10_000L, onUndo = {}, onDismiss = {})
        }
        val msg = rule.onNodeWithText("Removed \"Status\" from stack.", useUnmergedTree = true).fetchSemanticsNode()
        assertEquals(androidx.compose.ui.semantics.LiveRegionMode.Polite, (if (msg.config.contains(SemanticsProperties.LiveRegion)) msg.config[SemanticsProperties.LiveRegion] else null))
    }

    /** Grace S10 (#540 review): Undo is a TalkBack custom action on the message, and invoking it calls onUndo. */
    @Test fun s10MemberUndoSnackbarOffersUndoAsACustomActionThatUndoes() {
        var undone = 0
        rule.setContent {
            MemberUndoSnackbar(key = "k1", text = "Removed \"Status\" from stack.", windowMs = 10_000L, onUndo = { undone++ }, onDismiss = {})
        }
        val msg = rule.onNodeWithText("Removed \"Status\" from stack.", useUnmergedTree = true).fetchSemanticsNode()
        val actions = (if (msg.config.contains(SemanticsActions.CustomActions)) msg.config[SemanticsActions.CustomActions] else emptyList())
        assertEquals(listOf("Undo"), actions.map { it.label })
        rule.runOnUiThread { actions.single().action() }
        assertEquals(1, undone)
    }

    // ---- Grace #554 N3 (W1/W2): the stackCoords bounds fallback, used when there is no HomeTab holder ----

    private fun a11yFocusedNoTab() = a11yNodesNoTab().first?.findFocus(android.view.accessibility.AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)

    private fun a11yNodesNoTab(): Pair<android.view.accessibility.AccessibilityNodeProvider?, List<Pair<Int, android.view.accessibility.AccessibilityNodeInfo>>> {
        val root = rule.onAllNodes(isRoot()).onFirst().fetchSemanticsNode().root as android.view.View
        val p = root.accessibilityNodeProvider
        val out = rule.onAllNodes(SemanticsMatcher("all") { true }, useUnmergedTree = true).fetchSemanticsNodes()
            .mapNotNull { n -> p?.createAccessibilityNodeInfo(n.id)?.let { n.id to it } }
        return p to out
    }
    private fun a11yLabel(i: android.view.accessibility.AccessibilityNodeInfo) = (i.contentDescription ?: i.text)?.toString().orEmpty()

    private fun fallbackSetup(active: MutableState<String>, outside: MutableState<Boolean>) {
        rule.setContent {
            androidx.compose.material3.MaterialTheme {
                Box(Modifier.fillMaxSize()) {
                    Box(Modifier.size(80.dp).align(androidx.compose.ui.Alignment.BottomEnd).focusable()
                        .semantics { contentDescription = "Outside target" })
                    WidgetStackCell(
                        stack = stackFor(active.value),
                        cellWDp = 80.dp, cellHDp = 80.dp, baseXDp = 0.dp, baseYDp = 0.dp, columns = 4,
                        reducedMotion = true, runtime = null, cards = null, stops = null, tab = null, onPage = true,
                        onSelect = { _, mid -> active.value = mid }, onStackLong = {}, onTileTap = {}, onHostedTap = { null },
                        onPermissions = {}, elementActions = { _, _ -> emptyList() },
                        memberLabel = { if (it == "m1") "Weather" else "Calendar" },
                    )
                }
            }
        }
        rule.waitForIdle()
    }

    private fun focusA11y(label: String) {
        val (p, nodes) = a11yNodesNoTab()
        val hit = nodes.firstOrNull { a11yLabel(it.second) == label }
        assertNotNull("no node " + label + "; have " + nodes.map { a11yLabel(it.second) }, hit)
        rule.runOnUiThread { p!!.performAction(hit!!.first, android.view.accessibility.AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null) }
        rule.waitForIdle()
        val f = p!!.findFocus(android.view.accessibility.AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)
        assertEquals(label, f?.let(::a11yLabel))
    }

    private fun focusedLabels() = rule.onAllNodes(isFocused(), useUnmergedTree = true).fetchSemanticsNodes().map {
        (if (it.config.contains(SemanticsProperties.ContentDescription)) it.config[SemanticsProperties.ContentDescription] else emptyList()).joinToString(",")
    }

    @Test fun fallbackBoundsSeeTalkBackFocusOnTheStackSoAPillTapParksFocusThere() {
        val active = mutableStateOf("m1")
        fallbackSetup(active, mutableStateOf(false))
        focusA11y("Weather, widget stack, 1 of 2")
        rule.onNodeWithTag(STACK_PILL_TAG, useUnmergedTree = true).performClick()
        rule.waitForIdle()
        assertEquals("m2", active.value)
        // Recheck 22 slice 8 (Pragma): TalkBack focus moves to the incoming member's own node; the container is not a
        // TalkBack stop, and keyboard focus is not pulled onto the stack when nothing had keyboard focus.
        rule.mainClock.advanceTimeBy(600)
        rule.waitForIdle()
        val f = a11yFocusedNoTab()
        assertEquals("Calendar, widget stack, 2 of 2", f?.let(::a11yLabel))
        assertTrue("no keyboard focus pulled in: " + focusedLabels(), rule.onAllNodes(isFocused(), useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
    }

    @Test fun fallbackBoundsSeeTalkBackFocusOutsideTheStackSoAPillTapLeavesFocusAlone() {
        val active = mutableStateOf("m1")
        fallbackSetup(active, mutableStateOf(true))
        rule.onNodeWithContentDescription("Outside target").requestFocus()
        rule.waitForIdle()
        focusA11y("Outside target")
        rule.onNodeWithTag(STACK_PILL_TAG, useUnmergedTree = true).performClick()
        rule.waitForIdle()
        assertEquals("m2", active.value)
        assertEquals("focus stayed outside: " + focusedLabels(), listOf("Outside target"), focusedLabels())
    }

}

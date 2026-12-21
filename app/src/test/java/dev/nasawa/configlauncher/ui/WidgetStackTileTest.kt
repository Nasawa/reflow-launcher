package dev.nasawa.configlauncher.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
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
        rule.onNodeWithContentDescription("Next widget, 1 of 2").performClick()
        rule.waitForIdle()
        assertEquals("m2", active)

        // Wraps around back to m1.
        rule.onNodeWithContentDescription("Next widget, 2 of 2").performClick()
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
        rule.onNodeWithContentDescription("Next widget, 1 of 1").assertDoesNotExist()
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
        assertEquals(listOf("Next widget", "Previous widget", "Move to…", "Remove from home"), actions)

        // WS-19: hidden member ("Calendar") is not in the semantics tree.
        rule.onAllNodesWithText("Calendar").assertCountEquals(0)

        // Invoking "Next widget" switches to m2 and emits polite "Calendar, 2 of 2" announcement.
        val nextAction = node.config[SemanticsActions.CustomActions].first { it.label == "Next widget" }
        rule.runOnUiThread { nextAction.action() }
        rule.waitForIdle()
        assertEquals("m2", active)
        rule.onNodeWithContentDescription("Calendar, widget stack, 2 of 2").assertExists()
        rule.onNodeWithContentDescription("Calendar, 2 of 2").assertExists()
        val politeNode = rule.onNodeWithContentDescription("Calendar, 2 of 2").fetchSemanticsNode()
        assertEquals(androidx.compose.ui.semantics.LiveRegionMode.Polite, politeNode.config[SemanticsProperties.LiveRegion])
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
        val stackNode = rule.onNodeWithContentDescription("Weather, widget stack, 1 of 2")
        stackNode.requestFocus()
        stackNode.assertIsFocused()
        stackNode.performKeyInput { pressKey(Key.DirectionRight) }
        rule.waitForIdle()
        assertEquals("m2", active)
        rule.onNodeWithContentDescription("Calendar, widget stack, 2 of 2").assertIsFocused()
    }
}

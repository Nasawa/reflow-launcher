package dev.nasawa.configlauncher.ui

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.MainActivity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Recheck 21 slice 6: the snackbar for a removed widget stack names it as the stack sheet header does: the active
 * member's title, else the member id, else the stack id.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class HomeStackRemoveFocusR23Test {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val seed = HomeScreenSeed.rule(
        pageItems = listOf(HomeScreenSeed.app("a-a", "AppA", 0, 1)),
        extraElementsFor = { name ->
            val title = if ("Untitled" in name) "" else ""","title":"Stack Card""""
            listOf(Json.parseToJsonElement(
                """{"id":"stack-1","type":"widgetStack","requires":8,"page":"usage","x":0,"y":3,"w":4,"h":2,"members":[
                  {"id":"m-card","type":"card","requires":6$title,"layouts":{"4x2":[{"type":"text","text":"Card body"}]}}]}""") as JsonObject)
        },
    )
    @org.junit.Before fun talkBackOn() {
        val am = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>().getSystemService(android.content.Context.ACCESSIBILITY_SERVICE) as android.view.accessibility.AccessibilityManager
        org.robolectric.Shadows.shadowOf(am).setEnabled(true)
        org.robolectric.Shadows.shadowOf(am).setTouchExplorationEnabled(true)
        org.robolectric.Shadows.shadowOf(am).setEnabledAccessibilityServiceList(listOf(android.accessibilityservice.AccessibilityServiceInfo()))
        compose.activityRule.scenario.recreate()
    }
    @get:Rule val chain: RuleChain = RuleChain.outerRule(seed).around(compose)

    private fun focused(): String = compose.onAllNodes(isFocused(), useUnmergedTree = true).fetchSemanticsNodes()
        .joinToString(" | ") { if (it.config.getOrNull(SemanticsProperties.TestTag) == STACK_CONTAINER_TAG) "Widget stack, container" else it.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString().orEmpty() }

    private fun removeStackViaSheet(): String {
        compose.waitForIdle()
        var n = 0
        while (!focused().startsWith("Widget stack, ") && n++ < 15) {
            compose.onAllNodes(isRoot()).onFirst().performKeyInput { pressKey(Key.Tab) }
            compose.waitForIdle()
        }
        assertTrue("reached the stack container: " + focused(), focused().startsWith("Widget stack, "))
        compose.onAllNodes(isRoot()).onFirst().performKeyInput { pressKey(Key.Menu) }
        compose.waitForIdle()
        compose.onNodeWithText("Remove stack").performClick()
        var frames = 0
        while (compose.onAllNodesWithText("Undo").fetchSemanticsNodes().isEmpty() && frames++ < 4000) {
            compose.mainClock.advanceTimeByFrame(); org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle(); Thread.sleep(4)
        }
        return compose.onAllNodes(hasText("Removed", substring = true), useUnmergedTree = true).fetchSemanticsNodes()
            .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }.filter { it.startsWith("Removed") }.distinct().joinToString(" | ")
    }

    private fun said(n: androidx.compose.ui.semantics.SemanticsNode): String = (n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString() ?: n.config.getOrNull(SemanticsProperties.Text)?.joinToString { it.text }).orEmpty()
    private fun focusedLabels(): String = compose.onAllNodes(isFocused(), useUnmergedTree = true).fetchSemanticsNodes().joinToString(" | ") { n ->
        if (n.config.getOrNull(SemanticsProperties.TestTag) == STACK_CONTAINER_TAG) "Widget stack, container"
        else (n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString() ?: n.config.getOrNull(SemanticsProperties.Text)?.joinToString { it.text }).orEmpty()
    }

    /** D: TalkBack's Remove from home on a stack moves focus to a neighbouring item, not the folder or page label. */
    @Test fun talkBackRemoveFromHomeOnAStackMovesFocusToANeighbour() {
        val seen = mutableListOf<FocusReturn>()
        restoreFocusSeen = { seen += it }
        compose.waitForIdle()
        val label = "Remove from home"
        val node = compose.onAllNodes(androidx.compose.ui.test.SemanticsMatcher("offers remove") { n ->
            n.config.getOrElse(androidx.compose.ui.semantics.SemanticsActions.CustomActions) { emptyList() }.any { it.label == label } &&
                n.config.getOrElse(androidx.compose.ui.semantics.SemanticsProperties.ContentDescription) { emptyList() }.any { "widget stack" in it }
        }, useUnmergedTree = true).fetchSemanticsNodes().first()
        val action = node.config[androidx.compose.ui.semantics.SemanticsActions.CustomActions].first { it.label == label }
        compose.runOnUiThread { action.action() }
        var frames = 0
        while (compose.onAllNodesWithText("Undo").fetchSemanticsNodes().isEmpty() && frames++ < 4000) {
            compose.mainClock.advanceTimeByFrame(); org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle(); Thread.sleep(4)
        }
        repeat(20) { compose.mainClock.advanceTimeByFrame(); compose.waitForIdle() }
        val returns = seen.filter { it.removed }
        assertEquals("a removal focus return was recorded for the stack: " + seen.map { it.key }, listOf("s:stack-1"), returns.map { it.key })
        assertTrue("neighbours are items, not the folder or page label: " + returns.first().neighbours,
            returns.first().neighbours.isNotEmpty() && returns.first().neighbours.none { it.startsWith("i:f-") || "page" in it })
        restoreFocusSeen = null
    }
}

package dev.nasawa.configlauncher.ui

import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.MainActivity
import dev.nasawa.configlauncher.hosted.LongPressHostView
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Recheck 22 slice 6: a hosted stack member's TalkBack node exposes Next widget, Previous widget, Resize, Move and
 * Remove, and the Resize and Move dialogs for a stack are titled with the active member's name, not the stack id.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class HomeHostedActionsNamesR22Test {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val seed = HomeScreenSeed.rule(
        pageItems = listOf(HomeScreenSeed.app("a-a", "AppA", 0, 1)),
        hostedProvider = true, boundWidget = "m-host" to 7, moreBound = listOf("m-host2" to 8, "w-solo" to 9),
        extraElementsFor = { name ->
            when {
                "Standalone" in name || "standalone" in name -> listOf(HomeScreenSeed.widget("w-solo", 0, 3, 2, 2))
                ("Untitled" in name || "untitled" in name) -> listOf(Json.parseToJsonElement(
                    """{"id":"stack-1","type":"widgetStack","requires":8,"page":"usage","x":0,"y":3,"w":4,"h":2,"members":[
                      {"id":"m-card","type":"card","requires":6,"title":"","layouts":{"4x2":[{"type":"text","text":"Card body"}]}},
                      {"id":"m-card2","type":"card","requires":6,"title":"Other","layouts":{"4x2":[{"type":"text","text":"Other body"}]}}]}""") as JsonObject)
                ("CardStack" in name || "cardStack" in name || "CardStack" in name) -> listOf(Json.parseToJsonElement(
                    """{"id":"stack-1","type":"widgetStack","requires":8,"page":"usage","x":0,"y":3,"w":4,"h":2,"members":[
                      {"id":"m-card","type":"card","requires":6,"title":"Stack Card","layouts":{"4x2":[{"type":"text","text":"Card body"}]}},
                      {"id":"m-card2","type":"card","requires":6,"title":"Other","layouts":{"4x2":[{"type":"text","text":"Other body"}]}}]}""") as JsonObject)
                else -> listOf(Json.parseToJsonElement(
                    """{"id":"stack-1","type":"widgetStack","requires":8,"page":"usage","x":0,"y":3,"w":4,"h":2,"members":[
                      {"id":"m-host","type":"appWidget","content":{"provider":{"package":"com.example.gallery","class":".GalleryWidget"}}},
                      {"id":"m-host2","type":"appWidget","content":{"provider":{"package":"com.example.gallery","class":".GalleryWidget"}}}]}""") as JsonObject)
            }
        },
    )
    @get:Rule val chain: RuleChain = RuleChain.outerRule(seed).around(compose)

    private fun hosts(): List<LongPressHostView> {
        val out = ArrayList<LongPressHostView>()
        fun find(v: View) { if (v is LongPressHostView) out += v; if (v is ViewGroup) for (i in 0 until v.childCount) find(v.getChildAt(i)) }
        find(compose.activity.window.decorView)
        return out
    }

    private fun host(): LongPressHostView {
        compose.waitForIdle()
        var n = 0
        while (hosts().isEmpty() && n++ < 200) { compose.mainClock.advanceTimeByFrame(); org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle(); Thread.sleep(4) }
        val h = hosts().firstOrNull()
        assertNotNull("a hosted widget is bound and on screen", h)
        return h!!
    }

    private fun labels(h: LongPressHostView) = h.createAccessibilityNodeInfo().actionList.mapNotNull { it.label?.toString() }

    private fun perform(h: LongPressHostView, label: String) {
        val a = h.createAccessibilityNodeInfo().actionList.firstOrNull { it.label?.toString() == label }
        assertNotNull("the hosted node offers " + label + "; have " + labels(h), a)
        compose.runOnUiThread { h.performAccessibilityAction(a!!.id, null) }
        compose.waitForIdle()
    }

    private fun texts(): List<String> = compose.onAllNodes(SemanticsMatcher("all") { true }, useUnmergedTree = true).fetchSemanticsNodes()
        .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty().map { t -> t.text } }

    private fun stackDesc(h: LongPressHostView) = h.createAccessibilityNodeInfo().contentDescription?.toString().orEmpty()

    private fun stackNode() = compose.onAllNodes(SemanticsMatcher("stack") { n ->
        n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { "widget stack" in it } &&
            n.config.getOrElse(androidx.compose.ui.semantics.SemanticsActions.CustomActions) { emptyList() }.isNotEmpty()
    }, useUnmergedTree = true).fetchSemanticsNodes().first()

    private fun performStack(label: String) {
        val node = stackNode()
        val a = node.config[androidx.compose.ui.semantics.SemanticsActions.CustomActions].firstOrNull { it.label == label }
        assertNotNull("the stack node offers " + label, a)
        compose.runOnUiThread { a!!.action() }
        compose.waitForIdle()
    }

    @Test fun hostedStackMemberExposesAllFiveActionsAndRemoveRemovesTheStack() {
        val h = host()
        val shown = labels(h)
        for (want in listOf("Next widget", "Previous widget", "Resize…", "Move to…", "Remove from home"))
            assertTrue("hosted stack member offers " + want + "; have " + shown, want in shown)
        perform(h, "Remove from home")
        var frames = 0
        while (compose.onAllNodesWithText("Undo").fetchSemanticsNodes().isEmpty() && frames++ < 4000) {
            compose.mainClock.advanceTimeByFrame(); org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle(); Thread.sleep(4)
        }
        val removed = texts().filter { it.startsWith("Removed") }.distinct()
        assertEquals("one removal snackbar", 1, removed.size)
        assertFalse("the snackbar does not name the stack by its raw id: " + removed, removed.single().contains("stack-1"))
        assertTrue("the stack is gone", hosts().isEmpty() || hosts().none { "widget stack" in stackDesc(it) })
    }

    @Test fun hostedStackMemberNextAndPreviousRouteToTheSwitch() {
        val h = host()
        val before = stackDesc(h)
        perform(h, "Next widget")
        val after = stackDesc(host())
        assertTrue("Next widget changed the shown member: " + before + " -> " + after, before != after && "2 of 2" in after)
        perform(host(), "Previous widget")
        assertTrue("Previous widget returned to the first member: " + stackDesc(host()), "1 of 2" in stackDesc(host()))
    }

    @Test fun standaloneHostedWidgetExposesResizeMoveAndRemove() {
        val h = host()
        val shown = labels(h)
        assertEquals(listOf("Resize…", "Move to…", "Remove from home"), shown.filter { it in listOf("Resize…", "Move to…", "Remove from home", "Next widget", "Previous widget") })
    }

    @Test fun resizeDialogOnACardStackIsTitledWithTheActiveMember() {
        compose.waitForIdle()
        performStack("Resize…")
        assertTrue("Resize dialog names the active member: " + texts(), "Resize Stack Card" in texts())
        assertFalse("Resize dialog does not use the stack id: " + texts(), "Resize stack-1" in texts())
    }

    @Test fun moveDialogOnACardStackIsTitledWithTheActiveMember() {
        compose.waitForIdle()
        performStack("Move to…")
        assertTrue("Move dialog names the active member: " + texts(), "Move Stack Card" in texts())
        assertFalse("Move dialog does not use the stack id: " + texts(), "Move stack-1" in texts())
    }

    @Test fun resizeDialogOnAnUntitledCardStackFallsBackToTheMemberId() {
        compose.waitForIdle()
        performStack("Resize…")
        assertTrue("Resize dialog falls back to the member id: " + texts(), "Resize m-card" in texts())
    }

    @Test fun moveDialogOnAnUntitledCardStackFallsBackToTheMemberId() {
        compose.waitForIdle()
        performStack("Move to…")
        assertTrue("Move dialog falls back to the member id: " + texts(), "Move m-card" in texts())
    }

    /** Grace #563: the stack sheet's assisted Resize opens the stepper titled with the active member. */
    @Test fun assistedResizeFromTheSheetOnACardStackIsTitledWithTheActiveMember() {
        compose.waitForIdle()
        var n = 0
        fun focused() = compose.onAllNodes(androidx.compose.ui.test.isFocused(), useUnmergedTree = true).fetchSemanticsNodes()
            .joinToString(" | ") { if (it.config.getOrNull(SemanticsProperties.TestTag) == STACK_CONTAINER_TAG) "Widget stack, container" else it.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString().orEmpty() }
        while (!focused().startsWith("Widget stack, ") && !focused().contains("widget stack") && n++ < 20) {
            compose.onAllNodes(androidx.compose.ui.test.isRoot()).onFirst().performKeyInput { pressKey(androidx.compose.ui.input.key.Key.Tab) }
            compose.waitForIdle()
        }
        compose.onAllNodes(androidx.compose.ui.test.isRoot()).onFirst().performKeyInput { pressKey(androidx.compose.ui.input.key.Key.Menu) }
        compose.waitForIdle()
        compose.onNodeWithText("Resize").performClick()
        compose.waitForIdle()
        val shown = texts()
        assertTrue("assisted Resize names the active member: " + shown + " focus " + focused(), "Resize Stack Card" in shown)
        assertFalse("assisted Resize does not use the stack id: " + shown, "Resize stack-1" in shown)
    }
}

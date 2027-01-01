package dev.nasawa.configlauncher.ui

import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.MainActivity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Recheck 23 group 7 (Claw A): the widget stack container shows the focus ring while it has keyboard focus. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class HomeStackContainerRingR23Test {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val seed = HomeScreenSeed.rule(
        pageItems = listOf(HomeScreenSeed.app("a-a", "AppA", 0, 1)),
        extraElementsFor = {
            listOf(Json.parseToJsonElement(
                """{"id":"stack-1","type":"widgetStack","requires":8,"page":"usage","x":0,"y":3,"w":4,"h":2,"members":[
                  {"id":"m-card","type":"card","requires":6,"title":"Stack Card","layouts":{"4x2":[{"type":"text","text":"Card body"}]}}]}""") as JsonObject)
        },
    )
    @get:Rule val chain: RuleChain = RuleChain.outerRule(seed).around(compose)

    private fun containerFocused(): Boolean = compose.onAllNodes(isFocused(), useUnmergedTree = true).fetchSemanticsNodes()
        .any { it.config.getOrNull(SemanticsProperties.TestTag) == STACK_CONTAINER_TAG }

    /** Dark pixels of the ring's 1 dp outline along the container's left edge. */
    private fun edgeDark(): Int {
        val px = compose.onNodeWithTag(STACK_CONTAINER_TAG, useUnmergedTree = true).captureToImage().toPixelMap()
        var n = 0
        for (y in px.height / 3 until px.height * 2 / 3) for (x in 0 until 8) {
            val c = px[x, y]
            if (c.red < 0.3f && c.green < 0.3f && c.blue < 0.3f) n++
        }
        return n
    }

    private fun edgeDump(): String {
        val px = compose.onNodeWithTag(STACK_CONTAINER_TAG, useUnmergedTree = true).captureToImage().toPixelMap()
        val y = px.height / 2
        return px.width.toString() + "x" + px.height + " " + (0 until 14).joinToString(" ") { x -> val c = px[x, y]; "%.2f/%.2f/%.2f".format(c.red, c.green, c.blue) }
    }

    @Test fun theStackContainerShowsTheFocusRingWhenItHasKeyboardFocus() {
        compose.waitForIdle()
        touchMode(false)
        val before = edgeDark()
        var n = 0
        while (!containerFocused() && n++ < 15) {
            compose.onAllNodes(isRoot()).onFirst().performKeyInput { pressKey(Key.Tab) }
            compose.waitForIdle()
        }
        assertTrue("reached the stack container", containerFocused())
        compose.waitForIdle()
        val after = edgeDark()
        assertTrue("focus ring drawn on the focused container: before=" + before + " after=" + after, after > before + 20)
    }

    private fun touchMode(on: Boolean) {
        compose.runOnUiThread { windowTouchMode(compose.activity.window.decorView, on) }
        compose.waitForIdle()
    }

    private fun tabToContainer() {
        var n = 0
        while (!containerFocused() && n++ < 15) {
            compose.onAllNodes(isRoot()).onFirst().performKeyInput { pressKey(Key.Tab) }
            compose.waitForIdle()
        }
        assertTrue("reached the stack container", containerFocused())
    }

    /** Grace #569 B2: entering touch mode while the container has focus removes its ring. */
    @Test fun enteringTouchModeWhileTheContainerIsFocusedRemovesTheRing() {
        compose.waitForIdle()
        touchMode(false)
        val before = edgeDark()
        tabToContainer()
        assertTrue("ring while focused in keyboard mode", edgeDark() > before + 20)
        touchMode(true)
        val after = edgeDark()
        assertTrue("no ring in touch mode: before=" + before + " after=" + after, after <= before + 20)
    }

    /** Recheck 24 group 3 (490): a finger in the stack sheet leaves home's window in keyboard mode, but the ring stays off. */
    @Test fun aTouchInAnotherWindowRemovesTheContainerRingWhileHomeStaysInKeyboardMode() {
        compose.waitForIdle()
        touchMode(false)
        val before = edgeDark()
        tabToContainer()
        assertTrue("ring while focused in keyboard mode", edgeDark() > before + 20)
        compose.runOnUiThread { UserInput.pulse("touch") }
        compose.waitForIdle()
        val after = edgeDark()
        assertTrue("no ring after a touch elsewhere: before=" + before + " after=" + after, after <= before + 20)
        compose.onAllNodes(isRoot()).onFirst().performKeyInput { pressKey(Key.Tab); pressKey(Key.Tab) }
        compose.waitForIdle()
    }

    /** Grace #571 M8: a touch-mode change is not a real touch, so it does not take the keyboard ring away. */
    @Test fun aTouchModeChangeAfterKeyboardFocusKeepsTheContainerRing() {
        compose.waitForIdle()
        touchMode(false)
        val before = edgeDark()
        tabToContainer()
        assertTrue("ring while focused in keyboard mode", edgeDark() > before + 20)
        compose.runOnUiThread { UserInput.pulse("touchmode") }
        compose.waitForIdle()
        val after = edgeDark()
        assertTrue("ring stays after a touch-mode change: before=" + before + " after=" + after, after > before + 20)
    }

    /** Grace #569 B2: a focus request made in touch mode draws no ring on the container. */
    @Test fun aFocusRequestInTouchModeDrawsNoRingOnTheContainer() {
        compose.waitForIdle()
        val before = edgeDark()
        touchMode(true)
        compose.onNodeWithTag(STACK_CONTAINER_TAG, useUnmergedTree = true)
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.RequestFocus)
        compose.waitForIdle()
        val after = edgeDark()
        assertTrue("no ring for a focus request in touch mode: before=" + before + " after=" + after, after <= before + 20)
    }
}

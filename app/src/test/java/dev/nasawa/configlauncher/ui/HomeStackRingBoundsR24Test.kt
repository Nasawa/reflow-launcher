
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
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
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

/** Recheck 24 group 4 (J): in landscape the stack container's focus ring follows the stack's drawn bounds, not the whole slot. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w914dp-h411dp-land-420dpi")
class HomeStackRingBoundsR24Test {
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

    @Test fun theLandscapeContainerRingFollowsTheDrawnStack() {
        compose.waitForIdle()
        compose.runOnUiThread { windowTouchMode(compose.activity.window.decorView, false) }
        compose.waitForIdle()
        var n = 0
        while (!containerFocused() && n++ < 15) {
            compose.onAllNodes(isRoot()).onFirst().performKeyInput { pressKey(Key.Tab) }
            compose.waitForIdle()
        }
        assertTrue("reached the stack container", containerFocused())
        val node = compose.onNodeWithTag(STACK_CONTAINER_TAG, useUnmergedTree = true)
        val px = node.captureToImage().toPixelMap()
        val y = px.height / 2
        // The area around the stack is black, so the ring shows as its white 2 dp band just outside the drawn stack.
        val lit = (0 until px.width).filter { x -> px[x, y].let { it.red > 0.95f && it.green > 0.95f && it.blue > 0.95f } }
        // The drawn stack: the card's own fill on this row.
        val fill = (0 until px.width).filter { x -> px[x, y].let { it.red in 0.9f..0.999f && it.blue > 0.95f } }
        assertTrue("the stack is drawn narrower than its slot in landscape", fill.isNotEmpty() && fill.first() > px.width / 10)
        assertTrue("ring drawn", lit.isNotEmpty())
        val left = lit.first()
        val right = lit.last()
        assertTrue(
            "ring sits on the drawn stack (" + fill.first() + ".." + fill.last() + "), not the slot (0.." + (px.width - 1) + "): ring " + left + ".." + right,
            left >= fill.first() - 12 && left <= fill.first() && right <= fill.last() + 12 && right >= fill.last(),
        )
    }
}

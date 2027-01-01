
package dev.nasawa.configlauncher.ui

import android.content.Context
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.MainActivity
import dev.nasawa.configlauncher.R
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLooper

/**
 * Recheck 24 group 3 (490, 451): rings follow the last real input, not whether a keyboard was used earlier.
 * 490: the stack sheet opened with Menu and closed by a finger leaves the container focused with no ring.
 * 451: after keyboard focus and a touch on Allow, the approved card has focus and no outline, even though home's
 * window is still outside touch mode (as after a keyboard is unplugged).
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class HomeInputModeRingR24Test {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val seed = HomeScreenSeed.rule(
        pageItems = listOf(HomeScreenSeed.app("a-a", "AppA", 0, 1), HomeScreenSeed.app("a-b", "AppB", 1, 0, HomeScreenSeed.ABSENT)),
        extraElementsFor = { n ->
            if (n.contains("Allow")) listOf(HomeScreenSeed.consentCard("w-ok", 0, 3), HomeScreenSeed.consentCard("w-two", 2, 3))
            else listOf(Json.parseToJsonElement(
                """{"id":"stack-1","type":"widgetStack","requires":8,"page":"usage","x":0,"y":3,"w":4,"h":2,"members":[
                  {"id":"m-card","type":"card","requires":6,"title":"Stack Card","layouts":{"4x2":[{"type":"text","text":"Card body"}]}}]}""") as JsonObject)
        },
    )
    @get:Rule val chain: RuleChain = RuleChain.outerRule(seed).around(compose)
    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()

    private fun labels(n: androidx.compose.ui.semantics.SemanticsNode): List<String> =
        listOfNotNull(n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" "),
            n.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }) + n.children.flatMap(::labels)

    private fun focusedNodes() = compose.onAllNodes(isFocused(), useUnmergedTree = true).fetchSemanticsNodes()
    private fun focusedText() = focusedNodes().joinToString(" | ") { (if (it.config.getOrNull(SemanticsProperties.TestTag) == STACK_CONTAINER_TAG) "[container]" else "") + labels(it).firstOrNull().orEmpty() }
    private fun containerFocused() = focusedNodes().any { it.config.getOrNull(SemanticsProperties.TestTag) == STACK_CONTAINER_TAG }
    private fun tm() = (compose.onRoot().fetchSemanticsNode().root as android.view.View).isInTouchMode

    private fun edgeDark(tag: String?): Int {
        val node = if (tag != null) compose.onNodeWithTag(tag, useUnmergedTree = true) else {
            val f = focusedNodes().firstOrNull() ?: return -1
            compose.onAllNodes(SemanticsMatcher("id") { it.id == f.id }, useUnmergedTree = true).onFirst()
        }
        val px = node.captureToImage().toPixelMap()
        var n = 0
        for (y in px.height / 3 until px.height * 2 / 3) for (x in 0 until minOf(8, px.width)) {
            val c = px[x, y]
            if (c.red < 0.3f && c.green < 0.3f && c.blue < 0.3f) n++
        }
        return n
    }

    private fun touchMode(on: Boolean) {
        compose.runOnUiThread { windowTouchMode(compose.activity.window.decorView, on) }
        compose.waitForIdle()
    }

    @Test fun closingTheStackSheetByFingerLeavesTheContainerWithoutItsRing() {
        compose.waitForIdle()
        touchMode(false)
        val before = edgeDark(STACK_CONTAINER_TAG)
        var n = 0
        while (!containerFocused() && n++ < 15) {
            compose.onAllNodes(isRoot()).onFirst().performKeyInput { pressKey(Key.Tab) }
            compose.waitForIdle()
        }
        assertTrue("reached the stack container", containerFocused())
        assertTrue("ring on the focused container in keyboard mode", edgeDark(STACK_CONTAINER_TAG) > before + 20)
        compose.onAllNodes(isRoot()).onFirst().performKeyInput { pressKey(Key.Menu) }
        compose.waitForIdle()
        val d = ShadowDialog.getLatestDialog()
        assertTrue("the stack sheet is showing", d?.isShowing == true)
        // finger on the scrim
        if (d != null) {
            val decor = d.window!!.decorView
            compose.runOnUiThread {
                val t = android.os.SystemClock.uptimeMillis()
                decor.dispatchTouchEvent(android.view.MotionEvent.obtain(t, t, android.view.MotionEvent.ACTION_DOWN, 5f, 5f, 0))
                decor.dispatchTouchEvent(android.view.MotionEvent.obtain(t, t + 10, android.view.MotionEvent.ACTION_UP, 5f, 5f, 0))
            }
            compose.waitForIdle()
            repeat(60) { compose.mainClock.advanceTimeByFrame(); ShadowLooper.idleMainLooper() }
            compose.waitForIdle()
        }
        assertTrue("the sheet closed", ShadowDialog.getLatestDialog()?.isShowing != true)
        assertTrue("focus is back on the container: " + focusedText(), containerFocused())
        val after = edgeDark(STACK_CONTAINER_TAG)
        assertTrue("no container ring after closing the sheet by finger: before=" + before + " after=" + after, after <= before + 20)
    }

    @Test fun touchAllowAfterKeyboardFocusPutsFocusOnTheApprovedCardWithoutAnOutline() {
        compose.waitForIdle()
        touchMode(false)
        repeat(4) {
            compose.onRoot().performKeyInput { pressKey(Key.Tab) }
            compose.waitForIdle()
        }
        val tiles = compose.onAllNodes(SemanticsMatcher("a consent tile, clickable") { n -> n.config.contains(SemanticsActions.OnClick) && labels(n).any { it.startsWith("Needs OK") && it.contains("needs your OK") } }, useUnmergedTree = true)
            .fetchSemanticsNodes().sortedBy { it.boundsInRoot.left }
        compose.onAllNodes(SemanticsMatcher("the left consent tile") { it.id == tiles.first().id }, useUnmergedTree = true).onFirst().performTouchInput { click() }
        compose.waitForIdle()
        compose.onNodeWithText(ctx.getString(R.string.consent_allow)).performTouchInput { click() }
        repeat(120) { compose.mainClock.advanceTimeByFrame(); ShadowLooper.idleMainLooper() }
        compose.waitForIdle()
        assertTrue("focus is on the approved card: " + focusedText(), focusedText().startsWith("Needs OK"))
        val ring = edgeDark(null)
        assertTrue("no outline on the approved card after a touch on Allow, ring pixels=" + ring, ring in 0..20)
    }
}

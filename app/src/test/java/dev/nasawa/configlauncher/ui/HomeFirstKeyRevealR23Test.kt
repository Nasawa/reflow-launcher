package dev.nasawa.configlauncher.ui

import android.view.KeyEvent
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Recheck 23 group 1 (Claw G): on home with nothing focused, the first key press only shows focus on the first grid item. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class HomeFirstKeyRevealR23Test {
    private val compose = createAndroidComposeRule<MainActivity>()
    // Recheck 24 group 0: this test sends keys through a window callback that records held keys in the shared KeysDown.
    @org.junit.Before fun clearKeysDownBefore() { KeysDown.clear() }
    @org.junit.After fun clearKeysDownAfter() { KeysDown.clear() }
    private val seed = HomeScreenSeed.rule(
        pageItems = listOf(
            HomeScreenSeed.app("a-b", "AppB", 0, 0, HomeScreenSeed.ABSENT),
            HomeScreenSeed.app("a-a", "AppA", 1, 0, HomeScreenSeed.ABSENT),
        ),
    )
    @get:Rule val chain: RuleChain = RuleChain.outerRule(seed).around(compose)

    private fun labels(n: androidx.compose.ui.semantics.SemanticsNode): List<String> =
        listOfNotNull(n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" "),
            n.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }) + n.children.flatMap(::labels)

    private fun focused(): List<String> = compose.onAllNodes(
        SemanticsMatcher("input-focused") { it.config.getOrNull(SemanticsProperties.Focused) == true }, useUnmergedTree = true,
    ).fetchSemanticsNodes().map { labels(it).firstOrNull() ?: "?" }

    private fun drawerOpen() = compose.onAllNodesWithText("Search apps").fetchSemanticsNodes().isNotEmpty()

    private fun send(keyCode: Int, action: Int, repeat: Int = 0, downTime: Long) {
        compose.runOnUiThread {
            compose.activity.window.callback.dispatchKeyEvent(KeyEvent(downTime, android.os.SystemClock.uptimeMillis(), action, keyCode, repeat))
        }
        compose.waitForIdle()
    }

    private fun touchMode() {
        compose.runOnUiThread { windowTouchMode(compose.onRoot().fetchSemanticsNode().root as android.view.View, true) }
        compose.waitForIdle()
    }

    @Test fun heldEnterWithNothingFocusedShowsFocusOnTheFirstGridItemAndOpensNothing() {
        touchMode()
        val t = android.os.SystemClock.uptimeMillis()
        send(KeyEvent.KEYCODE_ENTER, KeyEvent.ACTION_DOWN, 0, t)
        send(KeyEvent.KEYCODE_ENTER, KeyEvent.ACTION_DOWN, 1, t)
        send(KeyEvent.KEYCODE_ENTER, KeyEvent.ACTION_DOWN, 2, t)
        send(KeyEvent.KEYCODE_ENTER, KeyEvent.ACTION_UP, 0, t)
        assertTrue("the drawer did not open", !drawerOpen())
        assertEquals("focus is shown on the first grid item, not " + focused(), listOf("AppB"), focused())
    }

    @Test fun enterAfterATouchOnHomeShowsFocusOnTheFirstGridItem() {
        compose.onAllNodes(hasText("AppA") or hasContentDescription("AppA", substring = true)).onFirst().performTouchInput { click() }
        compose.waitForIdle()
        touchMode()
        val t = android.os.SystemClock.uptimeMillis()
        send(KeyEvent.KEYCODE_ENTER, KeyEvent.ACTION_DOWN, 0, t)
        send(KeyEvent.KEYCODE_ENTER, KeyEvent.ACTION_UP, 0, t)
        assertTrue("the drawer did not open", !drawerOpen())
        assertEquals("focus is shown on the first grid item, not " + focused(), listOf("AppB"), focused())
    }

    @Test fun nextEnterAfterTheRevealPressesTheFocusedItem() {
        touchMode()
        val t = android.os.SystemClock.uptimeMillis()
        send(KeyEvent.KEYCODE_ENTER, KeyEvent.ACTION_DOWN, 0, t)
        send(KeyEvent.KEYCODE_ENTER, KeyEvent.ACTION_UP, 0, t)
        assertEquals(listOf("AppB"), focused())
        val t2 = android.os.SystemClock.uptimeMillis()
        send(KeyEvent.KEYCODE_ENTER, KeyEvent.ACTION_DOWN, 0, t2)
        send(KeyEvent.KEYCODE_ENTER, KeyEvent.ACTION_UP, 0, t2)
        // AppB is not installed: pressing it toasts, and focus stays.
        assertEquals(listOf("AppB"), focused())
        assertTrue(!drawerOpen())
    }
}

package dev.nasawa.configlauncher.ui

import android.view.KeyEvent
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.MainActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/**
 * Recheck 24 I: the app drawer opened by touch while a key is held. Its search field has focus, so on a device the on-screen
 * keyboard gets the field's keys before the window callback does, and answered a held Enter by launching the first app.
 * [android.view.View.dispatchKeyEventPreIme] is the step before that keyboard.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class DrawerHeldKeyR24Test {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val seed = HomeScreenSeed.rule(pageItems = listOf(HomeScreenSeed.app("a-b", "AppB", 0, 0, HomeScreenSeed.ABSENT)))
    @get:Rule val chain: RuleChain = RuleChain.outerRule(seed).around(compose)

    @Before @After fun noKeysDown() { KeysDown.clear() }

    private fun event(code: Int, action: Int, repeat: Int = 0, down: Long = android.os.SystemClock.uptimeMillis()) =
        KeyEvent(down, android.os.SystemClock.uptimeMillis(), action, code, repeat)

    private fun drawer() = ShadowDialog.getLatestDialog()!!.window!!.decorView

    /** True when home's drawer takes [e] before the on-screen keyboard can. */
    private fun takenBeforeTheKeyboard(e: KeyEvent): Boolean {
        var taken = false
        compose.runOnUiThread { taken = drawer().dispatchKeyEventPreIme(e) }
        compose.waitForIdle()
        return taken
    }

    private fun holdThenOpenTheDrawerByTouch(code: Int): Long {
        val t = android.os.SystemClock.uptimeMillis()
        compose.runOnUiThread { windowTouchMode(compose.activity.window.decorView, true); windowKey(compose.activity.window.decorView, event(code, KeyEvent.ACTION_DOWN, down = t)) }
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(100))
        compose.onNodeWithText("Apps").performClick()
        compose.waitForIdle()
        assertTrue("the search field has focus", drawer().findFocus() != null)
        return t
    }

    private fun aHeldKeyReachesNothing(code: Int) {
        val t = holdThenOpenTheDrawerByTouch(code)
        for (r in 10..14) assertTrue("repeat " + r, takenBeforeTheKeyboard(event(code, KeyEvent.ACTION_DOWN, r, t)))
        assertTrue("Tab during the hold", takenBeforeTheKeyboard(event(KeyEvent.KEYCODE_TAB, KeyEvent.ACTION_DOWN)))
        assertTrue("Tab up during the hold", takenBeforeTheKeyboard(event(KeyEvent.KEYCODE_TAB, KeyEvent.ACTION_UP)))
        assertTrue("the release", takenBeforeTheKeyboard(event(code, KeyEvent.ACTION_UP, down = t)))
        assertEquals("the field is empty", 1, compose.onAllNodesWithText("Search apps", useUnmergedTree = true).fetchSemanticsNodes().size)
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) assertTrue("a fresh press passes, action " + action, !takenBeforeTheKeyboard(event(code, action)))
    }

    @Test fun aHeldEnterDoesNotReachTheSearchField() = aHeldKeyReachesNothing(KeyEvent.KEYCODE_ENTER)

    @Test fun aHeldSpaceDoesNotReachTheSearchField() = aHeldKeyReachesNothing(KeyEvent.KEYCODE_SPACE)

    /** One event can ask the gate twice, before the on-screen keyboard and at the window: both times the same answer. */
    @Test fun theSameEventGetsTheSameAnswerTwice() {
        val gate = PreHeldKeyGate(1L)
        for (e in listOf(event(KeyEvent.KEYCODE_ENTER, KeyEvent.ACTION_DOWN), event(KeyEvent.KEYCODE_ENTER, KeyEvent.ACTION_UP)))
            assertEquals("a fresh press passes both steps, action " + e.action, listOf(false, false), List(2) { gate.consume(e) })
    }
}

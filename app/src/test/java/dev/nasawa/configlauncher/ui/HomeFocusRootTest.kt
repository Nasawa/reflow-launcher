package dev.nasawa.configlauncher.ui

import android.view.KeyEvent
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Android's default focus on home (recheck 24: G, 486, 491). Keys go through the window's real input stages ([windowKey]), so
 * the key that leaves touch mode is used up by the window if something takes the default focus, as on a device.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class HomeFocusRootTest {
    private val compose = createAndroidComposeRule<MainActivity>()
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

    private fun savedStop() = androidx.lifecycle.ViewModelProvider(compose.activity)[HomeViewModel::class.java].rotationFocusKey

    private fun touchMode(on: Boolean) {
        compose.runOnUiThread { windowTouchMode(compose.activity.window.decorView, on) }
        compose.waitForIdle()
    }

    private fun press(code: Int, repeats: Int = 0, meta: Int = 0) {
        compose.runOnUiThread { windowPress(compose.activity, code, repeats, meta) }
        compose.waitForIdle()
    }

    @Test fun aHeldActivationKeyOutOfTouchModeOnlyShowsFocusOnTheFirstGridItem() {
        for (code in listOf(KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_SPACE)) {
            touchMode(true)
            compose.runOnUiThread { compose.activity.window.decorView.findFocus()?.clearFocus() }
            compose.waitForIdle()
            assertEquals("nothing has focus before " + KeyEvent.keyCodeToString(code), emptyList<String>(), focused())
            press(code, repeats = 12)
            assertTrue("the drawer did not open", !drawerOpen())
            assertEquals(KeyEvent.keyCodeToString(code), listOf("AppB"), focused())
        }
    }

    /** Another key during the hold: the release then carries that key's down time, and is still used up. */
    @Test fun theReleaseOfTheFirstKeyIsUsedUpAfterATabDuringTheHold() {
        touchMode(true)
        val home = compose.activity.findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0) as HomeFocusRoot
        val t = android.os.SystemClock.uptimeMillis()
        fun send(code: Int, action: Int, down: Long): Boolean {
            var used = false
            compose.runOnUiThread { used = home.onWindowKey(KeyEvent(down, down, action, code, 0)) }
            compose.waitForIdle()
            return used
        }
        assertTrue("the press shows focus", send(KeyEvent.KEYCODE_ENTER, KeyEvent.ACTION_DOWN, t))
        assertTrue("Tab is not held back", !send(KeyEvent.KEYCODE_TAB, KeyEvent.ACTION_DOWN, t + 700) && !send(KeyEvent.KEYCODE_TAB, KeyEvent.ACTION_UP, t + 700))
        assertTrue("the release is used up", send(KeyEvent.KEYCODE_ENTER, KeyEvent.ACTION_UP, t + 700))
        assertTrue("the next release is not", !send(KeyEvent.KEYCODE_ENTER, KeyEvent.ACTION_UP, t + 900))
    }

    /** A touch opens the drawer during the hold, so the drawer gets the release. The next press on home is a whole one. */
    @Test fun aReleaseThatWentToAnotherWindowDoesNotCostTheNextPress() {
        touchMode(true)
        val home = compose.activity.findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0) as HomeFocusRoot
        val t = android.os.SystemClock.uptimeMillis()
        fun send(action: Int, down: Long): Boolean {
            var used = false
            compose.runOnUiThread { used = home.onWindowKey(KeyEvent(down, down, action, KeyEvent.KEYCODE_ENTER, 0)) }
            compose.waitForIdle()
            return used
        }
        assertTrue("the press shows focus", send(KeyEvent.ACTION_DOWN, t))
        assertTrue("a new press acts", !send(KeyEvent.ACTION_DOWN, t + 2000))
        assertTrue("and so does its release", !send(KeyEvent.ACTION_UP, t + 2000))
    }

    /** The rest of a hold that began elsewhere (a prompt closed by touch): home gets only repeats and the release. */
    @Test fun theRestOfAHoldFromAnotherWindowOnlyShowsFocus() {
        touchMode(true)
        val t = android.os.SystemClock.uptimeMillis()
        compose.runOnUiThread {
            for (r in 8..20) windowKey(compose.activity.window.decorView, KeyEvent(t, t, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER, r))
            windowKey(compose.activity.window.decorView, KeyEvent(t, t, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER, 0))
        }
        compose.waitForIdle()
        assertTrue("the drawer did not open", !drawerOpen())
        assertEquals(listOf("AppB"), focused())
    }

    @Test fun theVeryFirstTabLandsOnAppsAndIsRememberedForARotation() {
        touchMode(true)
        press(KeyEvent.KEYCODE_TAB)
        assertEquals(listOf("Apps"), focused())
        assertEquals(HomeTab.TOP, savedStop())
        compose.activityRule.scenario.recreate()
        compose.waitForIdle()
        assertEquals("focus is back on Apps", listOf("Apps"), focused())
    }

    @Test fun theVeryFirstShiftTabGoesBackFromApps() {
        touchMode(true)
        press(KeyEvent.KEYCODE_TAB, meta = KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON)
        val back = focused()
        press(KeyEvent.KEYCODE_TAB)
        assertEquals("Shift+Tab went to the stop before Apps, " + back, listOf("Apps"), focused())
    }

    /** 491: a new window can start outside touch mode although the last input was a touch. */
    @Test fun aNewWindowOutsideTouchModeFocusesNothingUntilAKey() {
        touchMode(true)
        press(KeyEvent.KEYCODE_TAB)
        press(KeyEvent.KEYCODE_TAB)
        compose.runOnUiThread { touchHome() }
        compose.waitForIdle()
        newWindowOutsideTouchMode()
        assertEquals("nothing has focus without a key", emptyList<String>(), focused())
        press(KeyEvent.KEYCODE_TAB)
        assertEquals(listOf("Apps"), focused())
    }

    /** A widget's view that is shown later must not take focus by itself either. */
    @Test fun aViewThatBecomesFocusableTakesNoFocusBeforeAKey() {
        newWindowOutsideTouchMode()
        val late = android.widget.Button(compose.activity).apply { text = "Late"; visibility = android.view.View.INVISIBLE }
        compose.runOnUiThread { compose.activity.findViewById<android.view.ViewGroup>(android.R.id.content).let { it.getChildAt(0) as android.view.ViewGroup }.addView(late, 200, 100) }
        compose.waitForIdle()
        compose.runOnUiThread { late.visibility = android.view.View.VISIBLE }
        compose.waitForIdle()
        assertTrue("the view is laid out", late.width > 0)
        assertEquals("no view has focus", null, compose.activity.window.decorView.findFocus())
    }

    private fun newWindowOutsideTouchMode() {
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        compose.activityRule.scenario.recreate()
        compose.waitForIdle()
        assertTrue("the new window is not in touch mode", !compose.activity.window.decorView.isInTouchMode)
    }

    private fun touchHome() {
        val t = android.os.SystemClock.uptimeMillis()
        val d = compose.activity.window.decorView
        for (a in listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)) {
            val e = android.view.MotionEvent.obtain(t, t, a, 300f, 1100f, 0).apply { source = android.view.InputDevice.SOURCE_TOUCHSCREEN }
            compose.activity.window.callback.dispatchTouchEvent(e)
        }
        windowTouchMode(d, true)
    }

    /** Only keys that move focus or act mean that the keyboard is in use. */
    @Test fun volumeAndBackDoNotAllowTheDefaultFocus() {
        touchMode(true)
        press(KeyEvent.KEYCODE_VOLUME_DOWN)
        press(KeyEvent.KEYCODE_BACK)
        press(KeyEvent.KEYCODE_TAB)
        assertEquals("the first Tab is home's to handle", listOf("Apps"), focused())
    }

    /** The same after a rotation gave keyboard focus back: the keyboard is still in use. */
    @Test fun afterARotationGaveFocusBackTheDefaultFocusIsAndroids() {
        touchMode(true)
        press(KeyEvent.KEYCODE_TAB)
        newWindowOutsideTouchMode()
        assertEquals("focus is back on Apps", listOf("Apps"), focused())
        compose.runOnUiThread { compose.activity.window.decorView.findFocus().clearFocus() }
        compose.waitForIdle()
        assertEquals("one item has focus: " + focused(), 1, focused().size)
    }

    /** Once a key was used, focus that goes away is given out again by Android, as before. */
    @Test fun afterAKeyTheDefaultFocusIsAndroids() {
        touchMode(true)
        press(KeyEvent.KEYCODE_TAB)
        press(KeyEvent.KEYCODE_TAB)
        compose.runOnUiThread { compose.activity.window.decorView.findFocus().clearFocus() }
        compose.waitForIdle()
        assertEquals("one item has focus: " + focused(), 1, focused().size)
    }
}

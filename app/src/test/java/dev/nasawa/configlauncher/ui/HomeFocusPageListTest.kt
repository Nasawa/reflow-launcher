package dev.nasawa.configlauncher.ui

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.view.View
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.MainActivity
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * #459: with TalkBack on, picking a page from the page list lands focus on the page label, a stable chrome stop, not on
 * the first item of the page it switched to (a folder, on the device).
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class HomeFocusPageListTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val seed = HomeScreenSeed.rule(
        pageItems = listOf(HomeScreenSeed.app("a-a", "AppA", 0, 2, HomeScreenSeed.ABSENT)),
        page2Items = listOf(HomeScreenSeed.folder("f-p2", "P2Folder", 0, 0), HomeScreenSeed.app("a-p2", "P2App", 1, 0, HomeScreenSeed.ABSENT)),
        extraPages = 1,
    )
    @get:Rule val chain: RuleChain = RuleChain.outerRule(seed).around(compose)

    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var home: View

    @Before fun talkBackOn() {
        val am = ctx.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        shadowOf(am).setEnabled(true)
        shadowOf(am).setTouchExplorationEnabled(true)
        shadowOf(am).setEnabledAccessibilityServiceList(listOf(AccessibilityServiceInfo()))
        compose.activityRule.scenario.recreate()
        compose.waitForIdle()
        home = compose.onRoot().fetchSemanticsNode().root as View
    }

    /** Read from the root as it is now: opening the page list adds a window, and the home view is looked up again after it closes. */
    @Test fun pickingAPageFromThePageListFocusesThePageLabel() {
        compose.onNode(hasContentDescription("page 1 of 2", substring = true)).performClick()
        compose.waitForIdle()
        // Frame by frame on the fake clock, so the sheet's close and the page turn finish in the order they do on a device.
        compose.mainClock.autoAdvance = false
        compose.onAllNodes(hasContentDescription("page 2 of 2", substring = true))[0].performClick()
        val labelBounds = { compose.onNode(hasContentDescription("page 2 of 2", substring = true)).fetchSemanticsNode().boundsInRoot }
        // The accessibility tree is read once per frame (it is rebuilt on a query), until TalkBack has a focus or the frames run out.
        var info: AccessibilityNodeInfo? = null
        var frames = 0
        while (info == null && frames++ < 120) {
            compose.mainClock.advanceTimeByFrame(); Thread.sleep(2)
            info = (compose.onRoot().fetchSemanticsNode().root as View).accessibilityNodeProvider!!.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)
        }
        assertNotNull("TalkBack has focus after the page switch", info)
        val label = labelBounds()
        val got = android.graphics.Rect().also(info!!::getBoundsInScreen)
        val loc = IntArray(2).also(home::getLocationOnScreen)
        assertTrue("TalkBack focus ($got) is the page label ($label), not the first item of page 2",
            got.contains(Math.round(label.center.x) + loc[0], Math.round(label.center.y) + loc[1]) && got.width() < 300)
    }
}

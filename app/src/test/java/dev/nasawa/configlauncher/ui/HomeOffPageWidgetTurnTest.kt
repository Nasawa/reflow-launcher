package dev.nasawa.configlauncher.ui

import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.MainActivity
import dev.nasawa.configlauncher.hosted.LongPressHostView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * #458 / #461 nit: HomeScreen passes `onPage = index == pager.settledPage`. During a turn the incoming page is
 * composed, and its hosted widget must be hidden from TalkBack until the page has settled (`onPage = true` would
 * leave it AUTO mid-swipe).
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class HomeOffPageWidgetTurnTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val seed = HomeScreenSeed.rule(
        pageItems = listOf(HomeScreenSeed.app("a-a", "AppA", 0, 0, HomeScreenSeed.ABSENT)),
        page2Items = listOf(HomeScreenSeed.app("a-p2", "P2App", 0, 1, HomeScreenSeed.ABSENT)),
        extraPages = 1, hostedProvider = true, boundWidget = "w-gal" to 7,
        extraElements = listOf(HomeScreenSeed.widget("w-gal", 0, 0, 2, 1, page = "p2")),
    )
    @get:Rule val chain: RuleChain = RuleChain.outerRule(seed).around(compose)

    private fun hosts(): List<LongPressHostView> {
        fun find(v: View): List<LongPressHostView> =
            if (v is LongPressHostView) listOf(v) else (v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { find(g.getChildAt(it)) } }.orEmpty()
        return find(compose.activity.window.decorView)
    }

    @Test fun aPageTwoWidgetIsHiddenFromTalkBackUntilThePageSettles() {
        compose.waitForIdle()
        assertTrue("page 2's widget is not composed at rest on page 1", hosts().isEmpty())
        compose.mainClock.autoAdvance = false
        // Hold a mid-swipe so the incoming page is composed while settledPage is still 0.
        compose.onRoot().performTouchInput { down(percentOffset(0.8f, 0.5f)); moveBy(androidx.compose.ui.geometry.Offset(-width * 0.45f, 0f)) }
        var mid: LongPressHostView? = null
        var frames = 0
        while (mid == null && frames++ < 40) {
            compose.mainClock.advanceTimeByFrame(); Thread.sleep(2)
            mid = hosts().singleOrNull()
        }
        assertNotNull("the incoming widget is composed mid-turn", mid)
        assertEquals("hidden until settled", View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, mid!!.importantForAccessibility)
        compose.onRoot().performTouchInput { moveBy(androidx.compose.ui.geometry.Offset(-width * 0.4f, 0f)); up() }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        val settled = hosts().singleOrNull()
        assertNotNull("the widget stays composed once page 2 has settled", settled)
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO, settled!!.importantForAccessibility)
    }
}

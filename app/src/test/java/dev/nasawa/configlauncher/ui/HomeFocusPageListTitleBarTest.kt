package dev.nasawa.configlauncher.ui

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.view.View
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.MainActivity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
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
 * #459 with a title bar: there is no page-label node, so the PAGE stop is the title bar's first `{page}` button
 * (the same #443 order: the page itself, before the dots). TalkBack lands there after a page-list pick, at the top
 * of the screen, not on the dots at the bottom.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class HomeFocusPageListTitleBarTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val bar = Json.parseToJsonElement(
        """{"id":"t-main","type":"titleBar","anchor":"top","content":{"slots":{"start":"{page}","center":"{time}","end":"{date}"}},"style":{"size":"large","color":"light"}}"""
    ) as JsonObject
    private val seed = HomeScreenSeed.rule(
        pageItems = listOf(HomeScreenSeed.app("a-a", "AppA", 0, 2, HomeScreenSeed.ABSENT)),
        page2Items = listOf(HomeScreenSeed.folder("f-p2", "P2Folder", 0, 0), HomeScreenSeed.app("a-p2", "P2App", 1, 0, HomeScreenSeed.ABSENT)),
        extraPages = 1, extraElements = listOf(bar),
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

    @Test fun pickingAPageLandsTalkBackOnTheTitleBarPageButton() {
        val listPages = ctx.getString(dev.nasawa.configlauncher.R.string.pages_action)
        val offered = compose.onAllNodes(SemanticsMatcher("offers $listPages") { n ->
            n.config.getOrNull(SemanticsActions.CustomActions)?.any { it.label == listPages } == true
        }, useUnmergedTree = true).fetchSemanticsNodes()
        val node = offered.first()
        val action = node.config.getOrNull(SemanticsActions.CustomActions)!!.first { it.label == listPages }
        compose.runOnUiThread { action.action() }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        compose.onAllNodes(hasContentDescription("page 2 of 2", substring = true))[0].performClick()
        val targetBounds = { compose.onNode(hasContentDescription("Page 2, Pages")).fetchSemanticsNode().boundsInRoot }
        var info: AccessibilityNodeInfo? = null
        var frames = 0
        while (info == null && frames++ < 120) {
            compose.mainClock.advanceTimeByFrame(); Thread.sleep(2)
            info = (compose.onRoot().fetchSemanticsNode().root as View).accessibilityNodeProvider!!.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)
        }
        assertNotNull("TalkBack has focus after the page switch", info)
        val target = targetBounds()
        val got = android.graphics.Rect().also(info!!::getBoundsInScreen)
        val loc = IntArray(2).also(home::getLocationOnScreen)
        assertTrue("TalkBack focus ($got) is the title bar page button ($target) at the top, not the dots",
            got.contains(Math.round(target.center.x) + loc[0], Math.round(target.center.y) + loc[1]) &&
                target.top < 400)
    }
}

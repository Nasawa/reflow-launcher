package dev.nasawa.configlauncher.ui

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.view.View
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.MainActivity
import dev.nasawa.configlauncher.R
import org.junit.Assert.assertEquals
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
 * #455: with TalkBack on, removing the only item on a single untitled page (no label, no dots) sends focus to the top
 * bar's first button (`Apps`), the last step of the #443 order, not to wherever TalkBack starts at the top of home.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class HomeFocusSingleUntitledPageTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val seed = HomeScreenSeed.rule(pageItems = emptyList())
    @get:Rule val chain: RuleChain = RuleChain.outerRule(seed).around(compose)

    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()
    private val card = "Agent usage, widget"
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

    private fun labels(n: androidx.compose.ui.semantics.SemanticsNode): List<String> =
        listOfNotNull(n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" "),
            n.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }) + n.children.flatMap(::labels)

    @Test fun removingTheOnlyItemOnASingleUntitledPageGoesToApps() {
        val remove = ctx.getString(R.string.action_remove_home)
        compose.mainClock.autoAdvance = false
        val node = compose.onAllNodes(SemanticsMatcher("offers remove") { n ->
            n.config.getOrNull(SemanticsActions.CustomActions)?.any { it.label == remove } == true && labels(n).any { card in it }
        }, useUnmergedTree = true).fetchSemanticsNodes().first()
        val action: CustomAccessibilityAction = node.config.getOrNull(SemanticsActions.CustomActions)!!.first { it.label == remove }
        compose.runOnUiThread { action.action() }
        var frames = 0
        while (compose.onAllNodes(SemanticsMatcher("card") { n -> labels(n).any { card in it } }, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() && frames++ < 600) {
            compose.mainClock.advanceTimeByFrame(); Thread.sleep(2)
        }
        assertTrue("the card was removed", frames < 600)
        repeat(FOCUS_RESTORE_FRAMES + 4) { compose.mainClock.advanceTimeByFrame() }
        val info = home.accessibilityNodeProvider!!.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)
        assertNotNull("TalkBack has focus somewhere", info)
        val got = android.graphics.Rect().also(info!!::getBoundsInScreen)
        val loc = IntArray(2).also(home::getLocationOnScreen)
        val apps = compose.onAllNodes(androidx.compose.ui.test.hasText(ctx.getString(R.string.apps))).fetchSemanticsNodes().single().boundsInRoot
        // The focused node is Apps' touch target (padded to 48 dp), so its centre is what identifies it.
        val cx = Math.round(apps.center.x) + loc[0]; val cy = Math.round(apps.center.y) + loc[1]
        assertTrue("TalkBack focus is on Apps (was $got, Apps is at $apps)", got.contains(cx, cy) && got.width() < 300)
    }
}

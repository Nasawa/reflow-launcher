package dev.nasawa.configlauncher.ui

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Dialog
import android.content.Context
import android.view.View
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.MainActivity
import dev.nasawa.configlauncher.R
import androidx.compose.ui.semantics.CustomAccessibilityAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import androidx.compose.ui.test.filter
import androidx.compose.ui.test.onFirst
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/**
 * #439 / Grace's #441 note: closing the consent prompt a `Needs your OK` tile opened returns TalkBack focus to that
 * tile, however the prompt closes. Dropping the focus capture in `onTile` leaves focus at the top of home.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class HomeConsentFocusReturnTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val seed = HomeScreenSeed.rule(
        pageItems = listOf(
            HomeScreenSeed.folder("f-folder", "Folder", 0, 0),
            HomeScreenSeed.app("a-b", "AppB", 1, 0, HomeScreenSeed.ABSENT),
            HomeScreenSeed.app("a-a", "AppA", 0, 1, HomeScreenSeed.ABSENT),
            HomeScreenSeed.app("a-c", "AppC", 1, 2, HomeScreenSeed.ABSENT),
        ),
        extraElements = listOf(HomeScreenSeed.consentCard("w-ok", 0, 3)),
    )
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
        focusHomeForA11yTests(compose.activity)
    }

    private fun talkBackFocus(): String? {
        val info = home.accessibilityNodeProvider!!.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY) ?: return null
        (info.contentDescription ?: info.text)?.let { return it.toString() }
        val r = android.graphics.Rect().also(info::getBoundsInScreen)
        val loc = IntArray(2).also(home::getLocationOnScreen)
        return compose.onAllNodes(SemanticsMatcher("has a label") { n ->
            n.config.getOrNull(SemanticsProperties.Text) != null && n.boundsInRoot.let { b ->
                kotlin.math.abs(b.left + loc[0] - r.left) <= 1 && kotlin.math.abs(b.top + loc[1] - r.top) <= 1 &&
                    kotlin.math.abs(b.right + loc[0] - r.right) <= 1 && kotlin.math.abs(b.bottom + loc[1] - r.bottom) <= 1
            }
        }).fetchSemanticsNodes().firstOrNull()?.config?.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text } ?: "?$r"
    }

    private fun labels(n: androidx.compose.ui.semantics.SemanticsNode): List<String> =
        listOfNotNull(n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" "),
            n.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }) + n.children.flatMap(::labels)

    /** Runs [label] (a TalkBack custom action) on the stop named [name]: the node that offers it and shows the name. */
    private fun doAction(name: String, label: String) {
        val node = compose.onAllNodes(SemanticsMatcher("offers $label") { n ->
            n.config.getOrNull(SemanticsActions.CustomActions)?.any { it.label == label } == true && labels(n).any { name in it }
        }, useUnmergedTree = true).fetchSemanticsNodes().first()
        val action: CustomAccessibilityAction = node.config.getOrNull(SemanticsActions.CustomActions)!!.first { it.label == label }
        compose.runOnUiThread { action.action() }
        compose.waitForIdle()
    }

    private fun gone(name: String) = compose.onAllNodes(SemanticsMatcher("named $name") { n -> labels(n).any { it == name || it == "$name, widget" } }, useUnmergedTree = true)
        .fetchSemanticsNodes().isEmpty()

    /** Frame by frame on the fake clock, so the Undo window (10 s) is not fast-forwarded past the restore. */
    private fun removeAndSettle(name: String) {
        compose.mainClock.autoAdvance = false
        doAction(name, ctx.getString(R.string.action_remove_home))
        var frames = 0
        while (!gone(name) && frames++ < 600) { compose.mainClock.advanceTimeByFrame(); Thread.sleep(2) }
        assertTrue("$name was removed", frames < 600)
        repeat(FOCUS_RESTORE_FRAMES + 4) { compose.mainClock.advanceTimeByFrame() }
    }

    private val tile = "Needs OK, widget, Needs your OK"

    private fun tileName(): String? = compose.onAllNodes(SemanticsMatcher("the consent tile") { n -> labels(n).any { it.startsWith("Needs OK") } }, useUnmergedTree = true)
        .fetchSemanticsNodes().firstOrNull()?.let { labels(it).firstOrNull { l -> l.startsWith("Needs OK") } }

    @Test fun closingTheConsentPromptReturnsToTheTile() {
        assertNotNull("the consent tile is on home", tileName())
        assertNotEquals("nothing has TalkBack's focus on the tile yet", tileName(), talkBackFocus())
        compose.onAllNodes(SemanticsMatcher("the consent tile, clickable") { n -> n.config.contains(SemanticsActions.OnClick) && labels(n).any { it.startsWith("Needs OK") } }, useUnmergedTree = true)
            .onFirst().performClick()
        compose.waitForIdle()
        assertTrue("the prompt is showing", ShadowDialog.getLatestDialog()?.isShowing == true)
        compose.runOnUiThread { ShadowDialog.getLatestDialog()!!.onBackPressed() }
        compose.waitForIdle()
        repeat(FOCUS_RESTORE_FRAMES + 4) { compose.waitForIdle() }
        assertEquals(tileName(), talkBackFocus())
    }
}

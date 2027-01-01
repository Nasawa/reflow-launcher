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
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.MainActivity
import dev.nasawa.configlauncher.R
import org.junit.Assert.assertEquals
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
 * #439: on the real HomeScreen with TalkBack on, closing a card's sheet or its Permissions page puts TalkBack focus
 * back on the card (its stop), however it closed: back, the scrim, an action, or Remove (a neighbour, since the card
 * is gone). Accessibility focus is read from the provider the way a screen reader reads it.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class HomeCardFocusReturnTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val seed = HomeScreenSeed.rule(
        pageItems = listOf(
            HomeScreenSeed.folder("f-folder", "Folder", 0, 0),
            HomeScreenSeed.app("a-b", "AppB", 1, 0, HomeScreenSeed.ABSENT),
            HomeScreenSeed.app("a-a", "AppA", 0, 1, HomeScreenSeed.ABSENT),
            HomeScreenSeed.app("a-c", "AppC", 1, 2, HomeScreenSeed.ABSENT),
        ),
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

    /**
     * What a screen reader has focused on home right now: the provider's accessibility-focused node, named by the
     * semantics node with the same bounds (a merged icon exposes its label through its children, not on the node info).
     */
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

    private fun openCardSheet() {
        assertNotEquals("nothing has TalkBack's focus on the card yet", card, talkBackFocus())
        compose.onNodeWithContentDescription(card, useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnLongClick)
        compose.waitForIdle()
        compose.onNodeWithText(ctx.getString(R.string.widget_action_permissions)).assertExists()
    }

    private fun back() {
        compose.runOnUiThread {
            val d: Dialog? = ShadowDialog.getLatestDialog()
            if (d != null && d.isShowing) d.onBackPressed() else compose.activity.onBackPressedDispatcher.onBackPressed()
        }
        compose.waitForIdle()
    }

    private fun assertBackOnTheCard() {
        assertEquals(card, talkBackFocus())
        val input = compose.onAllNodes(
            SemanticsMatcher("input-focused") { it.config.getOrNull(SemanticsProperties.Focused) == true },
            useUnmergedTree = true,
        ).fetchSemanticsNodes().map { n ->
            n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ") ?: "?"
        }
        assertTrue("keyboard focus back on the card, not $input", input.any { card in it })
    }


    @Test fun backFromTheSheetReturnsToTheCard() {
        openCardSheet()
        back()
        compose.onNodeWithText(ctx.getString(R.string.widget_action_permissions)).assertDoesNotExist()
        assertBackOnTheCard()
    }

    @Test fun theScrimReturnsToTheCard() {
        openCardSheet()
        compose.onNode(hasClickAction().and(SemanticsMatcher("scrim") { n ->
            n.config.getOrNull(SemanticsProperties.ContentDescription)?.any { it.contains("Close sheet", ignoreCase = true) || it.contains("Dismiss", ignoreCase = true) } == true
        })).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(ctx.getString(R.string.widget_action_permissions)).assertDoesNotExist()
        assertBackOnTheCard()
    }

    @Test fun anActionThatClosesTheSheetReturnsToTheCard() {
        openCardSheet()
        compose.onNodeWithText(ctx.getString(R.string.widget_action_reload)).performClick()
        compose.waitForIdle()
        assertBackOnTheCard()
    }

    private fun dialogShowing() = ShadowDialog.getLatestDialog()?.isShowing == true

    @Test fun permissionsFromTheSheetThenBackReturnsToTheCard() {
        openCardSheet()
        compose.onNodeWithText(ctx.getString(R.string.widget_action_permissions)).performClick()
        compose.waitForIdle()
        // The sheet is gone and the detail page is up; focus is not taken back from under it.
        compose.onNodeWithText(ctx.getString(R.string.widget_action_permissions)).assertDoesNotExist()
        assertTrue("the detail page is showing", dialogShowing())
        assertNotEquals(card, talkBackFocus())
        back()
        assertBackOnTheCard()
    }

    @Test fun thePermissionsActionOnTheCardThenBackReturnsToTheCard() {
        assertNotEquals(card, talkBackFocus())
        val node = compose.onNodeWithContentDescription(card, useUnmergedTree = true).fetchSemanticsNode()
        val action = node.config.getOrNull(SemanticsActions.CustomActions)!!.first { it.label == ctx.getString(R.string.widget_action_permissions) }
        compose.runOnUiThread { action.action() }
        compose.waitForIdle()
        assertTrue("the detail page is showing", dialogShowing())
        back()
        assertBackOnTheCard()
    }

    @Test fun removeSendsFocusToTheNextStopSinceTheCardIsGone() {
        openCardSheet()
        // Frame by frame on the fake clock: the removal's Undo window (10 s) must not be fast-forwarded past the restore.
        compose.mainClock.autoAdvance = false
        compose.onNodeWithText(ctx.getString(R.string.action_remove_home)).performClick()
        var frames = 0
        while (compose.onAllNodesWithContentDescription(card, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() && frames++ < 600) {
            compose.mainClock.advanceTimeByFrame(); Thread.sleep(2)
        }
        assertTrue("the card was removed", frames < 600)
        repeat(FOCUS_RESTORE_FRAMES + 4) { compose.mainClock.advanceTimeByFrame() }
        // Row-major, the stop after the card was AppA (0,1); never the dead card or the top of the window.
        assertEquals("AppA", talkBackFocus())
    }
}

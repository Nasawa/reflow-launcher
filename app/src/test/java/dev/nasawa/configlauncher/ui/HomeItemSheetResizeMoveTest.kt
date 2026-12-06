package dev.nasawa.configlauncher.ui

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.MainActivity
import dev.nasawa.configlauncher.R
import dev.nasawa.configlauncher.hosted.LongPressHostView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/**
 * #460 (§16.4, §16.7.3): `Resize` on the home item sheet of a card, a consent tile and an app widget, and `Move to…`
 * just before `Remove from home` when the sheet came from a keyboard (held Enter) or with TalkBack on. A touch sheet
 * keeps Move in `Edit layout`; its `Resize` enters edit mode with the element selected and its handles showing.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class HomeItemSheetResizeMoveTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val seed = HomeScreenSeed.rule(
        pageItems = listOf(
            HomeScreenSeed.folder("f-folder", "Folder", 0, 0),
            HomeScreenSeed.app("a-b", "AppB", 1, 0, HomeScreenSeed.ABSENT),
            HomeScreenSeed.app("a-a", "AppA", 0, 1, HomeScreenSeed.ABSENT),
        ),
        extraElements = listOf(HomeScreenSeed.consentCard("w-ok", 0, 3), HomeScreenSeed.widget("w-gal", 2, 2)),
        hostedProvider = true, boundWidget = "w-gal" to 7,
    )
    @get:Rule val chain: RuleChain = RuleChain.outerRule(seed).around(compose)

    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()
    private val card = "Agent usage, widget"
    private fun s(id: Int) = ctx.getString(id)

    private fun talkBack(on: Boolean) {
        val am = ctx.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        shadowOf(am).setEnabled(on); shadowOf(am).setTouchExplorationEnabled(on)
        shadowOf(am).setEnabledAccessibilityServiceList(if (on) listOf(AccessibilityServiceInfo()) else emptyList())
        compose.activityRule.scenario.recreate(); compose.waitForIdle()
    }

    private fun focusAndHoldEnter(desc: String) {
        val n = compose.onNodeWithContentDescription(desc, useUnmergedTree = true)
        compose.runOnIdle { n.fetchSemanticsNode().config[SemanticsActions.RequestFocus].action!!.invoke() }
        n.performKeyInput { keyDown(Key.Enter); advanceEventTime(1_000); keyUp(Key.Enter) }
        compose.waitForIdle()
    }

    private fun touchLong(desc: String) {
        compose.onNodeWithContentDescription(desc, useUnmergedTree = true).performSemanticsLong()
        compose.waitForIdle()
    }

    /** A touch long-press on a Compose tile: the node's pointer handler, not its accessibility action. */
    private fun androidx.compose.ui.test.SemanticsNodeInteraction.performSemanticsLong() =
        performTouchInput { longClick() }

    private fun shown(vararg ids: Int) = ids.map(::s)
    /** The sheet is the last window; a top-bar chip can share a row's text (`Review`), so take the lowest match. */
    private fun top(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().maxOf { it.boundsInRoot.top }
    private fun assertOrder(vararg texts: String) {
        val ys = texts.map { top(it) }
        assertEquals("rows read in order $texts at $ys", ys.sorted(), ys)
        assertEquals("distinct rows", ys.distinct(), ys)
    }
    private fun assertAbsent(text: String) = assertTrue("$text is not offered", compose.onAllNodesWithText(text).fetchSemanticsNodes().isEmpty())

    private fun hostView(): LongPressHostView? {
        fun find(v: View): LongPressHostView? = if (v is LongPressHostView) v else (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
        return find(compose.activity.window.decorView)
    }

    private fun keyboardFocus(): List<String> = compose.onAllNodes(
        SemanticsMatcher("input-focused") { it.config.getOrNull(SemanticsProperties.Focused) == true }, useUnmergedTree = true,
    ).fetchSemanticsNodes().map { n -> n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ") ?: "?" }

    // ---- live card

    @Test fun aHeldEnterOnACardAddsResizeAfterPermissionsAndMoveBeforeRemove() {
        focusAndHoldEnter(card)
        assertOrder(s(R.string.widget_action_permissions), s(R.string.menu_resize), s(R.string.widget_action_reload), s(R.string.action_edit_layout),
            s(R.string.a11y_move_to), s(R.string.action_remove_home))
    }

    @Test fun aTouchSheetOnACardHasResizeButNoMove() {
        touchLong(card)
        assertOrder(s(R.string.widget_action_permissions), s(R.string.menu_resize), s(R.string.widget_action_reload), s(R.string.action_edit_layout), s(R.string.action_remove_home))
        assertAbsent(s(R.string.a11y_move_to))
    }

    @Test fun touchResizeEntersEditModeWithTheCardSelectedAndItsHandlesShowing() {
        touchLong(card)
        compose.onNodeWithText(s(R.string.menu_resize)).performClick()
        compose.waitForIdle()
        assertTrue("edit mode: Done is showing", compose.onAllNodesWithText(s(R.string.done)).fetchSemanticsNodes().isNotEmpty())
        assertTrue("the card's resize handles are showing", compose.onAllNodes(SemanticsMatcher("handle") { n ->
            n.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("resize-") == true }, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
        assertTrue("no stepper sheet", compose.onAllNodes(hasText("Width", substring = true)).fetchSemanticsNodes().isEmpty())
    }

    @Test fun keyboardResizeOpensTheStepperSheetAndCancelReturnsFocusToTheCard() {
        focusAndHoldEnter(card)
        compose.onNodeWithText(s(R.string.menu_resize)).performClick()
        compose.waitForIdle()
        assertTrue("the Width/Height stepper sheet", compose.onAllNodesWithText(s(R.string.resize_done)).fetchSemanticsNodes().isNotEmpty())
        assertTrue("not edit mode", compose.onAllNodes(SemanticsMatcher("handle") { it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("resize-") == true }, useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        compose.onNodeWithText(s(R.string.cancel)).performClick()
        repeat(FOCUS_RESTORE_FRAMES + 4) { compose.waitForIdle() }
        assertTrue("keyboard focus is back on the card, not ${keyboardFocus()}", keyboardFocus().any { card in it })
    }

    @Test fun keyboardMoveToOpensTheMoveSheetAndCancelReturnsFocusToTheCard() {
        focusAndHoldEnter(card)
        compose.onNodeWithText(s(R.string.a11y_move_to)).performClick()
        compose.waitForIdle()
        assertTrue("the Move to… sheet is showing (not the item sheet)", compose.onAllNodesWithText(s(R.string.widget_action_permissions)).fetchSemanticsNodes().isEmpty())
        assertTrue("a Move dialog is up", ShadowDialog.getLatestDialog()?.isShowing == true)
        compose.runOnUiThread { ShadowDialog.getLatestDialog()!!.onBackPressed() }
        repeat(FOCUS_RESTORE_FRAMES + 4) { compose.waitForIdle() }
        assertTrue("keyboard focus is back on the card, not ${keyboardFocus()}", keyboardFocus().any { card in it })
    }

    @Test fun withTalkBackOnEvenATouchOpenedSheetGetsMoveAndResizeOpensTheStepper() {
        talkBack(true)
        compose.onNodeWithContentDescription(card, useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnLongClick)
        compose.waitForIdle()
        assertOrder(s(R.string.widget_action_permissions), s(R.string.menu_resize), s(R.string.widget_action_reload), s(R.string.action_edit_layout),
            s(R.string.a11y_move_to), s(R.string.action_remove_home))
        compose.onNodeWithText(s(R.string.menu_resize)).performClick()
        compose.waitForIdle()
        assertTrue("stepper sheet", compose.onAllNodesWithText(s(R.string.resize_done)).fetchSemanticsNodes().isNotEmpty())
    }

    // ---- consent tile

    @Test fun aConsentTileSheetHasResizeAfterReviewAndMoveOnlyFromTheKeyboard() {
        val tile = "Needs OK"
        // Touch: no Move.
        compose.onNode(SemanticsMatcher("consent tile") { n -> n.config.getOrNull(SemanticsProperties.ContentDescription)?.any { tile in it } == true }, useUnmergedTree = true)
            .performTouchInput { longClick() }
        compose.waitForIdle()
        assertOrder(s(R.string.widget_action_review), s(R.string.menu_resize), s(R.string.action_edit_layout), s(R.string.action_remove_home))
        assertAbsent(s(R.string.a11y_move_to))
    }

    @Test fun withTalkBackOnAConsentTileSheetGetsMoveBeforeRemoveAndResizeOpensTheStepper() {
        talkBack(true)
        compose.onNode(SemanticsMatcher("consent tile") { n -> n.config.getOrNull(SemanticsProperties.ContentDescription)?.any { "Needs OK" in it } == true }, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.OnLongClick)
        compose.waitForIdle()
        assertOrder(s(R.string.widget_action_review), s(R.string.menu_resize), s(R.string.action_edit_layout), s(R.string.a11y_move_to), s(R.string.action_remove_home))
        compose.onAllNodesWithText(s(R.string.menu_resize)).onFirst().performClick()
        compose.waitForIdle()
        assertTrue("stepper sheet", compose.onAllNodesWithText(s(R.string.resize_done)).fetchSemanticsNodes().isNotEmpty())
    }

    // ---- app widget

    @Test fun aKeyboardLongClickOnABoundWidgetAddsResizeAfterEditLayoutAndMoveBeforeRemove() {
        compose.waitForIdle()
        val host = assertNotNull_(hostView())
        compose.runOnUiThread { host.performLongClick() }
        compose.waitForIdle()
        assertOrder(s(R.string.action_edit_layout), s(R.string.menu_resize), s(R.string.a11y_move_to), s(R.string.action_remove_home))
    }

    @Test fun aTouchLongPressOnABoundWidgetHasResizeButNoMove() {
        compose.waitForIdle()
        val host = assertNotNull_(hostView())
        val t = android.os.SystemClock.uptimeMillis()
        compose.runOnUiThread {
            host.dispatchTouchEvent(android.view.MotionEvent.obtain(t, t, android.view.MotionEvent.ACTION_DOWN, 5f, 5f, 0))
            shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(host.timeoutMs + 100))
        }
        compose.waitForIdle()
        assertOrder(s(R.string.action_edit_layout), s(R.string.menu_resize), s(R.string.action_remove_home))
        assertAbsent(s(R.string.a11y_move_to))
    }

    private fun <T : Any> assertNotNull_(v: T?): T { assertNotNull("the widget host view is on screen", v); return v!! }

    private fun consentNode() = compose.onNode(SemanticsMatcher("consent tile") { n ->
        n.config.getOrNull(SemanticsProperties.ContentDescription)?.any { "Needs OK" in it } == true
    }, useUnmergedTree = true)

    private fun focusConsent() {
        val n = consentNode()
        compose.runOnIdle { n.fetchSemanticsNode().config[SemanticsActions.RequestFocus].action!!.invoke() }
    }

    private fun reviewPromptUp() = compose.onAllNodesWithText(s(R.string.consent_keep_off)).fetchSemanticsNodes().isNotEmpty() ||
        compose.onAllNodesWithText(s(R.string.consent_allow)).fetchSemanticsNodes().isNotEmpty()

    /** #460: a short Enter on a consent tile opens Review on key-up, not on key-down, so a hold can open the sheet instead. */
    @Test fun aShortEnterOnAConsentTileOpensReviewOnKeyUp() {
        focusConsent()
        val root = compose.activity.window.decorView
        val t = android.os.SystemClock.uptimeMillis()
        compose.runOnUiThread { root.dispatchKeyEvent(android.view.KeyEvent(t, t, android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_ENTER, 0)) }
        compose.waitForIdle()
        assertTrue("Review is not opened on key-down", !reviewPromptUp())
        assertAbsent(s(R.string.menu_resize))
        compose.runOnUiThread { root.dispatchKeyEvent(android.view.KeyEvent(t, t + 40, android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_ENTER, 0)) }
        compose.waitForIdle()
        assertTrue("Review opened on key-up", reviewPromptUp())
        assertAbsent(s(R.string.menu_resize))
    }

    @Test fun aHeldEnterOnAConsentTileOpensTheItemSheetNotReview() {
        focusConsent()
        consentNode().performKeyInput { keyDown(Key.Enter); advanceEventTime(1_000); keyUp(Key.Enter) }
        compose.waitForIdle()
        assertTrue("the Review prompt is not showing", !reviewPromptUp())
        assertOrder(s(R.string.widget_action_review), s(R.string.menu_resize), s(R.string.action_edit_layout),
            s(R.string.a11y_move_to), s(R.string.action_remove_home))
    }

    @Test fun theMenuKeyOpensTheSheetOnAConsentTile() {
        focusConsent()
        consentNode().performKeyInput { keyDown(Key.Menu); keyUp(Key.Menu) }
        compose.waitForIdle()
        assertTrue("the Review prompt is not showing", !reviewPromptUp())
        assertOrder(s(R.string.widget_action_review), s(R.string.menu_resize), s(R.string.action_edit_layout),
            s(R.string.a11y_move_to), s(R.string.action_remove_home))
    }

    @Test fun theMenuKeyOpensTheSheetOnACard() {
        val n = compose.onNodeWithContentDescription(card, useUnmergedTree = true)
        compose.runOnIdle { n.fetchSemanticsNode().config[SemanticsActions.RequestFocus].action!!.invoke() }
        n.performKeyInput { keyDown(Key.Menu); keyUp(Key.Menu) }
        compose.waitForIdle()
        assertOrder(s(R.string.widget_action_permissions), s(R.string.menu_resize), s(R.string.widget_action_reload), s(R.string.action_edit_layout),
            s(R.string.a11y_move_to), s(R.string.action_remove_home))
    }

    @Test fun theMenuKeyOpensTheSheetOnAnAppWidget() {
        compose.waitForIdle()
        val host = assertNotNull_(hostView())
        val t = android.os.SystemClock.uptimeMillis()
        compose.runOnUiThread {
            host.dispatchKeyEvent(android.view.KeyEvent(t, t, android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_MENU, 0))
            host.dispatchKeyEvent(android.view.KeyEvent(t, t + 40, android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_MENU, 0))
        }
        compose.waitForIdle()
        assertOrder(s(R.string.action_edit_layout), s(R.string.menu_resize), s(R.string.a11y_move_to), s(R.string.action_remove_home))
    }
}

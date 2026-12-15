package dev.nasawa.configlauncher.ui

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.ViewGroup
import android.widget.Button
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.MainActivity
import dev.nasawa.configlauncher.R
import dev.nasawa.configlauncher.hosted.LongPressHostView
import org.junit.After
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
 * #465: Cancel from `Resize` or `Move to…` on a hosted widget returns keyboard focus to the widget, not to the stop after
 * it. The widget sits between AppA and AppC, so a restore that falls through to the next stop lands on AppC.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class HomeHostedCancelFocusTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val seed = HomeScreenSeed.rule(
        pageItems = listOf(
            HomeScreenSeed.app("a-a", "AppA", 0, 0, HomeScreenSeed.ABSENT),
            HomeScreenSeed.app("a-c", "AppC", 0, 2, HomeScreenSeed.ABSENT),
        ),
        hostedProvider = true, boundWidget = "w-gal" to 7,
        extraElements = listOf(HomeScreenSeed.widget("w-gal", 0, 1, 2, 1)),
    )
    @get:Rule val chain: RuleChain = RuleChain.outerRule(seed).around(compose)

    private fun s(id: Int) = compose.activity.getString(id)

    private fun said(n: SemanticsNode): String =
        (n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ")
            ?: n.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }).orEmpty()

    private fun hostView(): LongPressHostView? {
        fun find(v: View): LongPressHostView? =
            if (v is LongPressHostView) v
            else (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
        return find(compose.onRoot().fetchSemanticsNode().root as View)
    }

    private fun focused(): String {
        val h = hostView()
        val f = h?.findFocus()
        if (f is Button) return f.text.toString()
        if (f != null && f === h) return "HOST"   // #515: the widget's own view
        return compose.onAllNodes(SemanticsMatcher("focused") { it.config.getOrNull(SemanticsProperties.Focused) == true })
            .fetchSemanticsNodes().joinToString("|") { said(it) }
    }

    private fun tab() {
        compose.onAllNodes(isRoot()).onFirst().performKeyInput { pressKey(Key.Tab) }
        compose.waitForIdle()
    }

    private fun focusTheWidget() {
        compose.waitForIdle()
        val host = hostView()
        assertNotNull("the widget is bound and its host view is on screen", host)
        for (t in listOf("B1", "B2")) host!!.addView(Button(compose.activity).apply { text = t; isFocusable = true })
        compose.waitForIdle()
        var n = 0
        while (focused() != "B1") { assertTrue("never reached B1 (${focused()})", n++ < 20); tab() }
    }

    private fun settle() = repeat(FOCUS_RESTORE_FRAMES + 4) { compose.waitForIdle() }

    @After fun clearHook() { restoreFocusSeen = null }

    @Test fun cancelFromResizeReturnsFocusToTheWidget() {
        focusTheWidget()
        compose.runOnUiThread { hostView()!!.performLongClick() }   // a keyboard long-click: the sheet with Resize
        compose.waitForIdle()
        compose.onNodeWithText(s(R.string.menu_resize)).performClick()
        compose.waitForIdle()
        assertTrue("the stepper sheet is up", compose.onAllNodesWithText(s(R.string.resize_done)).fetchSemanticsNodes().isNotEmpty())
        compose.onNodeWithText(s(R.string.cancel)).performClick()
        settle()
        // #515: focus given back to a hosted widget lands on the widget's own view, with TalkBack on or off.
        assertEquals("the widget keeps focus after Cancel", "HOST", focused())
    }

    @Test fun cancelFromMoveToReturnsFocusToTheWidget() {
        focusTheWidget()
        compose.runOnUiThread { hostView()!!.performLongClick() }
        compose.waitForIdle()
        compose.onNodeWithText(s(R.string.a11y_move_to)).performClick()
        compose.waitForIdle()
        assertTrue("a Move dialog is up", ShadowDialog.getLatestDialog()?.isShowing == true)
        compose.runOnUiThread { ShadowDialog.getLatestDialog()!!.onBackPressed() }
        settle()
        // #515: focus given back to a hosted widget lands on the widget's own view, with TalkBack on or off.
        assertEquals("the widget keeps focus after Cancel", "HOST", focused())
    }

    /** What a host view reports as its class (a plain FrameLayout): Compose's own nodes report View. */
    private val WIDGET_CLASS = "android.widget.FrameLayout"

    private fun talkBack() {
        val am = compose.activity.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        shadowOf(am).setEnabled(true); shadowOf(am).setTouchExplorationEnabled(true)
        shadowOf(am).setEnabledAccessibilityServiceList(listOf(AccessibilityServiceInfo()))
        compose.activityRule.scenario.recreate(); compose.waitForIdle()
    }

    private fun focusEvents(): Int {
        val am = compose.activity.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        return shadowOf(am).sentAccessibilityEvents.count { it.eventType == AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED && it.className == WIDGET_CLASS }
    }

    private fun hostAction(label: String) {
        val a = hostView()!!.a11yActions.first { it.first == label }.second
        compose.runOnUiThread { a() }
        compose.waitForIdle()
    }

    /** A clock-like widget: a clickable root with no button in it. */
    private fun addClockRoot() {
        compose.waitForIdle()
        hostView()!!.addView(View(compose.activity).apply { isClickable = true })
        compose.waitForIdle()
    }

    @Test fun talkBackCancelFromResizeFocusesTheWidgetItself() {
        talkBack()
        addClockRoot()
        hostAction(s(R.string.action_resize))
        val before = focusEvents()
        assertTrue("the stepper sheet is up", compose.onAllNodesWithText(s(R.string.resize_done)).fetchSemanticsNodes().isNotEmpty())
        compose.onNodeWithText(s(R.string.cancel)).performClick()
        settle()
        assertTrue("TalkBack was asked to focus the widget's own view", focusEvents() > before)
    }

    @Test fun talkBackCancelFromMoveToFocusesTheWidgetItself() {
        talkBack()
        addClockRoot()
        hostAction(s(R.string.a11y_move_to))
        val before = focusEvents()
        assertTrue("a Move dialog is up", ShadowDialog.getLatestDialog()?.isShowing == true)
        compose.runOnUiThread { ShadowDialog.getLatestDialog()!!.onBackPressed() }
        settle()
        assertTrue("TalkBack was asked to focus the widget's own view", focusEvents() > before)
    }

    @Test fun cancelFromResizeKeepsKeyboardFocusOnAClockLikeWidget() {
        compose.waitForIdle()
        addClockRoot()
        var n = 0
        while (hostView()!!.findFocus() == null) { assertTrue("never reached the widget (${focused()})", n++ < 20); tab() }
        compose.runOnUiThread { hostView()!!.performLongClick() }
        compose.waitForIdle()
        compose.onNodeWithText(s(R.string.menu_resize)).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(s(R.string.cancel)).performClick()
        settle()
        assertNotNull("the widget keeps keyboard focus (focus is on ${focused()})", hostView()!!.findFocus())
    }
}

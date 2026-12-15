package dev.nasawa.configlauncher.ui

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityManager
import android.widget.Button
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.MainActivity
import dev.nasawa.configlauncher.R
import dev.nasawa.configlauncher.hosted.LongPressHostView
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * #507: with TalkBack on, focus after a removal lands on the hosted widget's own view. The widget's view is only made
 * focusable while it holds that focus, so Shift+Tab back into the widget still enters its last control (#447).
 * The clock is the test's; no real clock.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class HomeFocus507TalkBackRemovalTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val seed = HomeScreenSeed.rule(
        pageItems = listOf(
            HomeScreenSeed.folder("f-folder", "Folder", 0, 0),
            HomeScreenSeed.app("a-b", "AppB", 1, 0, HomeScreenSeed.ABSENT),
            HomeScreenSeed.app("a-a", "AppA", 0, 1),
            HomeScreenSeed.app("a-c", "AppC", 1, 2),
        ),
        hostedProvider = true, boundWidget = "w-gal" to 7,
        extraElements = listOf(HomeScreenSeed.widget("w-gal", 2, 2)),
    )
    @get:Rule val chain: RuleChain = RuleChain.outerRule(seed).around(compose)
    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()


    private fun s(id: Int) = compose.activity.getString(id)

    private fun said(n: androidx.compose.ui.semantics.SemanticsNode): String =
        (n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ")
            ?: n.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }).orEmpty()

    private fun focused(): String {
        val h = hostView()
        val f = h?.findFocus()
        if (f is Button) return f.text.toString()
        if (f != null && f === h) return "HOST"
        return compose.onAllNodes(SemanticsMatcher("focused") { it.config.getOrNull(SemanticsProperties.Focused) == true })
            .fetchSemanticsNodes().joinToString("|") { said(it) }.ifEmpty { "(none)" }
    }

    private fun hostView(): LongPressHostView? {
        fun find(v: View): LongPressHostView? =
            if (v is LongPressHostView) v
            else (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
        return find(compose.activity.window.decorView)
    }

    private fun frame() { compose.mainClock.advanceTimeByFrame(); shadowOf(android.os.Looper.getMainLooper()).idle() }

    private fun tab(shift: Boolean = false) {
        compose.onAllNodes(isRoot()).onFirst().performKeyInput {
            if (shift) keyDown(Key.ShiftLeft)
            pressKey(Key.Tab)
            if (shift) keyUp(Key.ShiftLeft)
        }
        compose.waitForIdle()
        repeat(2) { frame() }
    }

    private fun enableTalkBack() {
        val am = ctx.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        shadowOf(am).setEnabled(true)
        shadowOf(am).setTouchExplorationEnabled(true)
        shadowOf(am).setEnabledAccessibilityServiceList(listOf(android.accessibilityservice.AccessibilityServiceInfo()))
        compose.activityRule.scenario.recreate()
        repeat(3) { frame() }
    }

    private fun addControls() {
        compose.waitForIdle()
        val host = hostView()
        assertNotNull("the widget is bound and its host view is on screen", host)
        for (t in listOf("B1", "B2", "B3")) host!!.addView(Button(compose.activity).apply { text = t; isFocusable = true })
        compose.waitForIdle()
    }

    private fun labels(n: androidx.compose.ui.semantics.SemanticsNode): List<String> =
        listOfNotNull(n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" "),
            n.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }) + n.children.flatMap(::labels)

    private fun removeViaTalkBackAction(desc: String) {
        val label = s(R.string.action_remove_home)
        val n = compose.onAllNodes(SemanticsMatcher("offers " + label) { x ->
            x.config.getOrNull(SemanticsActions.CustomActions)?.any { it.label == label } == true && labels(x).any { desc in it }
        }, useUnmergedTree = true).fetchSemanticsNodes().first()
        compose.runOnUiThread { n.config.getOrNull(SemanticsActions.CustomActions)!!.first { it.label == label }.action() }
        repeat(GONE_WAIT_FRAMES + FOCUS_RESTORE_FRAMES + 8) { frame(); Thread.sleep(2) }
    }

    @Test fun shiftTabFromTheDockEntersTheWidgetsLastControlAfterATalkBackRemoval() {
        enableTalkBack()
        addControls()
        compose.mainClock.autoAdvance = false
        val wasFocusable = hostView()!!.isFocusable
        removeViaTalkBackAction("AppC")
        assertEquals("focus lands on the widget's own view after the TalkBack removal", "HOST", focused())
        assertTrue("the host is focusable while it holds that focus", hostView()!!.isFocusable)
        val seen = mutableListOf<String>()
        repeat(4) { tab(); seen += focused() }
        assertEquals("Tab leaves the widget through its controls to the dock", listOf("B1", "B2", "B3", "DockApp, dock"), seen)
        assertFalse("the host is not focusable once it lost focus", hostView()!!.isFocusable)
        assertEquals("Shift+Tab from the dock enters the widget's last control", "B3", run { tab(shift = true); focused() })
        assertEquals("B2", run { tab(shift = true); focused() })
        assertEquals("B1", run { tab(shift = true); focused() })
    }

    /** #515: the same rule with TalkBack off: removal focus lands on the widget's own view, not on a control inside it. */
    @Test fun removalWithTalkBackOffAlsoLandsOnTheWidgetsOwnViewAndShiftTabEntersItsLastControl() {
        addControls()
        compose.mainClock.autoAdvance = false
        // Keyboard mode first, so input focus is restored with TalkBack off.
        tab()
        removeViaTalkBackAction("AppC")
        assertEquals("focus lands on the widget's own view after the removal with TalkBack off", "HOST", focused())
        val seen = mutableListOf<String>()
        repeat(4) { tab(); seen += focused() }
        assertEquals("Tab leaves the widget through its controls to the dock", listOf("B1", "B2", "B3", "DockApp, dock"), seen)
        assertFalse("the host is not focusable once it lost focus", hostView()!!.isFocusable)
        assertEquals("Shift+Tab from the dock enters the widget's last control", "B3", run { tab(shift = true); focused() })
    }
}

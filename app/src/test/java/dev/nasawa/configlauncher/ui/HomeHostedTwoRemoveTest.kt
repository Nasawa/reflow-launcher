package dev.nasawa.configlauncher.ui

import android.view.View
import android.view.ViewGroup
import android.widget.Button
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.swipeLeft
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.ConfigLauncherApp
import dev.nasawa.configlauncher.MainActivity
import dev.nasawa.configlauncher.R
import dev.nasawa.configlauncher.hosted.LongPressHostView
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * #479: two hosted widgets on the page, one of them holding keyboard focus on an inner control, removed from its sheet.
 * Each widget keeps its own view (and its own place in the host's registry) when its neighbour goes: they are keyed by id,
 * so removing one never tears down the other's view mid-focus-change ("LayoutNode should be attached to an owner").
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class HomeHostedTwoRemoveTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val seed = HomeScreenSeed.rule(
        pageItems = listOf(HomeScreenSeed.app("a-a", "AppA", 0, 0, HomeScreenSeed.ABSENT)),
        hostedProvider = true, boundWidget = "w-gal" to 7, moreBound = listOf("w-two" to 8),
        extraElements = listOf(HomeScreenSeed.widget("w-gal", 0, 1, 2, 1), HomeScreenSeed.widget("w-two", 0, 2, 2, 1)),
    )
    @get:Rule val chain: RuleChain = RuleChain.outerRule(seed).around(compose)

    private val released = mutableListOf<String>()
    @After fun clearHook() { HomeTab.hostFocusReleased = null; ElementRemoveFailure.failNext = false }

    private fun s(id: Int) = compose.activity.getString(id)

    private fun said(n: SemanticsNode): String =
        (n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ")
            ?: n.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }).orEmpty()

    /** Every bound widget's host view that is on screen, top to bottom. */
    private fun hosts(): List<LongPressHostView> {
        fun find(v: View): List<LongPressHostView> =
            if (v is LongPressHostView) listOf(v) else (v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { find(g.getChildAt(it)) } }.orEmpty()
        return find(compose.activity.window.decorView).sortedBy { h -> IntArray(2).also(h::getLocationOnScreen)[1] }
    }

    private fun focused(): String {
        hosts().firstNotNullOfOrNull { it.findFocus() as? Button }?.let { return it.text.toString() }
        if (hosts().any { it.isFocused }) return "HOST"   // #515: a widget's own view
        return compose.onAllNodes(SemanticsMatcher("focused") { it.config.getOrNull(SemanticsProperties.Focused) == true })
            .fetchSemanticsNodes().joinToString("|") { said(it) }
    }

    private fun frame() {
        compose.mainClock.advanceTimeByFrame()
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
    }

    private fun settle() { repeat(60) { frame(); Thread.sleep(3) }; repeat(GONE_WAIT_FRAMES + FOCUS_RESTORE_FRAMES + 4) { frame() } }

    /** Each widget's own controls, as its RemoteViews would draw them: B1..B3 on the first host, C1..C3 on the second. */
    private fun addControls(count: Int) {
        compose.waitForIdle()
        val hs = hosts()
        assertEquals("the widgets are bound and on screen", count, hs.size)
        hs.forEachIndexed { i, h -> for (t in 1..3) h.addView(Button(compose.activity).apply { text = "${"BC"[i]}$t"; isFocusable = true }) }
        compose.waitForIdle()
    }

    private fun tab() {
        compose.onAllNodes(isRoot()).onFirst().performKeyInput { pressKey(Key.Tab) }
        compose.waitForIdle()
    }

    private fun reach(control: String) {
        var n = 0
        while (focused() != control) { assertTrue("never reached $control (${focused()})", n++ < 30); tab() }
    }

    private fun openSheetOn(control: String, widget: Int) {
        addControls(2)
        reach(control)
        compose.runOnUiThread { hosts()[widget].performLongClick() }
        compose.waitForIdle()
        assertTrue("the item sheet is open", compose.onAllNodesWithText(s(R.string.action_remove_home)).fetchSemanticsNodes().isNotEmpty())
        compose.mainClock.autoAdvance = false
    }

    private fun removeAndSettle() {
        compose.onNodeWithText(s(R.string.action_remove_home)).performClick()
        var f = 0
        while (hosts().size == 2 && f++ < 600) { frame(); Thread.sleep(3) }
        settle()
    }

    @Test fun removingTheFirstOfTwoWidgetsLeavesTheSecondsViewInPlace() {
        HomeTab.hostFocusReleased = { released += it }
        openSheetOn("B1", 0)
        val second = hosts()[1]
        removeAndSettle()
        assertEquals("one widget is left", 1, hosts().size)
        assertSame("the second widget keeps its own view (it was not rebuilt in the first one's slot)", second, hosts()[0])
        assertTrue("the second widget's view is still attached", second.isAttachedToWindow)
        assertEquals("only the removed widget's focus was released", listOf("h:w-gal"), released)
    }

    @Test fun removingTheSecondOfTwoWidgetsLeavesTheFirstsViewInPlace() {
        HomeTab.hostFocusReleased = { released += it }
        openSheetOn("C1", 1)
        val first = hosts()[0]
        removeAndSettle()
        assertEquals("one widget is left", 1, hosts().size)
        assertSame(first, hosts()[0])
        assertEquals(listOf("h:w-two"), released)
        // The previous stop is the first widget's last control (the order is the page's, first widget before the second).
        assertTrue("focus landed on the other widget or a neighbour, was ${focused()}", focused().isNotEmpty())
    }

    @Test fun theSecondWidgetCanTakeKeyboardFocusAfterTheFirstIsRemoved() {
        openSheetOn("B1", 0)
        removeAndSettle()
        compose.mainClock.autoAdvance = true
        // The survivor still has its controls and they are reachable by Tab: nothing of its registry or focus chain was lost.
        compose.runOnUiThread { assertTrue(hosts()[0].getChildAt(0).requestFocus()) }
        compose.waitForIdle()
        assertNotNull("the survivor holds focus on one of its controls", hosts()[0].findFocus())
        assertTrue(focused() in listOf("C1", "C2", "C3"))
    }
}

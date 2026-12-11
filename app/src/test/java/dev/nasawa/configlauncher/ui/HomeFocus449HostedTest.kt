package dev.nasawa.configlauncher.ui

import android.view.View
import android.view.ViewGroup
import android.widget.Button
import androidx.compose.ui.input.key.Key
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
import androidx.compose.ui.test.pressKey
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.MainActivity
import dev.nasawa.configlauncher.hosted.LongPressHostView
import dev.nasawa.configlauncher.R
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * #449 (3): Remove from the hosted widget's sheet. A failed write leaves the widget and keeps focus on it; a widget that
 * is already gone counts as removed, and focus goes to a neighbour. Fake clock only.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class HomeFocus449HostedTest {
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

    @After fun clearHook() { ElementRemoveFailure.failNext = false }

    private fun s(id: Int) = compose.activity.getString(id)

    private fun said(n: androidx.compose.ui.semantics.SemanticsNode): String =
        (n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ")
            ?: n.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }).orEmpty()

    private fun focused(): String {
        (hostView()?.findFocus() as? Button)?.let { return it.text.toString() }
        return compose.onAllNodes(SemanticsMatcher("focused") { it.config.getOrNull(SemanticsProperties.Focused) == true })
            .fetchSemanticsNodes().joinToString("|") { said(it) }
    }

    private fun hostView(): LongPressHostView? {
        fun find(v: View): LongPressHostView? =
            if (v is LongPressHostView) v
            else (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
        return find(compose.activity.window.decorView)
    }

    /**
     * Guarded: advancing a frame while a removed widget's node is being disposed can hit the known intermittent
     * Robolectric Compose error ("LayoutNode should be attached to an owner"). Only that error is ignored.
     */
    private fun frame() {
        try {
            compose.mainClock.advanceTimeByFrame()
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        } catch (e: Throwable) {
            if (generateSequence(e) { it.cause }.none { it is IllegalStateException && it.message == "LayoutNode should be attached to an owner" }) throw e
        }
    }

    private fun openSheetOnB1() {
        compose.waitForIdle()
        val host = hostView()
        assertNotNull("the widget is bound and its host view is on screen", host)
        for (t in listOf("B1", "B2", "B3")) host!!.addView(Button(compose.activity).apply { text = t; isFocusable = true })
        compose.waitForIdle()
        var n = 0
        while (focused() != "B1") {
            assertTrue("never reached B1 (${focused()})", n++ < 20)
            compose.onAllNodes(isRoot()).onFirst().performKeyInput { pressKey(Key.Tab) }
            compose.waitForIdle()
        }
        compose.runOnUiThread { hostView()!!.performLongClick() }
        compose.waitForIdle()
        assertTrue("the item sheet is open", compose.onAllNodesWithText(s(R.string.action_remove_home)).fetchSemanticsNodes().isNotEmpty())
        compose.mainClock.autoAdvance = false
    }

    private fun settle() { repeat(60) { frame(); Thread.sleep(3) }; repeat(GONE_WAIT_FRAMES + FOCUS_RESTORE_FRAMES + 4) { frame() } }

    @Test fun failedRemoveFromTheHostedSheetKeepsFocusOnTheWidget() {
        openSheetOnB1()
        ElementRemoveFailure.failNext = true
        compose.onNodeWithText(s(R.string.action_remove_home)).performClick()
        settle()
        assertNotNull("the widget stays", hostView())
        assertTrue("focus stays on the widget, was ${focused()}", focused() in listOf("B1", "B2", "B3"))
    }

    @Test fun successfulRemoveFromTheHostedSheetStillGoesToANeighbour() {
        openSheetOnB1()
        compose.onNodeWithText(s(R.string.action_remove_home)).performClick()
        var f = 0
        while (hostView() != null && f++ < 600) {
            frame()
            Thread.sleep(3)
        }
        assertTrue("the widget was removed", hostView() == null)
        settle()
        assertEquals("AppC", focused())
    }
}

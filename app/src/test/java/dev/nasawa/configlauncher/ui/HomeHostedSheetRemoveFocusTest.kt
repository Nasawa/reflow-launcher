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
import androidx.compose.ui.test.pressKey
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.MainActivity
import dev.nasawa.configlauncher.R
import dev.nasawa.configlauncher.hosted.LongPressHostView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * #460 follow-up: removing a hosted widget from its own sheet marks the stop `.removing()`, the same
 * way the card path does, so focus goes to the previous stop in the #443 order (the widget is last
 * on the page; the dock is not a neighbour) without first trying the stop that just left.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class HomeHostedSheetRemoveFocusTest {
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

    private fun s(id: Int) = compose.activity.getString(id)

    private fun said(n: SemanticsNode): String =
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

    private fun addControls() {
        compose.waitForIdle()
        val host = hostView()
        assertNotNull("the widget is bound and its host view is on screen", host)
        for (t in listOf("B1", "B2", "B3")) host!!.addView(Button(compose.activity).apply { text = t; isFocusable = true })
        compose.waitForIdle()
    }

    private fun tab() {
        compose.onAllNodes(isRoot()).onFirst().performKeyInput { pressKey(Key.Tab) }
        compose.waitForIdle()
    }

    @After fun clearRestoreHook() { restoreFocusSeen = null }

    @Test fun removingAWidgetFromItsSheetLandsOnThePreviousStop() {
        val seen = mutableListOf<FocusReturn>()
        restoreFocusSeen = { seen += it }
        addControls()
        var n = 0
        while (focused() != "B1") {
            assertTrue("never reached B1 (${focused()})", n++ < 20)
            tab()
        }
        compose.runOnUiThread { hostView()!!.performLongClick() }
        compose.waitForIdle()
        assertTrue("the item sheet is open", compose.onAllNodesWithText(s(R.string.action_remove_home)).fetchSemanticsNodes().isNotEmpty())
        // Frame by frame on the fake clock: the removal's Undo window must not be fast-forwarded past the restore.
        compose.mainClock.autoAdvance = false
        compose.onNodeWithText(s(R.string.action_remove_home)).performClick()
        var frames = 0
        while (hostView() != null && frames++ < 600) {
            compose.mainClock.advanceTimeByFrame()
            Thread.sleep(2)
        }
        assertTrue("the widget was removed", hostView() == null)
        repeat(FOCUS_RESTORE_FRAMES + 4) { compose.mainClock.advanceTimeByFrame() }
        // Last stop on the page; #443 neighbours are next-first, then the ones before — AppC, not the dock.
        assertEquals("AppC", focused())
        // Once the host is gone, order() without removed=true already starts at AppC. Pin the mark itself.
        assertTrue(
            "Remove must mark the hosted stop .removing() (key=${seen.map { it.key + "=" + it.removed }})",
            seen.any { it.key == "h:w-gal" && it.removed },
        )
    }
}

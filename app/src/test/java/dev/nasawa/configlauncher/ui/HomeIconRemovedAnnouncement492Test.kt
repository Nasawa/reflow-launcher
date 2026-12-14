package dev.nasawa.configlauncher.ui

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.MainActivity
import dev.nasawa.configlauncher.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * #492 item 4 (Recheck 11): with TalkBack on, removing an icon from the keyboard (Menu, Remove from home, Enter) said nothing on the
 * A51, 3 of 3. The snackbar's live region fired while the item sheet's window was still closing and focus was moving, and TalkBack
 * dropped it. A card's removal (written off the main thread, so its snackbar arrives later) was read, 2 of 2.
 *  - The sheet's Remove, TalkBack on: the line is not a live region (so it is not read twice) and is announced once, after the sheet's
 *    window is gone and focus has had its frames.
 *  - The TalkBack action, a card, and TalkBack off keep the polite live region and announce nothing else (#457: no double read).
 * Robolectric records [AccessibilityEvent.TYPE_ANNOUNCEMENT]s; a live region's own event is not one, so "once" is the live region
 * (checked on the node) or one announcement, never both.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class HomeIconRemovedAnnouncement492Test {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val seed = HomeScreenSeed.rule(pageItems = listOf(HomeScreenSeed.app("a-a", "AppA", 0, 2, HomeScreenSeed.ABSENT)))
    @get:Rule val chain: RuleChain = RuleChain.outerRule(seed).around(compose)

    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()
    private val am get() = ctx.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
    private val removedAppA get() = ctx.getString(R.string.removed_element, "AppA")

    private fun talkBack(on: Boolean) {
        shadowOf(am).setEnabled(on)
        shadowOf(am).setTouchExplorationEnabled(on)
        shadowOf(am).setEnabledAccessibilityServiceList(if (on) listOf(AccessibilityServiceInfo()) else emptyList())
        compose.activityRule.scenario.recreate()
        compose.waitForIdle()
    }

    private fun said(n: SemanticsNode): String =
        (n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ")
            ?: n.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }).orEmpty()
    private fun focused(): String = compose.onAllNodes(SemanticsMatcher("focused") { it.config.getOrNull(SemanticsProperties.Focused) == true })
        .fetchSemanticsNodes().joinToString("|") { said(it) }
    private fun tabTo(name: String) {
        compose.waitForIdle()
        var n = 0
        while (focused() != name) {
            assertTrue("never reached $name (last was ${focused()})", n++ < 30)
            compose.onRoot().performKeyInput { pressKey(Key.Tab) }
            compose.waitForIdle()
        }
    }
    private fun settle() { repeat(FOCUS_RESTORE_FRAMES * 3 + GONE_WAIT_FRAMES / 10) { compose.waitForIdle() } }
    private fun announcements() = shadowOf(am).sentAccessibilityEvents
        .filter { it.eventType == AccessibilityEvent.TYPE_ANNOUNCEMENT }.flatMap { e -> e.text.map { it.toString() } }
    private fun removedAnnouncements() = announcements().filter { it == removedAppA }

    /** The snackbar's message nodes: text starting with `Removed`. */
    private fun removedNodes() = compose.onAllNodes(SemanticsMatcher("removed line") { n ->
        n.config.getOrNull(SemanticsProperties.Text)?.any { it.text.startsWith("Removed ") } == true }, useUnmergedTree = true).fetchSemanticsNodes()
    private fun liveRegionOnTheLine(): Boolean {
        // The live region is on the message node (an element snackbar) or on the snackbar around it (an icon's).
        fun live(n: SemanticsNode): Boolean = n.config.getOrNull(SemanticsProperties.LiveRegion) == LiveRegionMode.Polite
        fun up(n: SemanticsNode): Boolean = live(n) || (n.parent?.let(::up) ?: false)
        return removedNodes().any(::up)
    }

    private fun removeFromKeyboard() {
        tabTo("AppA")
        compose.onRoot().performKeyInput { pressKey(Key.Menu) }
        compose.waitForIdle()
        compose.onAllNodes(SemanticsMatcher("Remove from home") { said(it) == ctx.getString(R.string.action_remove_home) || it.config.getOrNull(SemanticsProperties.Text)?.any { t -> t.text == ctx.getString(R.string.action_remove_home) } == true })
            .fetchSemanticsNodes().size.let { assertTrue("the sheet is open (Remove from home is offered)", it > 0) }
        compose.onAllNodes(androidx.compose.ui.test.hasText(ctx.getString(R.string.action_remove_home))).onFirst().performClick()
    }

    private fun labels(n: SemanticsNode): List<String> =
        listOfNotNull(n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" "),
            n.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }) + n.children.flatMap(::labels)

    /** Frames by hand, the test's own clock: the removal and Undo hold run off the main thread, the announcement waits on frames. */
    private fun frames(n: Int) { repeat(n) { compose.mainClock.advanceTimeByFrame(); Thread.sleep(2) } }
    private fun untilTheLineIsUp() { var i = 0; while (removedNodes().isEmpty() && i++ < 600) frames(1); assertTrue("the removed line appeared", i < 600) }

    private fun removeFromTalkBackAction(name: String = "AppA") {
        val label = ctx.getString(R.string.action_remove_home)
        val node = compose.onAllNodes(SemanticsMatcher("offers remove") { n ->
            n.config.getOrNull(SemanticsActions.CustomActions)?.any { it.label == label } == true && labels(n).any { name in it }
        }, useUnmergedTree = true).fetchSemanticsNodes().first()
        val action: CustomAccessibilityAction = node.config.getOrNull(SemanticsActions.CustomActions)!!.first { it.label == label }
        compose.runOnUiThread { action.action() }
    }

    @Test fun aKeyboardRemoveWithTalkBackIsAnnouncedOnceAndNotAsALiveRegion() {
        talkBack(true)
        compose.mainClock.autoAdvance = false
        removeFromKeyboard()
        untilTheLineIsUp()
        frames(2)
        assertEquals("not said while the sheet's window and the focus move are still going", emptyList<String>(), removedAnnouncements())
        frames(FOCUS_RESTORE_FRAMES * 4)
        assertEquals("said once", listOf(removedAppA), removedAnnouncements())
        assertEquals("and the line is not also a live region (a second read)", false, liveRegionOnTheLine())
        frames(60)
        assertEquals("still once", 1, announcements().count { it.startsWith("Removed ") })
    }

    @Test fun theTalkBackActionKeepsTheLiveRegionAndAnnouncesNothingElse() {
        talkBack(true)
        compose.mainClock.autoAdvance = false
        removeFromTalkBackAction()
        untilTheLineIsUp()
        frames(FOCUS_RESTORE_FRAMES * 6)
        assertTrue("one polite live region says it", liveRegionOnTheLine())
        assertEquals("no second announcement", emptyList<String>(), announcements().filter { it.startsWith("Removed ") })
    }

    @Test fun aCardRemovalStillIsOnePoliteLiveRegionAndNoAnnouncement() {
        talkBack(true)
        compose.mainClock.autoAdvance = false
        removeFromTalkBackAction("Agent usage")
        untilTheLineIsUp()
        frames(FOCUS_RESTORE_FRAMES * 6)
        assertTrue("one polite live region says it", liveRegionOnTheLine())
        assertEquals("no second announcement (#457)", emptyList<String>(), announcements().filter { it.startsWith("Removed ") || it.endsWith(" removed.") })
    }

    @Test fun aKeyboardRemoveWithTalkBackOffKeepsTheLiveRegionAndSaysNothingElse() {
        talkBack(false)
        compose.mainClock.autoAdvance = false
        removeFromKeyboard()
        untilTheLineIsUp()
        frames(FOCUS_RESTORE_FRAMES * 6)
        assertTrue(liveRegionOnTheLine())
        assertEquals(emptyList<String>(), announcements().filter { it.startsWith("Removed ") })
    }

    @Test fun undoingBeforeTheAnnouncementCancelsIt() {
        talkBack(true)
        compose.mainClock.autoAdvance = false
        removeFromKeyboard()
        untilTheLineIsUp()
        compose.onAllNodes(androidx.compose.ui.test.hasText(ctx.getString(R.string.merge_undo))).onFirst().performClick()
        frames(FOCUS_RESTORE_FRAMES * 6)
        assertEquals("the removal was undone, so it is not announced", emptyList<String>(), removedAnnouncements())
    }
}

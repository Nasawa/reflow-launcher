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
 * #443 (the same class as #439): with TalkBack on, focus must not jump to the top of home after a stop is removed or a
 * Move to… / Resize… dialog is cancelled. One rule: the stop itself while it is there; once it is gone, the next stop
 * on its page, else the one before it, else the page itself (its label), else the top bar.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class HomeFocusFallbackTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val seed = HomeScreenSeed.rule(
        pageItems = listOf(
            HomeScreenSeed.folder("f-folder", "Folder", 0, 0, listOf(
                HomeScreenSeed.folderApp("a-in-1", "InOne", "x.folder.one"),
                HomeScreenSeed.folderApp("a-in-2", "InTwo", "x.folder.two"),
            )),
            HomeScreenSeed.app("a-b", "AppB", 1, 0, "x.absent.b"),
            HomeScreenSeed.app("a-a", "AppA", 0, 1, "x.absent.a"),
            HomeScreenSeed.app("a-c", "AppC", 1, 2, "x.absent.c"),
        ),
        extraPages = 1,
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

    @Test fun removingACardFromItsActionsGoesToTheNextStop() {
        removeAndSettle(card)
        assertEquals("AppA", talkBackFocus())
    }

    @Test fun removingAnIconGoesToTheNextStop() {
        removeAndSettle("AppA")
        assertEquals("AppC", talkBackFocus())
    }

    @Test fun removingTheLastStopOnAPageGoesToTheOneBefore() {
        removeAndSettle("AppC")
        assertEquals("AppA", talkBackFocus())
    }

    @Test fun cancellingMoveReturnsToTheCard() {
        doAction(card, ctx.getString(R.string.a11y_move_to))
        compose.onNodeWithText(ctx.getString(R.string.cancel)).performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText(ctx.getString(R.string.cancel)).assertCountEquals(0)
        repeat(FOCUS_RESTORE_FRAMES + 4) { compose.waitForIdle() }
        assertEquals(card, talkBackFocus())
    }

    @Test fun cancellingResizeReturnsToTheCard() {
        doAction(card, ctx.getString(R.string.action_resize))
        compose.onNodeWithText(ctx.getString(R.string.cancel)).performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText(ctx.getString(R.string.cancel)).assertCountEquals(0)
        repeat(FOCUS_RESTORE_FRAMES + 4) { compose.waitForIdle() }
        assertEquals(card, talkBackFocus())
    }

    @Test fun cancellingMoveOnAnIconReturnsToTheIcon() {
        doAction("AppA", ctx.getString(R.string.a11y_move_to))
        compose.onNodeWithText(ctx.getString(R.string.cancel)).performClick()
        compose.waitForIdle()
        repeat(FOCUS_RESTORE_FRAMES + 4) { compose.waitForIdle() }
        assertEquals("AppA", talkBackFocus())
    }

    /** #445: an icon says `Removed "…" from home.` (a polite live region) and offers Undo, as a folder or a card does; Undo brings it back. */
    @Test fun removingAnIconSaysRemovedAndOffersUndoWhichRestoresIt() {
        removeAndSettle("AppA")
        compose.onNodeWithText(ctx.getString(R.string.removed_element, "AppA")).assertExists()
        compose.onNodeWithText(ctx.getString(R.string.merge_undo)).performClick()
        var frames = 0
        while (gone("AppA") && frames++ < 600) { compose.mainClock.advanceTimeByFrame(); Thread.sleep(2) }
        assertTrue("AppA is back on home", !gone("AppA"))
        val app = compose.activity.application as dev.nasawa.configlauncher.ConfigLauncherApp
        val page = app.store.shownConfig().pages[0]
        assertEquals(listOf("f-folder", "a-b", "a-a", "a-c"), page.items.map { it.id })
        val restored = page.items.first { it.id == "a-a" }
        assertEquals("restored to the same cell", 0, restored.x)
        assertEquals(1, restored.y)
        val folder = page.items.filterIsInstance<dev.nasawa.configlauncher.model.FolderItem>().first { it.id == "f-folder" }
        assertEquals(listOf("a-in-1", "a-in-2"), folder.items.map { it.id })
        assertEquals(0, folder.x)
        assertEquals(0, folder.y)
    }

    /** #445: Undo of a folder brings back its cell and the apps inside it, not just the folder id. */
    @Test fun removingAFolderSaysRemovedAndUndoRestoresItsContentsAtTheSameCell() {
        removeAndSettle("Folder")
        compose.onNodeWithText(ctx.getString(R.string.removed_folder, "Folder")).assertExists()
        compose.onNodeWithText(ctx.getString(R.string.merge_undo)).performClick()
        var frames = 0
        while (gone("Folder") && frames++ < 600) { compose.mainClock.advanceTimeByFrame(); Thread.sleep(2) }
        assertTrue("Folder is back on home", !gone("Folder"))
        val page = (compose.activity.application as dev.nasawa.configlauncher.ConfigLauncherApp).store.shownConfig().pages[0]
        val folder = page.items.filterIsInstance<dev.nasawa.configlauncher.model.FolderItem>().first { it.id == "f-folder" }
        assertEquals(0, folder.x)
        assertEquals(0, folder.y)
        assertEquals(listOf("a-in-1", "a-in-2"), folder.items.map { it.id })
        assertEquals(listOf("InOne", "InTwo"), folder.items.map { it.label })
    }

    /**
     * Confirming Move to the same page (even a different cell) must not treat the icon as removed: focus stays
     * on it. Marking the return as `removed` would send focus to the next stop (AppC).
     */
    @Test fun confirmingMoveToTheSamePageKeepsFocusOnTheIcon() {
        doAction("AppA", ctx.getString(R.string.a11y_move_to))
        // Confirm the current cell on page 1: a same-page Move must not be marked `removed`.
        compose.onNodeWithText(ctx.getString(R.string.move_to_confirm)).performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText(ctx.getString(R.string.cancel)).assertCountEquals(0)
        repeat(FOCUS_RESTORE_FRAMES + 4) { compose.waitForIdle() }
        assertEquals("AppA", talkBackFocus())
        val item = (compose.activity.application as dev.nasawa.configlauncher.ConfigLauncherApp).store.shownConfig().pages[0].items.first { it.id == "a-a" }
        assertEquals(0, item.x)
        assertEquals(1, item.y)
    }
}

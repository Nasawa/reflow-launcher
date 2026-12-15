package dev.nasawa.configlauncher.ui

import android.content.Context
import android.os.Bundle
import android.view.View
import android.view.accessibility.AccessibilityManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.MainActivity
import dev.nasawa.configlauncher.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * #481: TalkBack swipe navigation reaches the Undo snackbar. On main the snackbar container had no traversal index, so it
 * defaulted to 0 and was read right after the top bar (portrait), and in landscape it sat inside the page column's group (1),
 * before the rail dock (2). It is now one traversal group at 3, right after the dock (2): dock, message, Undo, ×, then the
 * wrap to Apps. In landscape it overlays the bottom of the page column, outside the page column's group.
 * The order is read from the "traversal before" links Compose puts on the accessibility nodes, which is what TalkBack follows.
 * Robolectric; the clock is the test's (`mainClock.autoAdvance = false`, frames advanced by hand); no real clock.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class HomeSnackTraversal481Test {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val seed = HomeScreenSeed.rule(
        pageItems = listOf(
            HomeScreenSeed.app("a-a", "AppA", 0, 0, HomeScreenSeed.ABSENT),
            HomeScreenSeed.app("a-b", "AppB", 1, 0),
        ),
        extraElements = listOf(HomeScreenSeed.consentCard("w-ok", 0, 3)),
        dock = { m ->
            if ("nodock" in m.lowercase()) emptyList()
            else listOf(HomeScreenSeed.dockApp("d-1", "DockOne"), HomeScreenSeed.dockApp("d-2", "DockTwo"), HomeScreenSeed.dockApp("d-3", "DockThree"))
        },
        extraPages = 1,
    )
    @get:Rule val chain: RuleChain = RuleChain.outerRule(seed).around(compose)
    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()
    private fun s(id: Int) = ctx.getString(id)
    private val undoLabel get() = s(R.string.merge_undo)
    private val apps get() = s(R.string.apps)

    private fun frames(n: Int) { repeat(n) { compose.mainClock.advanceTimeByFrame(); shadowOf(android.os.Looper.getMainLooper()).idle() } }

    private fun enableTalkBack() {
        val am = ctx.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        shadowOf(am).setEnabled(true)
        shadowOf(am).setTouchExplorationEnabled(true)
        shadowOf(am).setEnabledAccessibilityServiceList(listOf(android.accessibilityservice.AccessibilityServiceInfo()))
        compose.activityRule.scenario.recreate()
        frames(3)
    }

    private fun labels(n: SemanticsNode): List<String> =
        listOfNotNull(n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" "),
            n.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }) + n.children.flatMap(::labels)

    private fun allNodes() = compose.onAllNodes(SemanticsMatcher("all") { true }, useUnmergedTree = true).fetchSemanticsNodes()

    private fun removeViaTalkBackAction(desc: String) {
        val label = s(R.string.action_remove_home)
        val n = compose.onAllNodes(SemanticsMatcher("offers $label") { x ->
            x.config.getOrNull(SemanticsActions.CustomActions)?.any { it.label == label } == true && labels(x).any { desc in it }
        }, useUnmergedTree = true).fetchSemanticsNodes().first()
        compose.runOnUiThread { n.config.getOrNull(SemanticsActions.CustomActions)!!.first { it.label == label }.action() }
        frames(GONE_WAIT_FRAMES + FOCUS_RESTORE_FRAMES + 8)
    }

    private fun snackShown() = compose.onAllNodesWithText(undoLabel, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private val beforeKey = "android.view.accessibility.extra.EXTRA_DATA_TEST_TRAVERSALBEFORE_VAL"

    /** TalkBack swipe order: the stops chained by their "traversal before" links, each named by its labels. */
    private fun swipeOrder(): List<String> {
        val v = compose.onRoot().fetchSemanticsNode().root as View
        val provider = v.accessibilityNodeProvider!!
        val sem = (allNodes() + compose.onAllNodes(SemanticsMatcher("all") { true }, useUnmergedTree = false).fetchSemanticsNodes()).associateBy { it.id }
        fun labelsUnder(n: SemanticsNode): List<String> {
            val own = (n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ")
                ?: n.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ")).orEmpty()
            val kids = n.children.sortedWith(compareBy({ it.boundsInRoot.top }, { it.boundsInRoot.left })).flatMap { labelsUnder(it) }
            return (if (own.isNotEmpty()) listOf(own) else emptyList()) + kids
        }
        fun said(id: Int): String = sem[id]?.let { labelsUnder(it).distinct().joinToString(" ") }.orEmpty()
        val next = mutableMapOf<Int, Int>()
        val hasPrev = mutableSetOf<Int>()
        for (id in sem.keys) {
            val info = provider.createAccessibilityNodeInfo(id) ?: continue
            val args = Bundle().apply { putString("android.view.accessibility.extra.EXTRA_DATA_REQUESTED", beforeKey) }
            provider.addExtraDataToAccessibilityNodeInfo(id, info, beforeKey, args)
            val n = info.extras.getInt(beforeKey, -1)
            if (n >= 0) { next[id] = n; hasPrev += n }
        }
        val start = next.keys.single { it !in hasPrev }
        val order = mutableListOf<String>()
        val seen = mutableSetOf<Int>()
        var cur: Int? = start
        while (cur != null && seen.add(cur)) { order += said(cur); cur = next[cur] }
        return order
    }

    private fun closestGroup(n: SemanticsNode): SemanticsNode {
        var cur: SemanticsNode? = n
        while (cur != null) {
            if (cur.config.getOrNull(SemanticsProperties.IsTraversalGroup) == true) return cur
            cur = cur.parent
        }
        error("no traversal group above node ${n.id}")
    }

    private fun snackGroup(): SemanticsNode {
        val undo = compose.onAllNodesWithText(undoLabel, useUnmergedTree = true).fetchSemanticsNodes().first()
        return closestGroup(undo)
    }

    /** The snackbar is a traversal group at 3, after the dock group at 2. */
    private fun assertSnackbarGroupAfterDock() {
        val g = snackGroup()
        assertTrue("snackbar container is a traversal group", g.config.getOrNull(SemanticsProperties.IsTraversalGroup) == true)
        assertEquals("snackbar group at 3", HOME_SNACKBAR_TRAVERSAL, g.config.getOrNull(SemanticsProperties.TraversalIndex) ?: 0f)
        assertTrue("after the dock (2)", HOME_SNACKBAR_TRAVERSAL > HOME_DOCK_TRAVERSAL)
    }

    private fun idx(order: List<String>, pred: (String) -> Boolean) = order.indexOfFirst(pred).also { assertTrue("missing in $order", it >= 0) }

    /**
     * dock (last dock item, or the page dots with no dock) -> message -> Undo -> ×, and × is the last stop, so the next swipe
     * wraps to the first stop (Apps).
     */
    private fun assertDockThenSnackbarThenWrapToApps(docked: Boolean) {
        // The traversal links settle a few frames after the removal; wait (bounded, on the test clock) until × is the last stop.
        var order = swipeOrder()
        var tries = 0
        while (tries++ < 60 && !(order.isNotEmpty() && order.last() == "✕")) { frames(1); order = swipeOrder() }
        val msg = idx(order) { it.startsWith("Removed") }
        val undo = idx(order) { it == undoLabel }
        val close = idx(order) { it == "✕" }
        assertEquals("message, Undo, × in a row: $order", msg + 1, undo)
        assertEquals("Undo then ×: $order", undo + 1, close)
        assertEquals("× is the last stop, so the next swipe wraps to the start: $order", order.lastIndex, close)
        assertTrue("the wrap lands on the top bar (Apps): $order", order.first() == apps || order[1] == apps)
        if (docked) {
            val last = idx(order) { it.startsWith("DockThree") }
            assertEquals("last dock item right before the message: $order", last + 1, msg)
        } else {
            assertFalse("no dock items: $order", order.any { ", dock" in it })
            // An empty dock still has its hint stop, read after the page dots; the snackbar follows it.
            val dots = idx(order) { it.startsWith("Page 1 of 2") }
            val hint = idx(order) { it.startsWith("Dock:") }
            assertEquals("no dock: the page dots then the empty-dock hint: $order", dots + 1, hint)
            assertEquals("no dock: the empty-dock hint right before the message: $order", hint + 1, msg)
        }
        // Nothing of the snackbar is read before the grid any more.
        val page = idx(order) { it.startsWith("Page 1, page 1 of 2") }
        assertTrue("snackbar after the page label: $order", msg > page)
    }

    private fun show(remove: String = "AppA") {
        compose.mainClock.autoAdvance = false
        enableTalkBack()
        removeViaTalkBackAction(remove)
        assertTrue("snackbar shown", snackShown())
    }

    @Test fun portraitBottomDockThenUndoThenDismissThenWrapToApps() {
        show()
        assertTrue("portrait has no rail", compose.onAllNodes(hasTestTag("dockRail")).fetchSemanticsNodes().isEmpty())
        assertSnackbarGroupAfterDock()
        assertDockThenSnackbarThenWrapToApps(docked = true)
    }

    @Test fun portraitWithNoDockUndoThenDismissAfterThePageDots() {
        show()
        assertSnackbarGroupAfterDock()
        assertDockThenSnackbarThenWrapToApps(docked = false)
    }

    @Test @Config(qualifiers = "w960dp-h600dp-land-xhdpi") fun landscapeRailWithNoDockUndoThenDismissAfterThePageDots() {
        show()
        assertTrue("landscape composes the rail", compose.onAllNodes(hasTestTag("dockRail")).fetchSemanticsNodes().isNotEmpty())
        assertSnackbarGroupAfterDock()
        assertDockThenSnackbarThenWrapToApps(docked = false)
    }

    @Test @Config(qualifiers = "w960dp-h600dp-land-xhdpi") fun landscapeRailDockThenUndoThenDismissThenWrapToApps() {
        show()
        assertTrue("landscape composes the rail", compose.onAllNodes(hasTestTag("dockRail")).fetchSemanticsNodes().isNotEmpty())
        assertSnackbarGroupAfterDock()
        // The snackbar group is outside the page column's group (1): no ancestor of it is a group at 1.
        var p = snackGroup().parent
        while (p != null) {
            assertFalse("snackbar not inside the page column group", p.config.getOrNull(SemanticsProperties.IsTraversalGroup) == true &&
                (p.config.getOrNull(SemanticsProperties.TraversalIndex) ?: 0f) == HOME_PAGER_TRAVERSAL)
            p = p.parent
        }
        assertDockThenSnackbarThenWrapToApps(docked = true)
    }

}

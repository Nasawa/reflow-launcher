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
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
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
 * #490 (a): removing a live card (the ElementUndoSnackbar path) puts the snackbar's stops in the same TalkBack swipe order as
 * removing an icon (#481): the last dock item, the Removed message, Undo, ×, then the wrap to Apps. On main the card's snackbar
 * is one merged node and × was read before Undo. Read from the "traversal before" links Compose puts on the accessibility nodes
 * (what TalkBack follows), in portrait and landscape, left to right and right to left. Robolectric; the test clock only.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class HomeSnackCardTraversal490Test {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val seed = HomeScreenSeed.rule(
        pageItems = listOf(HomeScreenSeed.app("a-a", "AppA", 0, 0, HomeScreenSeed.ABSENT)),
        dock = { listOf(HomeScreenSeed.dockApp("d-1", "DockOne"), HomeScreenSeed.dockApp("d-2", "DockTwo"), HomeScreenSeed.dockApp("d-3", "DockThree")) },
        extraPages = 1,
    )
    @get:Rule val chain: RuleChain = RuleChain.outerRule(seed).around(compose)
    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()
    private fun s(id: Int) = ctx.getString(id)
    private val undoLabel get() = s(R.string.merge_undo)
    private val apps get() = s(R.string.apps)
    private val card = "Agent usage"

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

    private fun removeCardViaTalkBackAction() {
        val label = s(R.string.action_remove_home)
        val n = compose.onAllNodes(SemanticsMatcher("offers $label") { x ->
            x.config.getOrNull(SemanticsActions.CustomActions)?.any { it.label == label } == true && labels(x).any { card in it }
        }, useUnmergedTree = true).fetchSemanticsNodes().first()
        compose.runOnUiThread { n.config.getOrNull(SemanticsActions.CustomActions)!!.first { it.label == label }.action() }
        var i = 0
        while (compose.onAllNodesWithText(undoLabel, useUnmergedTree = true).fetchSemanticsNodes().isEmpty() && i++ < 600) { frames(1); Thread.sleep(2) }
        assertTrue("the Undo snackbar of the removed card is shown", i < 600)
        frames(GONE_WAIT_FRAMES + FOCUS_RESTORE_FRAMES + 8)
    }

    private val beforeKey = "android.view.accessibility.extra.EXTRA_DATA_TEST_TRAVERSALBEFORE_VAL"

    /** TalkBack swipe order: the stops chained by their "traversal before" links, each named by what it says itself. */
    private fun swipeOrder(): List<String> {
        val v = compose.onRoot().fetchSemanticsNode().root as View
        val provider = v.accessibilityNodeProvider!!
        val sem = (allNodes() + compose.onAllNodes(SemanticsMatcher("all") { true }, useUnmergedTree = false).fetchSemanticsNodes()).associateBy { it.id }
        fun own(n: SemanticsNode) = (n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ")
            ?: n.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }).orEmpty()
        fun labelsUnder(n: SemanticsNode): List<String> {
            val kids = n.children.sortedWith(compareBy({ it.boundsInRoot.top }, { it.boundsInRoot.left })).flatMap { labelsUnder(it) }
            return (if (own(n).isNotEmpty()) listOf(own(n)) else emptyList()) + kids
        }
        fun said(id: Int): String = sem[id]?.let { n -> own(n).ifEmpty { labelsUnder(n).distinct().joinToString(" ") } }.orEmpty()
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

    private fun assertCardSnackbarOrder() {
        compose.mainClock.autoAdvance = false
        enableTalkBack()
        removeCardViaTalkBackAction()
        assertMessageUndoCloseAreSiblings()
        val order = swipeOrder()
        fun idx(pred: (String) -> Boolean) = order.indexOfFirst(pred).also { assertTrue("missing in $order", it >= 0) }
        val msg = idx { card in it && ", widget" !in it }
        val undo = idx { it == undoLabel }
        val close = idx { it == "✕" }
        assertEquals("message, Undo, × in a row: $order", msg + 1, undo)
        assertEquals("Undo then ×: $order", undo + 1, close)
        assertEquals("× is the last stop, so the next swipe wraps to the start: $order", order.lastIndex, close)
        assertTrue("the wrap lands on the top bar (Apps): $order", order.first() == apps || order[1] == apps)
        assertEquals("the last dock item is right before the message: $order", idx { it.startsWith("DockThree") } + 1, msg)
        // #492 item 3: no silent stop (a node with nothing to say) in the swipe chain, in particular none after ×.
        assertTrue("no silent stop in the swipe order: $order", order.none { it.isBlank() })
    }

    /**
     * Why the order above held on a device only after the fix: Compose links the stops in order either way, but TalkBack follows
     * those links between siblings only. A merged snackbar made the message the parent of Undo and ×, so TalkBack used the layout's
     * child order (× first), in a swipe and in the live-region announcement. The message, Undo and × are siblings now, and the
     * live region is the message alone, so it announces just that.
     */
    private fun assertMessageUndoCloseAreSiblings() {
        val merged = compose.onAllNodes(SemanticsMatcher("all") { true }, useUnmergedTree = false).fetchSemanticsNodes()
        val message = merged.single { n -> n.config.getOrNull(SemanticsProperties.Text)?.any { card in it.text } == true && n.config.contains(SemanticsProperties.LiveRegion) }
        val undo = merged.single { n -> n.config.getOrNull(SemanticsProperties.Text)?.any { it.text == undoLabel } == true && n.config.contains(SemanticsActions.OnClick) }
        val close = merged.single { n -> n.config.getOrNull(SemanticsProperties.Text)?.any { it.text == "✕" } == true && n.config.contains(SemanticsActions.OnClick) }
        assertEquals("message and Undo share a parent", message.parent?.id, undo.parent?.id)
        assertEquals("Undo and × share a parent", undo.parent?.id, close.parent?.id)
        assertTrue("the live region is the message alone, with no stops under it: ${message.children.map { labels(it) }}", message.children.isEmpty())
        assertEquals("Undo is still a custom action on the message", listOf(undoLabel),
            message.config.getOrNull(SemanticsActions.CustomActions).orEmpty().map { it.label })
        val liveRegionsWithStops = merged.filter { it.config.contains(SemanticsProperties.LiveRegion) && it.children.isNotEmpty() }
        assertTrue("no live region has Undo or × under it: ${liveRegionsWithStops.map { labels(it) }}", liveRegionsWithStops.none { n -> labels(n).any { it == undoLabel || it == "✕" } })
    }

    @Test fun portraitLeftToRight() = assertCardSnackbarOrder()
    @Test @Config(qualifiers = "w960dp-h600dp-land-xhdpi") fun landscapeLeftToRight() = assertCardSnackbarOrder()
    @Test @Config(qualifiers = "ar-rEG-ldrtl-w411dp-h891dp-port-xhdpi") fun portraitRightToLeft() = assertCardSnackbarOrder()
    @Test @Config(qualifiers = "ar-rEG-ldrtl-w960dp-h600dp-land-xhdpi") fun landscapeRightToLeft() = assertCardSnackbarOrder()
}

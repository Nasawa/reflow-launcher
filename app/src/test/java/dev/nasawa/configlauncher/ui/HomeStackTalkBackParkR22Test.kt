
package dev.nasawa.configlauncher.ui

import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import android.widget.Button
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.MainActivity
import dev.nasawa.configlauncher.hosted.LongPressHostView
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Recheck 21 slice 5: widget stack keyboard and TalkBack (widget-stacks.md §6, §7.3, §7.4, §7.5).
 * Page 1 ("usage") holds the seed card (2,0), a folder at (0,0), AppA and AppB at y=1, and a stack at (0,3) whose first
 * member is a bound hosted widget (m-host) and second a card (m-card), or a second bound widget in TwoHosted tests.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class HomeStackTalkBackParkR22Test {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val seed = HomeScreenSeed.rule(
        pageItems = listOf(
            HomeScreenSeed.folder("f-folder", "Folder", 0, 0),
            HomeScreenSeed.app("a-a", "AppA", 0, 1),
            HomeScreenSeed.app("a-b", "AppB", 1, 1),
        ),
        hostedProvider = true, boundWidget = "m-host" to 7, moreBound = listOf("m-host2" to 8, "m-host3" to 9, "m-host4" to 10),
        extraElementsFor = { name ->
            if ("TwoStacks" in name) listOf(
                Json.parseToJsonElement(
                    """{"id":"stack-1","type":"widgetStack","requires":8,"page":"usage","x":0,"y":3,"w":4,"h":1,"members":[
                      {"id":"m-host","type":"appWidget","content":{"provider":{"package":"com.example.gallery","class":".GalleryWidget"}}},
                      {"id":"m-host2","type":"appWidget","content":{"provider":{"package":"com.example.gallery","class":".GalleryWidget"}}}]} """) as JsonObject,
                Json.parseToJsonElement(
                    """{"id":"stack-2","type":"widgetStack","requires":8,"page":"usage","x":0,"y":4,"w":4,"h":1,"members":[
                      {"id":"m-card2","type":"card","requires":6,"title":"Other Card","layouts":{"4x2":[{"type":"text","text":"Other body"}]}},
                      {"id":"m-card3","type":"card","requires":6,"title":"Other Card 2","layouts":{"4x2":[{"type":"text","text":"Other body 2"}]}}]} """) as JsonObject,
            ) else {
            val second = if ("TwoHosted" in name)
                """{"id":"m-host2","type":"appWidget","content":{"provider":{"package":"com.example.gallery","class":".GalleryWidget"}}}"""
            else """{"id":"m-card","type":"card","requires":6,"title":"Stack Card","layouts":{"4x2":[{"type":"text","text":"Card body"}]}}"""
            listOf(Json.parseToJsonElement(
                """{"id":"stack-1","type":"widgetStack","requires":8,"page":"usage","x":0,"y":3,"w":4,"h":2,"members":[
                  {"id":"m-host","type":"appWidget","content":{"provider":{"package":"com.example.gallery","class":".GalleryWidget"}}},
                  $second]}""") as JsonObject)
            }
        },
    )
    @get:Rule val chain: RuleChain = RuleChain.outerRule(seed).around(compose)

    private val announced = mutableListOf<String>()
    private lateinit var amShadow: org.robolectric.shadows.ShadowAccessibilityManager
    @Before fun hook() {
        stackSwitchAnnounced = { announced += it }
        val am = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
            .getSystemService(android.content.Context.ACCESSIBILITY_SERVICE) as android.view.accessibility.AccessibilityManager
        amShadow = org.robolectric.Shadows.shadowOf(am)
        amShadow.setEnabled(true)
        amShadow.setTouchExplorationEnabled(true)
    }
    @After fun unhook() { stackSwitchAnnounced = null }

    private fun said(n: SemanticsNode): String =
        (n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ")
            ?: n.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }).orEmpty()

    private fun hosts(): List<LongPressHostView> {
        val out = ArrayList<LongPressHostView>()
        fun find(v: View) { if (v is LongPressHostView) out += v; if (v is ViewGroup) for (i in 0 until v.childCount) find(v.getChildAt(i)) }
        find(compose.activity.window.decorView)
        return out
    }

    private fun focused(): String {
        for (h in hosts()) {
            val f = h.findFocus()
            if (f is Button) return f.text.toString()
            if (f != null && f === h) return "HOST:" + (h.createAccessibilityNodeInfo().contentDescription ?: "")
        }
        return compose.onAllNodes(isFocused(), useUnmergedTree = true).fetchSemanticsNodes().joinToString("|") { n ->
            said(n).ifEmpty { "{" + n.id + " " + n.boundsInRoot.let { b -> b.left.toInt().toString() + "," + b.top.toInt().toString() + " " + b.width.toInt() + "x" + b.height.toInt() } + "}" }
        }
    }

    private fun addControls(h: LongPressHostView) {
        for (t in listOf("B1", "B2", "B3")) h.addView(Button(compose.activity).apply { text = t; isFocusable = true })
        compose.waitForIdle()
    }

    private fun host(): LongPressHostView {
        compose.waitForIdle()
        val h = hosts().firstOrNull()
        assertNotNull("the hosted member is bound and on screen", h)
        return h!!
    }

    private fun key(k: Key, shift: Boolean = false) {
        compose.onAllNodes(isRoot()).onFirst().performKeyInput {
            if (shift) keyDown(Key.ShiftLeft)
            pressKey(k)
            if (shift) keyUp(Key.ShiftLeft)
        }
        compose.waitForIdle()
    }

    private fun tabTo(want: (String) -> Boolean, label: String) {
        var n = 0
        while (!want(focused())) { assertTrue("Tab never reached " + label + " (last " + focused() + ")", n++ < 25); key(Key.Tab) }
    }

    private fun stackNode() = compose.onNode(hasContentDescription("widget stack", substring = true), useUnmergedTree = true)

    private fun dump() = compose.onAllNodes(SemanticsMatcher("all") { true }, useUnmergedTree = true).fetchSemanticsNodes().map { said(it) }.filter { it.isNotEmpty() }

    private fun sheetOpen() = compose.onAllNodes(hasText("Remove stack"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun stackDescriptions() = compose.onAllNodes(hasContentDescription("widget stack", substring = true), useUnmergedTree = true).fetchSemanticsNodes()

    /** 1: the active member's TalkBack node carries the stack description. */
    private fun rootProviderView(): View {
        fun find(v: View): View? {
            if (v.accessibilityNodeProvider != null && v.javaClass.name.contains("AndroidComposeView")) return v
            if (v is ViewGroup) for (i in 0 until v.childCount) find(v.getChildAt(i))?.let { return it }
            return null
        }
        return find(compose.activity.window.decorView) ?: compose.activity.window.decorView
    }

    private fun provider() = rootProviderView().accessibilityNodeProvider

    /** Every accessibility node: Compose semantics nodes (unmerged tree) plus hosted widget views. */
    private fun a11yNodes(): List<Pair<Int, android.view.accessibility.AccessibilityNodeInfo>> {
        val p = provider() ?: return emptyList()
        val out = ArrayList<Pair<Int, android.view.accessibility.AccessibilityNodeInfo>>()
        for (n in compose.onAllNodes(SemanticsMatcher("all") { true }, useUnmergedTree = true).fetchSemanticsNodes())
            p.createAccessibilityNodeInfo(n.id)?.let { out += n.id to it }
        return out
    }

    private fun label(info: android.view.accessibility.AccessibilityNodeInfo) = (info.contentDescription ?: info.text)?.toString().orEmpty()

    private fun a11yFocused(): android.view.accessibility.AccessibilityNodeInfo? =
        provider()?.findFocus(android.view.accessibility.AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)

    private fun setHostA11yFocus(h: LongPressHostView) {
        compose.runOnUiThread { h.performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null) }
        compose.waitForIdle()
    }

    private fun setA11yFocus(match: (String) -> Boolean): String {
        val hit = a11yNodes().firstOrNull { match(label(it.second)) }
        assertNotNull("no accessibility node matches; have " + a11yNodes().map { label(it.second) }, hit)
        val ok = provider()!!.performAction(hit!!.first, android.view.accessibility.AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
        compose.waitForIdle()
        assertTrue("could not put TalkBack focus on " + label(hit.second) + " (ok=" + ok + ")", a11yFocused()?.let { match(label(it)) } == true)
        return label(hit.second)
    }

    private fun runStackAction(name: String) {
        val hit = a11yNodes().firstOrNull { (_, i) -> i.actionList.any { it.label?.toString() == name } }
        assertNotNull("no node offers " + name + "; have " + a11yNodes().map { label(it.second) }, hit)
        val a = hit!!.second.actionList.first { it.label?.toString() == name }
        compose.runOnUiThread { provider()!!.performAction(hit.first, a.id, null) }
        compose.waitForIdle()
        compose.waitForIdle()
    }


    private fun a11yLabelNow(): String = a11yFocused()?.let { label(it) } ?: hosts().firstOrNull { it.isAccessibilityFocused }?.let { label(it.createAccessibilityNodeInfo()) }.orEmpty()

    private fun focusedBounds(): android.graphics.Rect? {
        val f = a11yFocused() ?: return null
        return android.graphics.Rect().also { f.getBoundsInScreen(it) }
    }

    private fun swipeStopNode(): SemanticsNode? =
        compose.onAllNodes(SemanticsMatcher("all") { true }, useUnmergedTree = true).fetchSemanticsNodes().firstOrNull {
            said(it).startsWith("Widget stack, ") && it.config.getOrNull(SemanticsProperties.TraversalIndex) == -1f
        }

    private fun onSwipeStop(): Boolean {
        val stop = swipeStopNode() ?: return false
        val b = focusedBounds() ?: return false
        val w = stop.boundsInRoot
        return kotlin.math.abs(b.width() - w.width) <= 2f && kotlin.math.abs(b.height() - w.height) <= 2f && a11yLabelNow().startsWith("Widget stack, ")
    }

    private fun onMember(): Boolean {
        val l = a11yLabelNow()
        if (hosts().any { it.isAccessibilityFocused }) return true
        return l.contains("widget stack", ignoreCase = true) && !l.startsWith("Widget stack, ")
    }

    private fun onFolderOrTop(): Boolean {
        val l = a11yLabelNow()
        return l == "Folder" || l.startsWith("Folder") || l == "App storage"
    }

    private fun settleFrames() {
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(300)
        compose.waitForIdle()
    }

    @After fun clearHooks() { stackContainerA11yParkFails = false }

    /** First Next widget after a fresh start, from a hosted member: TalkBack focus ends on the container swipe stop or the member. */
    @Test fun firstNextWidgetFromHostedMemberParksOnTheStackTwoHosted() {
        val h = host()
        setHostA11yFocus(h)
        val next = h.createAccessibilityNodeInfo().actionList.first { it.label?.toString() == "Next widget" }
        compose.runOnUiThread { h.performAccessibilityAction(next.id, null) }
        settleFrames()
        assertFalse("TalkBack focus fell to the folder or top of home, was " + a11yLabelNow(), onFolderOrTop())
        assertTrue("TalkBack focus parked on the container swipe stop or the member, was " + a11yLabelNow() + " bounds " + focusedBounds(), onSwipeStop() || onMember())
    }

    /** First Next widget after a fresh start, from a card member. */
    @Test fun firstNextWidgetFromCardMemberParksOnTheStack() {
        host()
        compose.onNodeWithContentDescription("Next widget, 1 of 2", useUnmergedTree = true).performClick()
        compose.waitForIdle()
        setA11yFocus { it.startsWith("Stack Card, widget stack, 2 of 2") }
        runStackAction("Next widget")
        settleFrames()
        assertFalse("TalkBack focus fell to the folder or top of home, was " + a11yLabelNow(), onFolderOrTop())
        assertTrue("TalkBack focus parked on the container swipe stop or the member, was " + a11yLabelNow(), onSwipeStop() || onMember())
    }

    /** When the container park is forced to fail, the fallback lands on the active member. */
    @Test fun forcedContainerParkFailureFallsBackToTheMemberTwoHosted() {
        val h = host()
        setHostA11yFocus(h)
        stackContainerA11yParkFails = true
        val next = h.createAccessibilityNodeInfo().actionList.first { it.label?.toString() == "Next widget" }
        compose.runOnUiThread { h.performAccessibilityAction(next.id, null) }
        settleFrames()
        assertFalse("fallback left TalkBack focus on the folder, was " + a11yLabelNow(), onFolderOrTop())
        assertFalse("container park was forced to fail, but focus is on the swipe stop", onSwipeStop())
        assertTrue("fallback landed on the member, was " + a11yLabelNow(), onMember())
    }

    /** The container swipe stop is immediately before the active hosted member in traversal. */
    @Test fun containerSwipeStopIsTraversedImmediatelyBeforeTheHostedMember() {
        val h = host()
        val stop = swipeStopNode()
        assertNotNull("container swipe stop exists", stop)
        // Grace #561: assert the link itself. The hosted member's traversalAfter target is the leaf's virtual id.
        val link = h.traversalAfterNode?.invoke()
        assertNotNull("hosted member has a traversalAfter link", link)
        assertEquals("traversalAfter points at the container swipe stop leaf", stop!!.id, link!!.second)
        assertTrue("traversalAfter is on the Compose view that owns the leaf", link.first === rootProviderView())
    }

    /** Card member: the swipe stop's traversal index places it before the member inside the stack. */
    @Test fun containerSwipeStopIsOrderedBeforeTheCardMember() {
        host()
        compose.onNodeWithContentDescription("Next widget, 1 of 2", useUnmergedTree = true).performClick()
        compose.waitForIdle()
        val stop = swipeStopNode()
        assertNotNull(stop)
        assertEquals(-1f, stop!!.config.getOrNull(SemanticsProperties.TraversalIndex))
        val member = compose.onAllNodes(hasContentDescription("widget stack", substring = true), useUnmergedTree = true).fetchSemanticsNodes()
            .first { said(it).startsWith("Stack Card, widget stack") }
        // Grace #561: compare the actual ordering inside the stack, not -1 against a default of 0.
        val parent = stop.parent ?: member.parent
        assertNotNull("stack container parent", parent)
        fun order(n: androidx.compose.ui.semantics.SemanticsNode): Float =
            n.config.getOrNull(SemanticsProperties.TraversalIndex) ?: 0f
        val kids = parent!!.children.sortedBy { order(it) }
        fun indexOf(id: Int): Int {
            val direct = kids.indexOfFirst { it.id == id }
            if (direct >= 0) return direct
            return kids.indexOfFirst { k ->
                fun has(n: androidx.compose.ui.semantics.SemanticsNode): Boolean = n.id == id || n.children.any { has(it) }
                has(k)
            }
        }
        val stopAt = indexOf(stop.id)
        val memberAt = indexOf(member.id)
        assertTrue("swipe stop is a child of the stack, at " + stopAt, stopAt >= 0)
        assertTrue("card member is inside the stack, at " + memberAt, memberAt >= 0)
        assertTrue("swipe stop (" + stopAt + ", index " + order(stop) + ") comes before the card member (" + memberAt + ", index " + order(member) + ")", stopAt < memberAt)
        assertTrue("swipe stop traversal index " + order(stop) + " is before the card member's " + order(member), order(stop) < order(member))
    }

    /** Grace #561 P9: once the swipe stop has landed, the park retries stop instead of running all four passes. */
    @Test fun parkRetriesStopOnceTheSwipeStopHasLandedTwoHosted() {
        var requests = 0
        stackSwipeStopParkRequests = { requests++ }
        try {
            val h = host()
            setHostA11yFocus(h)
            val next = h.createAccessibilityNodeInfo().actionList.first { it.label?.toString() == "Next widget" }
            compose.runOnUiThread { h.performAccessibilityAction(next.id, null) }
            settleFrames()
            assertTrue("parked on the swipe stop, was " + a11yLabelNow(), onSwipeStop())
            assertTrue("retries stop once the leaf landed, requests=" + requests, requests in 1..2)
        } finally {
            stackSwipeStopParkRequests = null
        }
    }

    /**
     * Grace #561: the container park fails, and during the 200 ms wait the user moves TalkBack focus to the folder.
     * The fallback must not pull focus back to the member.
     */
    @Test fun fallbackDoesNotPullFocusBackAfterTheUserMovedItTwoHosted() {
        val h = host()
        setHostA11yFocus(h)
        stackContainerA11yParkFails = true
        val next = h.createAccessibilityNodeInfo().actionList.first { it.label?.toString() == "Next widget" }
        compose.runOnUiThread { h.performAccessibilityAction(next.id, null) }
        // Run queued work without letting the clock cross the 200 ms fallback delay.
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        val moved = setA11yFocus { it == "Folder" || it.startsWith("Folder") }
        settleFrames()
        assertEquals("TalkBack focus stays on the folder the user moved to (" + moved + ")", "Folder", a11yLabelNow())
        assertFalse("fallback did not put accessibility focus on the member host", hosts().any { it.isAccessibilityFocused })
    }

    /** Grace #561 P9: if the swipe-stop request succeeds but the leaf has not landed, keep retrying and then fall back to the member. */
    @Test fun parkThatDoesNotLandFallsBackToTheMemberTwoHosted() {
        val h = host()
        setHostA11yFocus(h)
        stackSwipeStopLandedFails = true
        var requests = 0
        stackSwipeStopParkRequests = { requests++ }
        try {
            val next = h.createAccessibilityNodeInfo().actionList.first { it.label?.toString() == "Next widget" }
            compose.runOnUiThread { h.performAccessibilityAction(next.id, null) }
            settleFrames()
            assertEquals("retries continue while the leaf has not landed", 4, requests)
            assertTrue("fallback landed on the member, was " + a11yLabelNow() + " hosts=" + hosts().map { it.isAccessibilityFocused }, hosts().any { it.isAccessibilityFocused } || onMember())
        } finally {
            stackSwipeStopLandedFails = false
            stackSwipeStopParkRequests = null
        }
    }

    /** Grace #562 N6: TalkBack focus moved to another stack's member during the fallback wait is not pulled back. */
    @Test fun fallbackDoesNotPullFocusBackFromAnotherStackTwoStacks() {
        val h = host()
        setHostA11yFocus(h)
        stackContainerA11yParkFails = true
        val next = h.createAccessibilityNodeInfo().actionList.first { it.label?.toString() == "Next widget" }
        compose.runOnUiThread { h.performAccessibilityAction(next.id, null) }
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        val moved = setA11yFocus { it.startsWith("Other Card") }
        settleFrames()
        assertEquals("TalkBack focus stays on the other stack's member (" + moved + ")", moved, a11yLabelNow())
        assertFalse("the first stack's member did not take accessibility focus back", hosts().any { it.isAccessibilityFocused })
    }
}

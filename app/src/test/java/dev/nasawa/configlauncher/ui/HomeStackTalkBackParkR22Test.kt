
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
import androidx.compose.ui.test.onNodeWithTag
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
            (if (n.config.getOrNull(SemanticsProperties.TestTag) == STACK_CONTAINER_TAG) "Widget stack, container" else said(n)).ifEmpty { "{" + n.id + " " + n.boundsInRoot.let { b -> b.left.toInt().toString() + "," + b.top.toInt().toString() + " " + b.width.toInt() + "x" + b.height.toInt() } + "}" }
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

    @After fun clearHooks() { stackMemberA11yParkFails = false }

    /** First Next widget after a fresh start, from a hosted member: TalkBack focus ends on the container swipe stop or the member. */
    @Test fun firstNextWidgetFromHostedMemberParksOnTheStackTwoHosted() {
        val h = host()
        setHostA11yFocus(h)
        val next = h.createAccessibilityNodeInfo().actionList.first { it.label?.toString() == "Next widget" }
        compose.runOnUiThread { h.performAccessibilityAction(next.id, null) }
        settleFrames()
        assertFalse("TalkBack focus fell to the folder or top of home, was " + a11yLabelNow(), onFolderOrTop())
        assertTrue("TalkBack focus parked on the incoming member, was " + a11yLabelNow() + " bounds " + focusedBounds(), onMember())
        assertEquals("a successful park speaks through the member's focus, with no extra announcement", emptyList<String>(), announced)
    }

    /**
     * Recheck 24 (437/438): a TalkBack switch gives no keyboard focus when nothing has it. Asking for it on the container gave
     * it to the whole Compose view the first time, and TalkBack followed it to the folder.
     */
    @Test fun aTalkBackSwitchGivesNoKeyboardFocusToAHomeWithoutIt() {
        val h = host()
        compose.runOnUiThread { windowTouchMode(compose.activity.window.decorView, true); compose.activity.window.decorView.findFocus()?.clearFocus() }
        compose.waitForIdle()
        for (action in listOf("Next widget", "Previous widget")) {
            hosts().firstOrNull()?.let(::setHostA11yFocus) ?: setA11yFocus { it.startsWith("Stack Card, widget stack, 2 of 2") }
            if (action == "Next widget") {
                val next = h.createAccessibilityNodeInfo().actionList.first { it.label?.toString() == action }
                compose.runOnUiThread { h.performAccessibilityAction(next.id, null) }
            } else runStackAction(action)
            settleFrames()
            assertEquals("no view has keyboard focus after " + action, null, compose.activity.window.decorView.findFocus())
            assertTrue("TalkBack focus is on the incoming member, was " + a11yLabelNow(), onMember())
        }
    }

    /** With keyboard focus on the stack, a TalkBack switch keeps it there. */
    @Test fun aTalkBackSwitchKeepsKeyboardFocusOnTheStack() {
        val h = host()
        tabTo({ "Widget stack, container" in it }, "the container")
        setHostA11yFocus(h)
        val next = h.createAccessibilityNodeInfo().actionList.first { it.label?.toString() == "Next widget" }
        compose.runOnUiThread { h.performAccessibilityAction(next.id, null) }
        settleFrames()
        assertTrue("keyboard focus stays on the container, was " + focused(), "Widget stack, container" in focused())
    }

    /** First Next widget after a fresh start, from a card member. */
    @Test fun firstNextWidgetFromCardMemberParksOnTheStack() {
        host()
        compose.onNodeWithTag(STACK_PILL_TAG, useUnmergedTree = true).performClick()
        compose.waitForIdle()
        setA11yFocus { it.startsWith("Stack Card, widget stack, 2 of 2") }
        runStackAction("Next widget")
        settleFrames()
        assertFalse("TalkBack focus fell to the folder or top of home, was " + a11yLabelNow(), onFolderOrTop())
        assertTrue("TalkBack focus parked on the incoming member, was " + a11yLabelNow(), onMember())
    }

    /** When the container park is forced to fail, the fallback lands on the active member. */
    @Test fun forcedContainerParkFailureFallsBackToTheMemberTwoHosted() {
        val h = host()
        setHostA11yFocus(h)
        stackMemberA11yParkFails = true
        val next = h.createAccessibilityNodeInfo().actionList.first { it.label?.toString() == "Next widget" }
        compose.runOnUiThread { h.performAccessibilityAction(next.id, null) }
        settleFrames()
        assertFalse("fallback left TalkBack focus on the folder, was " + a11yLabelNow(), onFolderOrTop())
        settleFrames()
        assertEquals("the failed park announces the incoming member once", 1, announced.size)
        assertFalse("focus is not pulled to the member", hosts().any { it.isAccessibilityFocused })
    }

    /** Recheck 22 slice 8: the 1 dp swipe-stop leaf is gone, and neither the container nor the pill is a TalkBack stop. */
    @Test fun swipeStopLeafIsGoneAndContainerAndPillAreHiddenFromTalkBack() {
        host()
        assertTrue("no leaf with the old container label", compose.onAllNodes(hasContentDescription("Widget stack, ", substring = true), useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        val container = compose.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.TestTag, STACK_CONTAINER_TAG), useUnmergedTree = true).fetchSemanticsNodes()
        assertEquals("the container exists", 1, container.size)
        assertTrue("the container has no label", said(container[0]).isEmpty())
        val info = provider()!!.createAccessibilityNodeInfo(container[0].id)
        assertTrue("the container is not a TalkBack stop (screenReaderFocusable=" + info?.isScreenReaderFocusable + ")", info == null || !info.isScreenReaderFocusable)
        val stops = a11yNodes().count { label(it.second).contains("widget stack") } + hosts().count { (it.createAccessibilityNodeInfo().contentDescription ?: "").toString().contains("widget stack") }
        assertEquals("only the active member speaks the stack position: " + a11yNodes().map { label(it.second) }, 1, stops)
        val pill = compose.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.TestTag, STACK_PILL_TAG), useUnmergedTree = true).fetchSemanticsNodes()
        assertEquals("pill exists", 1, pill.size)
        assertTrue("the pill is hidden from TalkBack", pill[0].config.getOrNull(SemanticsProperties.HideFromAccessibility) != null)
        assertTrue("the pill has no label", said(pill[0]).isEmpty())
    }

    /** Grace #561 P9: once the swipe stop has landed, the park retries stop instead of running all four passes. */
    @Test fun parkRetriesStopOnceTheSwipeStopHasLandedTwoHosted() {
        var requests = 0
        stackMemberParkRequests = { requests++ }
        try {
            val h = host()
            setHostA11yFocus(h)
            val next = h.createAccessibilityNodeInfo().actionList.first { it.label?.toString() == "Next widget" }
            compose.runOnUiThread { h.performAccessibilityAction(next.id, null) }
            settleFrames()
            settleFrames()
            assertTrue("parked on the incoming member, was " + a11yLabelNow(), onMember())
            assertTrue("retries stop once the member landed, requests=" + requests, requests in 1..3)
        } finally {
            stackMemberParkRequests = null
        }
    }

    /**
     * Grace #561: the container park fails, and during the 200 ms wait the user moves TalkBack focus to the folder.
     * The fallback must not pull focus back to the member.
     */
    @Test fun fallbackDoesNotPullFocusBackAfterTheUserMovedItTwoHosted() {
        val h = host()
        setHostA11yFocus(h)
        stackMemberA11yParkFails = true
        val next = h.createAccessibilityNodeInfo().actionList.first { it.label?.toString() == "Next widget" }
        compose.runOnUiThread { h.performAccessibilityAction(next.id, null) }
        // Run queued work without letting the clock cross the 200 ms fallback delay.
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        val moved = setA11yFocus { it == "Folder" || it.startsWith("Folder") }
        settleFrames()
        assertEquals("TalkBack focus stays on the folder the user moved to (" + moved + ")", "Folder", a11yLabelNow())
        assertEquals("no fallback announcement once the user moved TalkBack focus away: " + announced, emptyList<String>(), announced)
        assertFalse("fallback did not put accessibility focus on the member host", hosts().any { it.isAccessibilityFocused })
    }

    /** Grace #561 P9: if the swipe-stop request succeeds but the leaf has not landed, keep retrying and then fall back to the member. */
    @Test fun parkThatDoesNotLandFallsBackToTheMemberTwoHosted() {
        val h = host()
        setHostA11yFocus(h)
        stackMemberA11yParkFails = true
        var requests = 0
        stackMemberParkRequests = { requests++ }
        try {
            val next = h.createAccessibilityNodeInfo().actionList.first { it.label?.toString() == "Next widget" }
            compose.runOnUiThread { h.performAccessibilityAction(next.id, null) }
            settleFrames()
            settleFrames()
            assertTrue("retries are bounded, requests=" + requests, requests in 1..10)
            assertEquals("the failed park announces the incoming member once", listOf("com.example.gallery.GalleryWidget, widget stack, 2 of 2"), announced)
            assertFalse("focus is not pulled to the member", hosts().any { it.isAccessibilityFocused })
        } finally {
            stackMemberA11yParkFails = false
            stackMemberParkRequests = null
        }
    }

    /** Grace #562 N6: TalkBack focus moved to another stack's member during the fallback wait is not pulled back. */
    @Test fun fallbackDoesNotPullFocusBackFromAnotherStackTwoStacks() {
        val h = host()
        setHostA11yFocus(h)
        stackMemberA11yParkFails = true
        val next = h.createAccessibilityNodeInfo().actionList.first { it.label?.toString() == "Next widget" }
        compose.runOnUiThread { h.performAccessibilityAction(next.id, null) }
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        val moved = setA11yFocus { it.startsWith("Other Card") }
        settleFrames()
        assertEquals("TalkBack focus stays on the other stack's member (" + moved + ")", moved, a11yLabelNow())
        assertEquals("no fallback announcement once TalkBack focus moved to another stack: " + announced, emptyList<String>(), announced)
        assertFalse("the first stack's member did not take accessibility focus back", hosts().any { it.isAccessibilityFocused })
    }
}

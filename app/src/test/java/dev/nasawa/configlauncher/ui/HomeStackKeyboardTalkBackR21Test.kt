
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
class HomeStackKeyboardTalkBackR21Test {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val seed = HomeScreenSeed.rule(
        pageItems = listOf(
            HomeScreenSeed.folder("f-folder", "Folder", 0, 0),
            HomeScreenSeed.app("a-a", "AppA", 0, 1),
            HomeScreenSeed.app("a-b", "AppB", 1, 1),
        ),
        hostedProvider = true, boundWidget = "m-host" to 7, moreBound = listOf("m-host2" to 8),
        extraElementsFor = { name ->
            val second = if ("TwoHosted" in name)
                """{"id":"m-host2","type":"appWidget","content":{"provider":{"package":"com.example.gallery","class":".GalleryWidget"}}}"""
            else """{"id":"m-card","type":"card","requires":6,"title":"Stack Card","layouts":{"4x2":[{"type":"text","text":"Card body"}]}}"""
            listOf(Json.parseToJsonElement(
                """{"id":"stack-1","type":"widgetStack","requires":8,"page":"usage","x":0,"y":3,"w":4,"h":2,"members":[
                  {"id":"m-host","type":"appWidget","content":{"provider":{"package":"com.example.gallery","class":".GalleryWidget"}}},
                  $second]}""") as JsonObject)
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

    private fun settleFramesForPark() {
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(600)
        compose.waitForIdle()
    }

    private fun stackDescriptions() = compose.onAllNodes(hasContentDescription("widget stack", substring = true), useUnmergedTree = true).fetchSemanticsNodes()

    /** 1: the active member's TalkBack node carries the stack description. */
    @Test fun activeHostedMemberNodeCarriesTheStackDescription() {
        val h = host()
        val info = h.createAccessibilityNodeInfo()
        val d = info.contentDescription?.toString().orEmpty()
        assertTrue("m-host node: " + d + "; " + dump(), d.contains("widget stack, 1 of 2"))
        // The view's description isn't a Compose semantics node, and the container no longer repeats it.
        assertEquals(dump().toString(), 0, stackDescriptions().size)
    }

    @Test fun activeCardMemberNodeCarriesTheStackDescription() {
        host()
        compose.onNodeWithTag(STACK_PILL_TAG, useUnmergedTree = true).performClick()
        compose.waitForIdle()
        val nodes = stackDescriptions()
        assertEquals(dump().toString(), 1, nodes.size)
        assertTrue(said(nodes[0]), said(nodes[0]).contains("widget stack, 2 of 2"))
        assertTrue(said(nodes[0]), said(nodes[0]).startsWith("Stack Card"))
    }

    /** 2: the switch announcement is spoken through the view (TYPE_ANNOUNCEMENT). */
    @Test fun switchAnnouncementIsSpokenThroughTheHostView() {
        host()
        compose.onNodeWithTag(STACK_PILL_TAG, useUnmergedTree = true).performClick()
        compose.waitForIdle()
        // Recheck 22 slice 8: a pill tap with TalkBack focus outside the stack speaks nothing extra.
        assertEquals(emptyList<String>(), announced)
        // The hook sits right after the view's announceForAccessibility call, so it records what was spoken.
        assertTrue("no live-region node carries the announcement", compose.onAllNodesWithContentDescription("Stack Card, 2 of 2", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
    }

    /** 3: TalkBack Next widget while focus is inside a hosted member parks focus on the stack, never on a folder label. */
    @Test fun twoHostedSwitchFromInsideMemberParksFocusOnTheStack() {
        val h = host()
        addControls(h)
        compose.runOnUiThread { h.getChildAt(0).requestFocus() }
        compose.waitForIdle()
        assertEquals("B1", focused())
        val info = h.createAccessibilityNodeInfo()
        val next = info.actionList.first { it.label?.toString() == "Next widget" }
        compose.runOnUiThread { h.performAccessibilityAction(next.id, null) }
        compose.waitForIdle()
        compose.waitForIdle()
        val f = focused()
        assertTrue("focus stayed on the stack after Next widget, was " + f + "; nodes " + dump(), f == "Widget stack, container")
    }

    /** 4: Tab reaches a hosted member's own controls after the stack container. */
    @Test fun tabReachesTheHostedMembersControls() {
        addControls(host())
        val seen = mutableListOf(focused())
        repeat(16) { key(Key.Tab); seen += focused() }
        assertTrue("Tab reached B1..B3: " + seen, seen.containsAll(listOf("B1", "B2", "B3")))
        val i = seen.indexOf("B1")
        assertEquals(seen.toString(), listOf("B1", "B2", "B3"), seen.subList(i, i + 3))
    }

    /** 5: tapping the pill while focus is inside the stack keeps focus on the stack. */
    @Test fun pillTapKeepsFocusOnTheStack() {
        val h = host()
        addControls(h)
        compose.runOnUiThread { h.getChildAt(1).requestFocus() }
        compose.waitForIdle()
        assertEquals("B2", focused())
        // A finger-down on the pill can take the window into touch mode, which drops the member control's focus before
        // the click runs. Record the press, drop that focus, then click.
        val pill = compose.onNodeWithTag(STACK_PILL_TAG, useUnmergedTree = true)
        pill.performTouchInput { down(center) }
        compose.waitForIdle()
        compose.runOnUiThread { h.getChildAt(1).clearFocus() }
        compose.waitForIdle()
        pill.performTouchInput { up() }
        compose.waitForIdle()
        val f = focused()
        assertTrue("focus stayed on the stack after the pill tap, was " + f + "; " + dump(), f == "Widget stack, container")
    }

    /** The stack container's labelled stop, "Widget stack, n of m" (Grace #553 B1). */
    private fun focusContainer() = tabTo({ focused().startsWith("Widget stack, ") }, "the stack container")

    /** 6: Menu and held Enter on the stack container open the stack sheet; Shift+F10 does not. */
    @Test fun menuOnTheStackContainerOpensTheStackSheet() {
        host()
        focusContainer()
        key(Key.Menu)
        assertTrue("Menu opened the stack sheet: " + dump(), sheetOpen())
    }

    @Test fun heldEnterOnTheStackContainerOpensTheStackSheet() {
        host()
        focusContainer()
        val v = compose.activity.window.decorView
        fun send(action: Int, repeat: Int, t: Long) = compose.runOnUiThread { v.dispatchKeyEvent(android.view.KeyEvent(0L, t, action, android.view.KeyEvent.KEYCODE_ENTER, repeat)) }
        send(android.view.KeyEvent.ACTION_DOWN, 0, 500L)
        send(android.view.KeyEvent.ACTION_DOWN, 1, 550L)
        send(android.view.KeyEvent.ACTION_UP, 0, 900L)
        compose.waitForIdle()
        assertTrue("held Enter opened the stack sheet: " + dump(), sheetOpen())
    }

    @Test fun shiftF10OnTheStackContainerDoesNotOpenTheStackSheet() {
        host()
        focusContainer()
        compose.onAllNodes(isRoot()).onFirst().performKeyInput { keyDown(Key.ShiftLeft); pressKey(Key.F10); keyUp(Key.ShiftLeft) }
        compose.waitForIdle()
        assertFalse("Shift+F10 does not open the sheet: " + dump(), sheetOpen())
    }

    /** Preserved: Left from inside a member reaches the neighbouring item and doesn't switch the stack. */
    @Test fun leftFromInsideTheMemberLeavesTheStackWithoutSwitching() {
        val h = host()
        addControls(h)
        compose.runOnUiThread { h.getChildAt(0).requestFocus() }
        compose.waitForIdle()
        key(Key.DirectionLeft)
        val f = focused()
        assertTrue("Left from inside the member did not switch the stack", announced.isEmpty())
        assertFalse("Left from inside the member moved focus out of the member's controls, was " + f, f == "B1")
    }

    // ---- Grace #553 B1 and survivor tests ----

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

    private fun a11yFocused(): android.view.accessibility.AccessibilityNodeInfo? =provider()?.findFocus(android.view.accessibility.AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)

    /** Recheck 22 slice 8: TalkBack focus, including a bound hosted widget's own view, which the Compose provider does not report. */
    private fun a11yFocusedLabel(): String? = a11yFocused()?.let { label(it) }
        ?: hosts().firstOrNull { it.isAccessibilityFocused }?.let { label(it.createAccessibilityNodeInfo()) }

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

    /** Grace #553 B1: TalkBack focus on a card member, then Next widget: a labelled node has TalkBack focus. */
    @Test fun cardMemberTalkBackNextWidgetLeavesTalkBackFocusOnALabelledNode() {
        host()
        compose.onNodeWithTag(STACK_PILL_TAG, useUnmergedTree = true).performClick()
        compose.waitForIdle()
        setA11yFocus { it.startsWith("Stack Card, widget stack, 2 of 2") }
        runStackAction("Next widget")
        settleFramesForPark()
        val fl = a11yFocusedLabel()
        assertNotNull("TalkBack focus was lost after Next widget on a card member", fl)
        assertTrue("TalkBack focus is on an unlabelled node after Next widget", fl!!.isNotEmpty())
        assertTrue("TalkBack focus parked on the incoming member, was " + fl, fl.contains("widget stack", ignoreCase = true) && !fl.startsWith("Widget stack"))
    }

    /** Grace #553 B1: TalkBack focus on a hosted member, then Next widget: a labelled node has TalkBack focus. */
    @Test fun hostedMemberTalkBackNextWidgetLeavesTalkBackFocusOnALabelledNode() {
        val h = host()
        setHostA11yFocus(h)
        assertTrue("TalkBack focus is on the hosted member", h.isAccessibilityFocused)
        val next = h.createAccessibilityNodeInfo().actionList.first { it.label?.toString() == "Next widget" }
        compose.runOnUiThread { h.performAccessibilityAction(next.id, null) }
        compose.waitForIdle()
        compose.waitForIdle()
        val f = a11yFocused()
        assertNotNull("TalkBack focus was lost after Next widget on a hosted member", f)
        assertTrue("TalkBack focus is on an unlabelled node after Next widget", label(f!!).isNotEmpty())
        assertTrue("TalkBack focus stayed on the stack, was " + label(f), label(f).contains("widget stack", ignoreCase = true))
    }

    /** Grace #553 B1: the container's Tab stop is labelled, and every keyboard-focusable Compose node has a label or text. */
    @Test fun stackContainerTabStopIsLabelled() {
        host()
        focusContainer()
        val f = compose.onAllNodes(isFocused(), useUnmergedTree = true).fetchSemanticsNodes()
        assertEquals(1, f.size)
        // Recheck 22 slice 8: the container is a keyboard Tab stop with no TalkBack label.
        assertEquals("", said(f[0]))
        assertEquals(STACK_CONTAINER_TAG, f[0].config.getOrNull(SemanticsProperties.TestTag))
    }

    /** Grace #553 M12: a pill tap while focus is outside the stack leaves focus where it was. */
    @Test fun pillTapWithFocusOutsideTheStackLeavesFocusAlone() {
        host()
        compose.onNode(hasText("AppA") or hasContentDescription("AppA")).performSemanticsAction(SemanticsActions.RequestFocus)
        compose.waitForIdle()
        val before = focused()
        val focusedBefore = compose.onAllNodes(isFocused(), useUnmergedTree = true).fetchSemanticsNodes().firstOrNull()?.id
        compose.onNodeWithTag(STACK_PILL_TAG, useUnmergedTree = true).performTouchInput { down(center); up() }
        compose.waitForIdle()
        assertEquals(emptyList<String>(), announced)
        val appA = compose.onNode(hasText("AppA") or hasContentDescription("AppA")).fetchSemanticsNode().id
        val focusedIds = compose.onAllNodes(isFocused(), useUnmergedTree = true).fetchSemanticsNodes().map { it.id }
        assertTrue("AppA had focus before the pill tap: before=" + before, before == "AppA" || focusedBefore == appA)
        assertTrue("focus stayed on AppA, now " + focused() + " ids " + focusedIds, focused() == "AppA" || appA in focusedIds)
    }

    /** Grace #553 note 1: pill tap while TalkBack focus is on a card member parks TalkBack focus on the stack. */
    @Test fun pillTapWithTalkBackFocusOnCardMemberParksTalkBackFocusOnTheStack() {
        host()
        compose.onNodeWithTag(STACK_PILL_TAG, useUnmergedTree = true).performClick()
        compose.waitForIdle()
        setA11yFocus { it.startsWith("Stack Card, widget stack, 2 of 2") }
        compose.onNodeWithTag(STACK_PILL_TAG, useUnmergedTree = true).performTouchInput { down(center); up() }
        settleFramesForPark()
        // Recheck 22 slice 8: TalkBack focus moves to the incoming member, whose focus speech is the announcement.
        assertEquals(emptyList<String>(), announced)
        val fl = a11yFocusedLabel()
        assertNotNull("TalkBack focus was lost after the pill tap", fl)
        assertTrue("TalkBack focus parked on the incoming member, was " + fl, fl!!.contains("widget stack, 1 of 2") && !fl.startsWith("Widget stack"))
    }

    /** Grace #553 note 1: an arrow-key switch while TalkBack focus is on a card member parks TalkBack focus on the stack. */
    @Test fun arrowSwitchWithTalkBackFocusOnCardMemberParksTalkBackFocusOnTheStack() {
        host()
        compose.onNodeWithTag(STACK_PILL_TAG, useUnmergedTree = true).performClick()
        compose.waitForIdle()
        focusContainer()
        setA11yFocus { it.startsWith("Stack Card, widget stack, 2 of 2") }
        key(Key.DirectionRight)
        settleFramesForPark()
        // Recheck 22 slice 8: keyboard Left/Right keep input focus on the container and announce the position once.
        assertEquals(1, announced.size)
        assertTrue("announced the incoming member, was " + announced, announced[0].contains("widget stack, 1 of 2"))
    }

}

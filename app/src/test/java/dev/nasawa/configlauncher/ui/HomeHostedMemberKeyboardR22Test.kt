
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
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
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
class HomeHostedMemberKeyboardR22Test {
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
        amShadow.setEnabled(false)
        amShadow.setTouchExplorationEnabled(false)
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


    private fun tm() = compose.activity.window.decorView.isInTouchMode
    private fun touch(on: Boolean) { compose.runOnUiThread { windowTouchMode(compose.activity.window.decorView, on) }; compose.waitForIdle() }
    private fun viewFocus(): String? = hosts().firstNotNullOfOrNull { h -> (h.findFocus() as? Button)?.text?.toString() }
    private fun settle() { compose.waitForIdle(); compose.mainClock.advanceTimeBy(400); compose.waitForIdle() }
    private fun pill(n: Int) = compose.onNodeWithTag(STACK_PILL_TAG, useUnmergedTree = true)

    /**
     * (a) View focus inside a hosted member, then a pill tap that puts the window in touch mode. Focus parks on the stack
     * container, and the next Tab moves on from the stack into the new member's controls, not to the first stop.
     */
    @Test fun pillTapWithViewFocusInsideHostedMemberThenTabMovesOnFromTheStackTwoHosted() {
        val h = host()
        addControls(h)
        touch(false)
        compose.runOnUiThread { h.getChildAt(1).requestFocus() }
        compose.waitForIdle()
        assertEquals("B2", focused())
        pill(1).performTouchInput { down(center) }
        compose.waitForIdle()
        // On a device the finger-down puts the window in touch mode.
        touch(true)
        pill(1).performTouchInput { up() }
        settle()
        hosts().forEach { addControls(it) }
        assertEquals(emptyList<String>(), announced)
        assertEquals("focus parked on the stack container, tm=" + tm(), "Widget stack, container", focused())
        assertFalse("the pill tap left touch mode so the park holds", tm())
        key(Key.Tab)
        assertEquals("Tab after the pill tap moves on from the stack into the member", "B1", viewFocus())
    }

    /** (a) The touch clears the member's view focus before the pill's finger-down is seen: the record still parks. */
    @Test fun pillTapAfterTheTouchClearedViewFocusInsideHostedMemberStillParksOnTheStackTwoHosted() {
        val h = host()
        addControls(h)
        touch(false)
        compose.runOnUiThread { h.getChildAt(1).requestFocus() }
        compose.waitForIdle()
        assertEquals("B2", focused())
        touch(true)
        compose.runOnUiThread { h.getChildAt(1).clearFocus() }
        compose.waitForIdle()
        pill(1).performTouchInput { down(center); up() }
        settle()
        hosts().forEach { addControls(it) }
        assertEquals("focus parked on the stack container", "Widget stack, container", focused())
        key(Key.Tab)
        assertEquals("Tab after the pill tap moves on from the stack into the member", "B1", viewFocus())
    }

    /** (a) A pill tap while focus is outside the stack doesn't pull focus into the stack. */
    @Test fun pillTapWithFocusOutsideTheStackDoesNotPullFocusIn() {
        host()
        compose.onNode(hasText("AppA") or hasContentDescription("AppA")).performSemanticsAction(SemanticsActions.RequestFocus)
        compose.waitForIdle()
        val appA = compose.onNode(hasText("AppA") or hasContentDescription("AppA")).fetchSemanticsNode().id
        fun onAppA() = appA in compose.onAllNodes(isFocused(), useUnmergedTree = true).fetchSemanticsNodes().map { it.id } || focused() == "AppA"
        assertTrue("AppA has focus, was " + focused(), onAppA())
        pill(1).performTouchInput { down(center); up() }
        settle()
        assertEquals(emptyList<String>(), announced)
        assertTrue("focus stayed on AppA, was " + focused(), onAppA())
        // Focus was in the stack earlier, then moved to AppA: still not pulled in.
        pill(2).performTouchInput { down(center); up() }
        settle()
        assertTrue("focus stayed on AppA, was " + focused(), onAppA())
    }

    /** (b) Left from inside a hosted member leaves the stack to the neighbouring item, as from a card member, without switching. */
    @Test fun leftFromInsideHostedMemberReachesTheNeighbour() {
        val h = host()
        addControls(h)
        compose.runOnUiThread { h.getChildAt(0).requestFocus() }
        compose.waitForIdle()
        assertEquals("B1", focused())
        key(Key.DirectionLeft)
        val f = focused()
        assertTrue("Left from inside the hosted member did not switch the stack: " + announced, announced.isEmpty())
        assertFalse("Left from inside the hosted member did not stop on the stack container, was " + f, f.startsWith("Widget stack"))
        assertTrue("Left reached the neighbouring item above the stack, was " + f, f.startsWith("{") )
    }

    /** (b) Up from inside a hosted member likewise leaves the stack instead of stopping on the container. */
    @Test fun upFromInsideHostedMemberLeavesTheStack() {
        val h = host()
        addControls(h)
        compose.runOnUiThread { h.getChildAt(0).requestFocus() }
        compose.waitForIdle()
        key(Key.DirectionUp)
        val f = focused()
        assertFalse("Up did not stop on the stack container, was " + f, f.startsWith("Widget stack"))
        assertTrue(announced.isEmpty())
    }

    /** Regression: Left from a card member reaches the neighbour and doesn't switch. */
    @Test fun leftFromCardMemberReachesTheNeighbour() {
        host()
        pill(1).performClick()
        settle()
        announced.clear()
        compose.onAllNodes(hasContentDescription("Stack Card", substring = true), useUnmergedTree = true).onFirst()
            .performSemanticsAction(SemanticsActions.RequestFocus)
        compose.waitForIdle()
        assertTrue(focused().startsWith("Stack Card"))
        key(Key.DirectionLeft)
        val f = focused()
        assertTrue("no switch: " + announced, announced.isEmpty())
        assertFalse("Left from the card member left the stack, was " + f, f.startsWith("Stack Card") || f.startsWith("Widget stack"))
    }

    /**
     * Regression: Left/Right on the container itself switch members and keep focus on the stack.
     * Recheck 22 slice 8 (Pragma): with TalkBack off, a keyboard switch is not announced.
     */
    @Test fun leftAndRightOnTheContainerSwitchMembers() {
        host()
        focusContainer()
        key(Key.DirectionRight)
        settle()
        assertEquals(emptyList<String>(), announced)
        assertTrue("focus stays on the stack, was " + focused(), focused().startsWith("Widget stack, container"))
        key(Key.DirectionLeft)
        settle()
        assertEquals(emptyList<String>(), announced)
        assertTrue("focus stays on the stack, was " + focused(), focused().startsWith("Widget stack, container"))
    }

    /** Regression: arrows inside the hosted member's own controls still move between them. */
    @Test fun rightInsideHostedMemberMovesBetweenItsControls() {
        val h = host()
        for (t in listOf("B1", "B2", "B3")) h.addView(Button(compose.activity).apply { text = t; isFocusable = true })
        compose.waitForIdle()
        compose.runOnUiThread { h.getChildAt(0).requestFocus() }
        compose.waitForIdle()
        key(Key.Tab)
        // Tab order inside the widget is the widget's own; just check Right doesn't jump to the container.
        compose.runOnUiThread { h.getChildAt(0).requestFocus() }
        compose.waitForIdle()
        key(Key.DirectionRight)
        assertFalse(focused().startsWith("Widget stack"))
    }

    private fun focusContainer() = tabTo({ focused().startsWith("Widget stack, ") }, "the stack container")

    private fun row(h: LongPressHostView) {
        val r = android.widget.LinearLayout(compose.activity).apply { orientation = android.widget.LinearLayout.HORIZONTAL }
        for (t in listOf("B1", "B2", "B3")) r.addView(Button(compose.activity).apply { text = t; isFocusable = true },
            android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        compose.runOnUiThread { h.addView(r, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)) }
        compose.waitForIdle()
    }
    private fun b(h: LongPressHostView, i: Int) = ((h.getChildAt(h.childCount - 1) as ViewGroup).getChildAt(i))
    private fun focusApp(name: String) {
        compose.onNode(hasText(name) or hasContentDescription(name)).performSemanticsAction(SemanticsActions.RequestFocus)
        compose.waitForIdle()
    }
    private fun onApp(name: String): Boolean {
        val id = compose.onNode(hasText(name) or hasContentDescription(name)).fetchSemanticsNode().id
        return id in compose.onAllNodes(isFocused(), useUnmergedTree = true).fetchSemanticsNodes().map { it.id }
    }
    private fun swipePages() {
        compose.onAllNodes(isRoot()).onFirst().performTouchInput { swipeLeft() }; settle()
        compose.onAllNodes(isRoot()).onFirst().performTouchInput { swipeRight() }; settle()
    }

    /** Grace #560 B1 (k6c): Left moves B2 to B1 inside the member, focus then goes to AppB without a key, Tab lands on the container. */
    @Test fun staleArrowNoteDoesNotSendALaterTabBackwards() {
        val h = host(); row(h)
        compose.runOnUiThread { b(h, 1).requestFocus() }; compose.waitForIdle()
        key(Key.DirectionLeft)
        assertEquals("B1", focused())
        focusApp("AppB")
        key(Key.Tab)
        assertEquals("Tab from AppB lands on the stack container", "Widget stack, container", focused())
        key(Key.Tab)
        assertEquals("B1", viewFocus())
    }

    /** Grace #560 K6: an arrow that left the member used its note; a later focus of the container without a key stays there. */
    @Test fun arrowExitClearsTheNoteSoALaterContainerFocusStays() {
        val h = host(); row(h)
        compose.runOnUiThread { b(h, 0).requestFocus() }; compose.waitForIdle()
        key(Key.DirectionLeft)
        assertFalse("Left left the member", focused().startsWith("Widget stack"))
        compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.TestTag, STACK_CONTAINER_TAG), useUnmergedTree = true).performSemanticsAction(SemanticsActions.RequestFocus)
        settle()
        assertEquals("focus given to the container stays on it", "Widget stack, container", focused())
    }

    /** Grace #560 K8: arrows on the container itself switch members and leave no note for a later container focus. */
    @Test fun arrowsOnTheContainerLeaveNoNoteForLater() {
        host()
        focusContainer()
        // Left, not Right: a stale Right note would switch members and stay on the container, which hides the mutant.
        // A stale Left note moves focus off the container to the neighbour.
        key(Key.DirectionLeft); settle()
        assertTrue("Left on the container stays on it, was " + focused(), focused().startsWith("Widget stack"))
        focusApp("AppA")
        compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.TestTag, STACK_CONTAINER_TAG), useUnmergedTree = true).performSemanticsAction(SemanticsActions.RequestFocus)
        settle()
        assertTrue("focus given to the container stays on it, was " + focused(), focused().startsWith("Widget stack"))
    }

    /** Grace #560 K9: Left while the hosted member's own view (not a control in it) has focus leaves no note for later. */
    @Test fun arrowOnTheHostedMemberViewItselfLeavesNoNoteForLater() {
        val h = host(); row(h)
        compose.runOnUiThread { h.isFocusable = true; h.requestFocus() }; compose.waitForIdle()
        assertTrue("the hosted member's own view has focus", h.findFocus() === h)
        key(Key.DirectionLeft); settle()
        // The host itself is not a control inside the member, so Left lands on the container and stops there.
        assertEquals("Left from the member's own view lands on the container", "Widget stack, container", focused())
        focusApp("AppA")
        compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.TestTag, STACK_CONTAINER_TAG), useUnmergedTree = true).performSemanticsAction(SemanticsActions.RequestFocus)
        settle()
        assertTrue("focus given to the container stays on it, was " + focused(), focused().startsWith("Widget stack"))
    }

    /** Grace #560 B2 (k2): keyboard focus earlier, touch clears it, page swipes, pill tap: stays in touch mode, no focus pulled in. */
    @Test fun staleKeyboardFocusThenSwipesThenPillTapStaysInTouchModeTwoHosted() {
        val h = host(); addControls(h)
        touch(false)
        compose.runOnUiThread { h.getChildAt(1).requestFocus() }; compose.waitForIdle()
        touch(true)
        compose.runOnUiThread { h.getChildAt(1).clearFocus() }; compose.waitForIdle()
        swipePages()
        pill(1).performTouchInput { down(center); up() }
        settle()
        assertTrue("stays in touch mode", tm())
        assertFalse("no focus pulled into the stack, was " + focused(), focused().startsWith("Widget stack"))
    }

    /** Grace #560 B2 (k8b): the same, with a trip to the background and back. */
    @Test fun staleKeyboardFocusThenBackgroundThenPillTapStaysInTouchModeTwoHosted() {
        val h = host(); row(h)
        touch(false)
        compose.runOnUiThread { b(h, 1).requestFocus() }; compose.waitForIdle()
        touch(true)
        compose.runOnUiThread { b(h, 1).clearFocus() }; compose.waitForIdle()
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED); settle()
        touch(true)
        pill(1).performTouchInput { down(center); up() }
        settle()
        assertTrue("stays in touch mode", tm())
        assertFalse("no focus pulled into the stack, was " + focused(), focused().startsWith("Widget stack"))
    }

    /** Grace #560 B2 (k9): Tab onto the container, then touch, then pill tap: parks on the container and stays in touch mode. */
    @Test fun keyboardContainerThenTouchThenPillTapStaysInTouchMode() {
        host()
        focusContainer()
        touch(true)
        pill(1).performTouchInput { down(center); up() }
        settle()
        assertTrue("stays in touch mode", tm())
        assertTrue("still parked on the container, was " + focused(), focused().startsWith("Widget stack, container"))
    }

    /** Grace #560 K4: focus left the stack for another stop, then the touch that enters touch mode taps the pill: no pull-in. */
    @Test fun focusMovedOutOfTheStackThenFirstTouchOnPillDoesNotPullFocusInTwoHosted() {
        val h = host(); addControls(h)
        touch(false)
        compose.runOnUiThread { h.getChildAt(1).requestFocus() }; compose.waitForIdle()
        focusApp("AppA")
        assertTrue("AppA has focus", onApp("AppA"))
        // The window is put in touch mode without a counted touch, so the pill's finger-down counts as the one that entered it.
        touch(true)
        settle()
        assertTrue("focus stayed on AppA, was " + focused(), onApp("AppA"))

        // Focus then leaves AppA and nothing takes it, still in touch mode. The remembered stack focus must already
        // have been forgotten when AppA took it; otherwise this pill tap, the first touch since touch mode was entered,
        // pulls focus back into the stack and leaves touch mode.
        compose.runOnUiThread { (compose.activity.window.decorView as ViewGroup).clearFocus() }
        compose.waitForIdle()
        assertEquals("nothing is focused", "", focused())
        pill(1).performTouchInput { down(center); up() }
        settle()
        assertTrue("stays in touch mode", tm())
        assertFalse("no focus pulled into the stack, was " + focused(), focused().startsWith("Widget stack"))
    }


    /** Grace #560 k11: Left inside the member, then a programmatic focus of the container after the arrow's frames, stays on the container. */
    @Test fun programmaticContainerFocusAfterLeftInsideMemberStaysOnTheContainer() {
        val h = host(); row(h)
        compose.runOnUiThread { b(h, 1).requestFocus() }; compose.waitForIdle()
        key(Key.DirectionLeft)
        assertEquals("B1", focused())
        settle()
        compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.TestTag, STACK_CONTAINER_TAG), useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.RequestFocus)
        settle()
        assertEquals("programmatic focus on the container stays there", "Widget stack, container", focused())
    }


    /** Test-only: flips home's window focus through ViewRootImpl.windowFocusChanged (Grace #561 w2). */
    private fun windowFocus(on: Boolean) {
        val decor = compose.activity.window.decorView
        val root: Any = android.view.View::class.java.getDeclaredMethod("getViewRootImpl").apply { isAccessible = true }.invoke(decor)!!
        compose.runOnUiThread { root.javaClass.getDeclaredMethod("windowFocusChanged", Boolean::class.javaPrimitiveType).apply { isAccessible = true }.invoke(root, on) }
        compose.waitForIdle()
    }

    /**
     * Grace #561 w2: touch mode is entered while home does not have window focus (a sheet on top), the sheet closes,
     * then the first home touch is the pill. The remembered member focus must not be honoured: stay in touch mode.
     */
    @Test fun touchModeEnteredElsewhereThenPillStaysInTouchModeTwoHosted() = windowGate(elsewhere = true)

    /** Grace #561 w3 control (row 409): same steps, but home has window focus, so the pill tap parks on the stack. */
    @Test fun touchModeEnteredOnHomeThenPillParksOnTheStackTwoHosted() = windowGate(elsewhere = false)

    private fun windowGate(elsewhere: Boolean) {
        val h = host(); row(h)
        touch(false); compose.runOnUiThread { b(h, 1).requestFocus() }; compose.waitForIdle()
        if (elsewhere) windowFocus(false)
        val had = compose.activity.window.decorView.hasWindowFocus()
        touch(true); compose.runOnUiThread { if (b(h, 1).isFocused) b(h, 1).clearFocus() }; compose.waitForIdle()
        if (elsewhere) windowFocus(true)
        if (elsewhere) assertFalse("home had no window focus when touch mode was entered", had)
        else assertTrue("home had window focus when touch mode was entered", had)
        pill(1).performTouchInput { down(center); up() }
        settle()
        if (elsewhere) {
            assertTrue("touch mode entered elsewhere: the pill tap stays in touch mode", tm())
            assertFalse("touch mode entered elsewhere: focus is not pulled into the stack, was " + focused(), focused().startsWith("Widget stack"))
        } else {
            assertFalse("row 409: the pill tap leaves touch mode", tm())
            assertTrue("row 409: parks on the stack, was " + focused(), focused().startsWith("Widget stack, container"))
        }
    }
}

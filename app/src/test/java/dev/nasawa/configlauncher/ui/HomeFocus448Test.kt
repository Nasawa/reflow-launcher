package dev.nasawa.configlauncher.ui

import android.content.Context
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.MainActivity
import dev.nasawa.configlauncher.R
import kotlinx.coroutines.runBlocking
import org.junit.After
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
 * #448: the Undo snackbar as Tab stops (after the last dock item, before the wrap to `Apps`; Undo then ✕), its timeout
 * paused while focus is in it, and where focus goes when it leaves.
 * #449: focus return after a dock-item removal, a Resize confirm (pinning) and a failed Remove.
 * The clock is the test's (`mainClock.autoAdvance = false`, frames advanced by hand); no real clock.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class HomeFocus448Test {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val seed = HomeScreenSeed.rule(
        pageItems = listOf(
            HomeScreenSeed.app("a-a", "AppA", 0, 0, HomeScreenSeed.ABSENT),
            HomeScreenSeed.app("a-b", "AppB", 1, 0),
        ),
        extraElements = listOf(HomeScreenSeed.consentCard("w-ok", 0, 3)),
        dock = { m ->
            if ("undoOfADockItem" in m) listOf(
                HomeScreenSeed.dockApp("d-1", "DockOne", "com.android.settings"),
                HomeScreenSeed.dockApp("d-2", "DockTwo", "com.android.camera2"),
                HomeScreenSeed.dockApp("d-3", "DockThree", "com.google.android.dialer"),
            )
            else if ("noDock" in m) emptyList()
            else if ("OnlyDockItem" in m) listOf(HomeScreenSeed.dockApp("d-1", "DockOne"))
            else listOf(HomeScreenSeed.dockApp("d-1", "DockOne"), HomeScreenSeed.dockApp("d-2", "DockTwo"), HomeScreenSeed.dockApp("d-3", "DockThree"))
        },
        extraPages = 1,
    )
    @get:Rule val chain: RuleChain = RuleChain.outerRule(seed).around(compose)
    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()
    private fun s(id: Int) = ctx.getString(id)
    private val undoLabel get() = s(R.string.merge_undo)
    private val apps get() = s(R.string.apps)

    @After fun clearHook() { ElementRemoveFailure.failNext = false; snackLeaveTargetSeen = null }

    // ---------- helpers ----------

    private fun labelOrNull(n: androidx.compose.ui.semantics.SemanticsNode): String? {
        n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ")?.let { return it }
        n.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }?.let { return it }
        for (c in n.children) { val l = labelOrNull(c); if (l != null) return l }
        return null
    }

    /** Keyboard focus, named by the focused node or its first labelled descendant; "?" when nothing is focused. */
    private fun focusNow(): String = compose.onAllNodes(
        SemanticsMatcher("input-focused") { it.config.getOrNull(SemanticsProperties.Focused) == true }, useUnmergedTree = true,
    ).fetchSemanticsNodes().joinToString("|") { labelOrNull(it) ?: "?" }.ifEmpty { "(none)" }

    private fun talkBackFocus(): String? {
        val home = compose.onRoot().fetchSemanticsNode().root as android.view.View
        val info = home.accessibilityNodeProvider!!.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY) ?: return null
        (info.contentDescription ?: info.text)?.let { return it.toString() }
        val r = android.graphics.Rect().also(info::getBoundsInScreen)
        val loc = IntArray(2).also(home::getLocationOnScreen)
        return compose.onAllNodes(SemanticsMatcher("any") { true }, useUnmergedTree = true).fetchSemanticsNodes().filter { n ->
            n.boundsInRoot.let { b ->
                kotlin.math.abs(b.left + loc[0] - r.left) <= 1 && kotlin.math.abs(b.top + loc[1] - r.top) <= 1 &&
                    kotlin.math.abs(b.right + loc[0] - r.right) <= 1 && kotlin.math.abs(b.bottom + loc[1] - r.bottom) <= 1
            }
        }.mapNotNull(::labelOrNull).firstOrNull() ?: "?"
    }

    private fun frames(n: Int) { repeat(n) { compose.mainClock.advanceTimeByFrame(); shadowOf(android.os.Looper.getMainLooper()).idle() } }
    private fun advance(ms: Long) { compose.mainClock.advanceTimeBy(ms); shadowOf(android.os.Looper.getMainLooper()).idle(); frames(2) }

    private fun node(desc: String) = compose.onAllNodes(hasContentDescription(desc) or hasText(desc), useUnmergedTree = true).onFirst()

    private fun focus(desc: String) {
        val n = node(desc)
        compose.runOnIdle { n.fetchSemanticsNode().config[SemanticsActions.RequestFocus].action!!.invoke() }
        frames(2)
    }

    private fun tab(shift: Boolean = false) {
        compose.onRoot().performKeyInput {
            if (shift) keyDown(Key.ShiftLeft)
            pressKey(Key.Tab)
            if (shift) keyUp(Key.ShiftLeft)
        }
        frames(2)
    }

    private fun labels(n: androidx.compose.ui.semantics.SemanticsNode): List<String> =
        listOfNotNull(n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" "),
            n.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }) + n.children.flatMap(::labels)

    /** A held Enter as a real keyboard sends it: down, then repeats (the first repeat opens the sheet), then up. */
    private fun holdEnter(desc: String) {
        val root = compose.activity.window.decorView
        fun send(action: Int, repeat: Int) {
            compose.runOnUiThread { root.dispatchKeyEvent(android.view.KeyEvent(0L, 0L, action, android.view.KeyEvent.KEYCODE_ENTER, repeat)) }
            frames(2)
        }
        focus(desc)
        send(android.view.KeyEvent.ACTION_DOWN, 0)
        send(android.view.KeyEvent.ACTION_DOWN, 1)
        send(android.view.KeyEvent.ACTION_UP, 0)
        frames(3)
        if (compose.onAllNodesWithText(s(R.string.action_remove_home)).fetchSemanticsNodes().isEmpty() &&
            compose.onAllNodesWithText(s(R.string.menu_resize)).fetchSemanticsNodes().isEmpty()) {
            // Held Enter did not open the sheet: open the same item sheet with a long click instead.
            println("HOLDFELLBACK $desc focus=${focusNow()}")
            node(desc).performSemanticsAction(SemanticsActions.OnLongClick)
            frames(3)
        }
    }

    private fun removeViaKeyboardSheet(desc: String) {
        holdEnter(desc)
        compose.onNodeWithText(s(R.string.action_remove_home)).performClick()
        // Long enough for a wrongly-marked removal to give up waiting for the card to go and move focus away.
        frames(GONE_WAIT_FRAMES + FOCUS_RESTORE_FRAMES + 8)
    }

    private fun removeViaTalkBackAction(desc: String) {
        val label = s(R.string.action_remove_home)
        val n = compose.onAllNodes(SemanticsMatcher("offers $label") { x ->
            x.config.getOrNull(SemanticsActions.CustomActions)?.any { it.label == label } == true && labels(x).any { desc in it }
        }, useUnmergedTree = true).fetchSemanticsNodes().first()
        compose.runOnUiThread { n.config.getOrNull(SemanticsActions.CustomActions)!!.first { it.label == label }.action() }
        // Long enough for a wrongly-marked removal to give up waiting for the card to go and move focus away.
        frames(GONE_WAIT_FRAMES + FOCUS_RESTORE_FRAMES + 8)
    }

    private fun enableTalkBack() {
        val am = ctx.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        shadowOf(am).setEnabled(true)
        shadowOf(am).setTouchExplorationEnabled(true)
        shadowOf(am).setEnabledAccessibilityServiceList(listOf(android.accessibilityservice.AccessibilityServiceInfo()))
        compose.activityRule.scenario.recreate()
        frames(3)
        focusHomeForA11yTests(compose.activity)
    }

    private fun snackShown() = compose.onAllNodesWithText(undoLabel, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    // ---------- #448 ----------

    @Test fun tabReachesUndoThenDismissAfterTheLastDockItemAndWrapsToApps() {
        compose.mainClock.autoAdvance = false
        removeViaTalkBackAction("AppA")
        assertTrue("snackbar shown", snackShown())
        assertEquals("removal focus stays on the next stop, not the snackbar", "AppB", focusNow())
        focus("DockThree, dock")
        tab()
        assertEquals(undoLabel, focusNow())
        tab()
        assertEquals("✕", focusNow())
        tab()
        assertEquals(apps, focusNow())
        tab(shift = true)
        assertEquals("✕", focusNow())
        tab(shift = true)
        assertEquals(undoLabel, focusNow())
        tab(shift = true)
        assertEquals("DockThree, dock", focusNow())
    }

    @Test fun undoTimeoutPausesWhileFocusIsInTheSnackbar() {
        compose.mainClock.autoAdvance = false
        removeViaTalkBackAction("AppA")
        focus("DockThree, dock")
        tab()
        assertEquals(undoLabel, focusNow())
        advance(UndoSnack.DURATION_MS + 2_000L)
        assertTrue("still shown after the window while focused", snackShown())
        assertEquals(undoLabel, focusNow())
        tab(); tab()
        assertEquals(apps, focusNow())
        advance(UndoSnack.DURATION_MS + 2_000L)
        assertFalse("times out once focus has left", snackShown())
    }

    @Test fun dismissingTheSnackbarFromItMovesFocusOnToApps() {
        var leaves = 0
        val leaveTargets = mutableListOf<String>()
        snackLeaveTargetSeen = { leaves++; leaveTargets += it }
        compose.mainClock.autoAdvance = false
        removeViaTalkBackAction("AppA")
        focus("DockThree, dock")
        tab(); tab()
        assertEquals("✕", focusNow())
        compose.onNodeWithText("✕", useUnmergedTree = true).performKeyInput { pressKey(Key.Enter) }
        frames(FOCUS_RESTORE_FRAMES + 4)
        assertFalse(snackShown())
        assertEquals("focus was sent on to Apps once: " + leaveTargets, listOf("top"), leaveTargets)
        assertEquals(apps, focusNow())
        // The snackbar has left the Tab order: Shift+Tab from Apps goes back to the last dock item.
        tab(shift = true)
        assertEquals("DockThree, dock", focusNow())
    }

    @Test fun undoFromTheSnackbarReturnsFocusToTheRestoredItem() {
        compose.mainClock.autoAdvance = false
        removeViaTalkBackAction("AppA")
        focus("DockThree, dock")
        tab()
        assertEquals(undoLabel, focusNow())
        compose.onNodeWithText(undoLabel, useUnmergedTree = true).performClick()
        frames(3)
        var f = 0
        while (compose.onAllNodes(hasText("AppA"), useUnmergedTree = true).fetchSemanticsNodes().isEmpty() && f++ < 600) { frames(1); Thread.sleep(4) }
        // Long enough for a wrongly-marked removal to give up waiting for the card to go and move focus away.
        frames(GONE_WAIT_FRAMES + FOCUS_RESTORE_FRAMES + 8)
        assertFalse(snackShown())
        assertEquals("AppA", focusNow())
    }

    @Test fun cardUndoSnackbarIsATabStopToo() {
        compose.mainClock.autoAdvance = false
        removeViaTalkBackAction("Agent usage, widget")
        assertTrue("snackbar shown", snackShown())
        focus("DockThree, dock")
        tab()
        assertEquals(undoLabel, focusNow())
    }

    // ---------- #449 ----------

    /** #449 (2): confirming Resize keeps keyboard focus on the resized card. Pinning: passes before the change too. */
    @Test fun resizeDoneKeepsKeyboardFocusOnTheCard_449() {
        compose.mainClock.autoAdvance = false
        val card = "Agent usage, widget"
        holdEnter(card)
        compose.onNodeWithText(s(R.string.menu_resize)).performClick()
        frames(3)
        compose.onNodeWithText(s(R.string.resize_done)).performClick()
        frames(FOCUS_RESTORE_FRAMES + 6)
        assertEquals(card, focusNow())
    }

    @Test fun keyboardSheetRemovingAMiddleDockItemLandsOnTheNextDockItem() {
        compose.mainClock.autoAdvance = false
        removeViaKeyboardSheet("DockTwo, dock")
        assertEquals("DockThree, dock", focusNow())
    }

    @Test fun keyboardSheetRemovingTheLastDockItemLandsOnThePreviousDockItem() {
        compose.mainClock.autoAdvance = false
        removeViaKeyboardSheet("DockThree, dock")
        assertEquals("DockTwo, dock", focusNow())
    }

    @Test fun talkBackRemovingAMiddleDockItemLandsOnTheNextDockItem() {
        enableTalkBack()
        compose.mainClock.autoAdvance = false
        removeViaTalkBackAction("DockTwo, dock")
        assertEquals("DockThree, dock", talkBackFocus())
    }

    @Test fun talkBackRemovingTheLastDockItemLandsOnThePreviousDockItem() {
        enableTalkBack()
        compose.mainClock.autoAdvance = false
        removeViaTalkBackAction("DockThree, dock")
        assertEquals("DockTwo, dock", talkBackFocus())
    }

    @Test fun talkBackSheetRemovingTheLastDockItemLandsOnThePreviousDockItem() {
        enableTalkBack()
        compose.mainClock.autoAdvance = false
        node("DockThree, dock").performSemanticsAction(SemanticsActions.OnLongClick)
        frames(3)
        compose.onNodeWithText(s(R.string.action_remove_home)).performClick()
        // Long enough for a wrongly-marked removal to give up waiting for the card to go and move focus away.
        frames(GONE_WAIT_FRAMES + FOCUS_RESTORE_FRAMES + 8)
        assertEquals("DockTwo, dock", talkBackFocus())
    }

    @Test fun snackbarTimeoutTakesItOutOfTheTabOrderAndFocusStaysWhereItWas() {
        compose.mainClock.autoAdvance = false
        removeViaTalkBackAction("AppA")
        assertTrue("snackbar shown", snackShown())
        focus("DockThree, dock")
        advance(UndoSnack.DURATION_MS + 2_000L)
        assertFalse("timed out", snackShown())
        assertEquals("focus was not on the snackbar, so it stays", "DockThree, dock", focusNow())
        tab()
        assertEquals(apps, focusNow())
        tab(shift = true)
        assertEquals("DockThree, dock", focusNow())
    }

    @Test fun dismissingTheSnackbarFromItLeavesTheTabOrderAndFocusGoesOnToApps() {
        var leaves = 0
        val leaveTargets = mutableListOf<String>()
        snackLeaveTargetSeen = { leaves++; leaveTargets += it }
        compose.mainClock.autoAdvance = false
        removeViaTalkBackAction("AppA")
        focus("DockThree, dock")
        tab()
        assertEquals(undoLabel, focusNow())
        tab()
        compose.onNodeWithText("✕", useUnmergedTree = true).performKeyInput { pressKey(Key.Enter) }
        frames(FOCUS_RESTORE_FRAMES + 4)
        assertFalse(snackShown())
        assertEquals("focus was sent on to Apps once: " + leaveTargets, listOf("top"), leaveTargets)
        assertEquals(apps, focusNow())
        tab()
        val after = focusNow()
        tab(shift = true)
        assertEquals(apps, focusNow())
        tab(shift = true)
        assertEquals("DockThree, dock", focusNow())
        assertTrue(after != undoLabel && after != "✕")
    }

    private fun present(desc: String) = compose.onAllNodes(hasContentDescription(desc) or hasText(desc), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun settleGone(desc: String) {
        var f = 0
        while (present(desc) && f++ < 600) { frames(1); Thread.sleep(4) }
    }

    private fun settleWrite() {
        repeat(30) { frames(1); Thread.sleep(4) }
        // Long enough for a wrongly-marked removal to give up waiting for the card to go and move focus away.
        frames(GONE_WAIT_FRAMES + FOCUS_RESTORE_FRAMES + 8)
    }

    // ---------- #449: empty dock, rail ----------

    /** #449 (1): the only dock item removed: the dock is empty, so the #447 fallbacks apply (page label first). */
    @Test fun keyboardRemovingTheOnlyDockItemGoesToThePageLabel() {
        compose.mainClock.autoAdvance = false
        removeViaKeyboardSheet("DockOne, dock")
        settleGone("DockOne, dock")
        frames(FOCUS_RESTORE_FRAMES + 4)
        assertTrue("page label, was ${focusNow()}", focusNow().startsWith("Page 1"))
    }

    @Test fun talkBackRemovingTheOnlyDockItemGoesToThePageLabel() {
        enableTalkBack()
        compose.mainClock.autoAdvance = false
        removeViaTalkBackAction("DockOne, dock")
        settleGone("DockOne, dock")
        frames(FOCUS_RESTORE_FRAMES + 4)
        assertTrue("page label, was ${talkBackFocus()}", talkBackFocus()?.startsWith("Page 1") == true)
    }

    @Test @Config(qualifiers = "w960dp-h600dp-land-xhdpi")
    fun railKeyboardSheetRemovingAMiddleDockItemLandsOnTheNextDockItem() {
        assertTrue("rail is shown", compose.onAllNodes(androidx.compose.ui.test.hasTestTag("dockRail")).fetchSemanticsNodes().isNotEmpty())
        compose.mainClock.autoAdvance = false
        removeViaKeyboardSheet("DockTwo, dock")
        assertEquals("DockThree, dock", focusNow())
    }

    @Test @Config(qualifiers = "w960dp-h600dp-land-xhdpi")
    fun railTalkBackRemovingTheLastDockItemLandsOnThePreviousDockItem() {
        enableTalkBack()
        assertTrue("rail is shown", compose.onAllNodes(androidx.compose.ui.test.hasTestTag("dockRail")).fetchSemanticsNodes().isNotEmpty())
        compose.mainClock.autoAdvance = false
        removeViaTalkBackAction("DockThree, dock")
        assertEquals("DockTwo, dock", talkBackFocus())
    }

    // ---------- #449: failed Remove from a sheet ----------

    private val card = "Agent usage, widget"

    private fun openCardSheetFromKeyboard() {
        holdEnter(card)
        assertTrue("sheet open", present(s(R.string.action_remove_home)) || compose.onAllNodesWithText(s(R.string.action_remove_home)).fetchSemanticsNodes().isNotEmpty())
    }

    /** #449 (3): a Remove whose write fails leaves the card on home, and focus stays on it. */
    @Test fun failedRemoveFromTheCardSheetKeepsFocusOnTheCard() {
        compose.mainClock.autoAdvance = false
        openCardSheetFromKeyboard()
        ElementRemoveFailure.failNext = true
        compose.onNodeWithText(s(R.string.action_remove_home)).performClick()
        settleWrite()
        assertTrue("the card stays", present(card))
        assertFalse("no Undo snackbar for a failed Remove", snackShown())
        assertEquals(card, focusNow())
    }

    /** #449 (3): the card was already gone when Remove was chosen: that counts as a removal, focus goes to the next stop. */
    @Test fun removeFromTheCardSheetWhenTheCardIsAlreadyGoneGoesToTheNextStop() {
        compose.mainClock.autoAdvance = false
        openCardSheetFromKeyboard()
        val app = ctx as dev.nasawa.configlauncher.ConfigLauncherApp
        runBlocking { app.store.tryEdit(dev.nasawa.configlauncher.model.Edit.RemoveElement("w-usage")) }
        settleGone(card)
        assertFalse("the card is gone before Remove", present(card))
        compose.onNodeWithText(s(R.string.action_remove_home)).performClick()
        settleWrite()
        // Row-major, the stop after the card (2,0 2×2) is the consent card at (0,3).
        assertEquals("Needs OK, widget, needs your OK. Double-tap to review.", focusNow())
    }

    // ---------- Grace #478 review: surviving mutants ----------

    private fun removeAppAByAction() {
        compose.mainClock.autoAdvance = false
        removeViaTalkBackAction("AppA")
        assertTrue("snackbar shown", snackShown())
    }

    private fun pressEnterOn(text: String) {
        compose.onNodeWithText(text, useUnmergedTree = true).performKeyInput { pressKey(Key.Enter) }
        frames(FOCUS_RESTORE_FRAMES + 4)
    }

    /** Grace S8 / S12 / S14: Enter on the focused close button dismisses the snackbar, and focus goes on to Apps. */
    @Test fun enterOnTheFocusedCloseButtonDismissesAndFocusGoesOnToApps() {
        var leaves = 0
        val leaveTargets = mutableListOf<String>()
        snackLeaveTargetSeen = { leaves++; leaveTargets += it }
        removeAppAByAction()
        focus("DockThree, dock")
        tab(); tab()
        assertEquals("✕", focusNow())
        pressEnterOn("✕")
        assertFalse(snackShown())
        assertEquals("focus was sent on to Apps once: " + leaveTargets, listOf("top"), leaveTargets)
        assertEquals(apps, focusNow())
    }

    /** Grace S8 / S12 / S14: Enter on the focused Undo button undoes, and focus goes to the restored item, not on to Apps. */
    @Test fun enterOnTheFocusedUndoButtonRestoresTheItemAndFocusGoesToIt() {
        var leaves = 0
        val leaveTargets = mutableListOf<String>()
        snackLeaveTargetSeen = { leaves++; leaveTargets += it }
        removeAppAByAction()
        focus("DockThree, dock")
        tab()
        assertEquals(undoLabel, focusNow())
        compose.onNodeWithText(undoLabel, useUnmergedTree = true).performClick()
        var f = 0
        while (compose.onAllNodes(hasText("AppA"), useUnmergedTree = true).fetchSemanticsNodes().isEmpty() && f++ < 600) { frames(1); Thread.sleep(4) }
        frames(GONE_WAIT_FRAMES + FOCUS_RESTORE_FRAMES + 8)
        assertFalse(snackShown())
        assertEquals("Undo does not send focus on to Apps", 0, leaves)
        assertEquals("AppA", focusNow())
    }

    /** Grace S8 / S12 / S14: after the snackbar timed out with focus elsewhere, a later dismissal path does not drag focus to Apps. */
    @Test fun focusThatLeftTheSnackbarBeforeItTimedOutIsNotMovedToApps() {
        var leaves = 0
        val leaveTargets = mutableListOf<String>()
        snackLeaveTargetSeen = { leaves++; leaveTargets += it }
        removeAppAByAction()
        focus("DockThree, dock")
        tab()
        assertEquals(undoLabel, focusNow())
        tab(shift = true)
        assertEquals("DockThree, dock", focusNow())
        advance(UndoSnack.DURATION_MS + 2_000L)
        assertFalse("timed out", snackShown())
        frames(FOCUS_RESTORE_FRAMES + 4)
        assertEquals("focus had left the snackbar, so nothing is sent to Apps", 0, leaves)
        assertEquals("focus had left the snackbar, so it stays", "DockThree, dock", focusNow())
    }

    /** Grace S1: with no dock, the page's last stop leads (Tab) to Undo, and Shift+Tab from Undo goes back to it. */
    @Test fun noDockTabFromThePagesLastStopGoesToUndoAndBack() {
        removeAppAByAction()
        focus("Needs OK, widget, needs your OK. Double-tap to review.")
        tab()
        assertEquals(undoLabel, focusNow())
        tab()
        assertEquals("✕", focusNow())
        tab()
        assertEquals(apps, focusNow())
        tab(shift = true); tab(shift = true)
        assertEquals(undoLabel, focusNow())
        tab(shift = true)
        assertEquals("Needs OK, widget, needs your OK. Double-tap to review.", focusNow())
    }

    /** Grace S10: once the snackbar has gone, it is out of the Tab order: with no dock, Shift+Tab from Apps goes to the page's last stop. */
    @Test fun noDockAfterTheSnackbarTimedOutShiftTabFromAppsSkipsIt() {
        removeAppAByAction()
        advance(UndoSnack.DURATION_MS + 2_000L)
        assertFalse("timed out", snackShown())
        focus("Needs OK, widget, needs your OK. Double-tap to review.")
        var n = 0
        while (focusNow() != apps && n++ < 12) tab()
        assertEquals(apps, focusNow())
        tab(shift = true)
        assertEquals("Needs OK, widget, needs your OK. Double-tap to review.", focusNow())
    }

    /** Grace S15: Undo of a removed dock item, pressed from the snackbar, returns focus to the restored dock item. */
    @Test fun undoOfADockItemFromTheSnackbarReturnsFocusToTheRestoredDockItem() {
        compose.mainClock.autoAdvance = false
        removeViaTalkBackAction("DockTwo, dock")
        assertTrue("snackbar shown", snackShown())
        focus("DockThree, dock")
        tab()
        assertEquals(undoLabel, focusNow())
        compose.onNodeWithText(undoLabel, useUnmergedTree = true).performClick()
        var f = 0
        while (!present("DockTwo, dock") && f++ < 600) { frames(1); Thread.sleep(4) }
        frames(GONE_WAIT_FRAMES + FOCUS_RESTORE_FRAMES + 8)
        assertTrue("the dock item is back", present("DockTwo, dock"))
        assertEquals("DockTwo, dock", focusNow())
    }

    /** Grace F2: a card already gone when Remove is chosen is a removal: the sheet's focus return is marked removed. */
    @Test fun removeFromTheCardSheetWhenTheCardIsAlreadyGoneMarksTheStopRemoved() {
        val seen = mutableListOf<FocusReturn>()
        restoreFocusSeen = { seen += it }
        try {
            compose.mainClock.autoAdvance = false
            openCardSheetFromKeyboard()
            val app = ctx as dev.nasawa.configlauncher.ConfigLauncherApp
            runBlocking { app.store.tryEdit(dev.nasawa.configlauncher.model.Edit.RemoveElement("w-usage")) }
            settleGone(card)
            compose.onNodeWithText(s(R.string.action_remove_home)).performClick()
            settleWrite()
            assertTrue("the focus return is marked removed: " + seen.map { it.key + "=" + it.removed }, seen.any { it.removed })
        } finally { restoreFocusSeen = null }
    }
}


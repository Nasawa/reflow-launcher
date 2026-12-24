package dev.nasawa.configlauncher.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.junit4.createComposeRule
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Recheck 21 slice 2: after `Allow`, the approved card (`l:<id>`) can arrive after the prompt closes while a neighbour is
 * already attached. The restore must wait for the approved card itself (bounded) and fall back to a neighbour if it never
 * comes. Drives [HomeTab.restoreFocus] directly on a fake clock and records, through [restoreFocusTried], which attached
 * stops each input-focus attempt saw.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AllowFocusLateCardTest {
    @get:Rule val rule = createComposeRule()

    private val tab = HomeTab()
    private val chain = TabChain(listOf("l:w-ok", "i:a-b", "i:a-c"))
    private lateinit var scope: CoroutineScope
    /** Attached stops at each attempt, in restore order. */
    private val attempts = mutableListOf<List<String>>()

    private fun setUp() {
        tab.register("p", chain)
        tab.currentPage = { "p" }
        rule.mainClock.autoAdvance = false
        rule.setContent { scope = rememberCoroutineScope(); Box(androidx.compose.ui.Modifier) }
        frames(2)
        // Neighbours are attached from the start; the approved card is not.
        tab.holder("i:a-b").attached = true
        tab.holder("i:a-c").attached = true
        tab.holder("l:w-ok").attached = false
        restoreFocusTried = { attached, _ -> attempts += attached }
    }

    @After fun clearHook() { restoreFocusTried = null }

    private fun frames(n: Int) {
        repeat(n) { rule.mainClock.advanceTimeByFrame(); org.robolectric.shadows.ShadowLooper.idleMainLooper() }
    }

    private fun restore(fr: FocusReturn) {
        scope.launch { tab.restoreFocus(fr, accessibility = false, inputFocus = true) }
        frames(1)
    }

    private val allow = FocusReturn("l:w-ok", listOf("i:a-b", "i:a-c"), arriving = true, awaitSelf = true)

    @Test fun waitsForTheApprovedCardWhileANeighbourIsAlreadyAttached() {
        setUp()
        restore(allow)
        frames(20)
        assertEquals("no focus attempt while the approved card is on its way, not $attempts", emptyList<List<String>>(), attempts)
        tab.holder("l:w-ok").attached = true
        frames(FOCUS_RESTORE_FRAMES + 4)
        assertTrue("attempts started once the card arrived", attempts.isNotEmpty())
        assertTrue("every attempt sees the approved card first: $attempts", attempts.all { it.first() == "l:w-ok" })
    }

    @Test fun fallsBackToTheNeighbourWhenTheApprovedCardNeverArrives() {
        setUp()
        restore(allow)
        frames(GONE_WAIT_FRAMES - 5)
        assertEquals("still waiting within the bound", emptyList<List<String>>(), attempts)
        frames(FOCUS_RESTORE_FRAMES + 12)
        assertTrue("falls back after the bound", attempts.isNotEmpty())
        assertEquals("i:a-b", attempts.last().first())
    }

    @Test fun withoutAwaitSelfAnArrivingStopStopsWaitingAtAnAttachedNeighbour() {
        // Undo keeps its old rule: any of the card's possible stops ends the wait.
        setUp()
        restore(FocusReturn("l:w-ok", listOf("i:a-b", "i:a-c"), arriving = true))
        frames(FOCUS_RESTORE_FRAMES + 4)
        assertTrue("did not wait for l:w-ok", attempts.isNotEmpty())
    }
}

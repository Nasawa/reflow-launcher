package dev.nasawa.configlauncher.ui

import android.content.Context
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.filter
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.input.key.Key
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
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/**
 * Recheck 21 slice 2: after `Allow`, input focus (and so the focus outline) comes back only for TalkBack touch exploration
 * or a keyboard, not because some other accessibility service is on. Robolectric starts windows outside touch mode, so the
 * tests that model a touch user put the window in touch mode first (existing `windowTouchMode` helper).
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class HomeAllowFocusOutlineTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val seed = HomeScreenSeed.rule(
        pageItems = listOf(
            HomeScreenSeed.app("a-b", "AppB", 1, 0, HomeScreenSeed.ABSENT),
        ),
        extraElements = listOf(HomeScreenSeed.consentCard("w-ok", 0, 3)),
    )
    @get:Rule val chain: RuleChain = RuleChain.outerRule(seed).around(compose)

    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()

    private fun labels(n: androidx.compose.ui.semantics.SemanticsNode): List<String> =
        listOfNotNull(n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" "),
            n.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }) + n.children.flatMap(::labels)

    private fun focused(): List<String> = compose.onAllNodes(
        SemanticsMatcher("input-focused") { it.config.getOrNull(SemanticsProperties.Focused) == true }, useUnmergedTree = true,
    ).fetchSemanticsNodes().map { n -> labels(n).firstOrNull() ?: "?" }

    /** An accessibility service is on, but it is not a screen reader (no touch exploration). */
    private fun otherServiceOn() {
        val am = ctx.getSystemService(Context.ACCESSIBILITY_SERVICE) as android.view.accessibility.AccessibilityManager
        org.robolectric.Shadows.shadowOf(am).setEnabled(true)
        org.robolectric.Shadows.shadowOf(am).setTouchExplorationEnabled(false)
        org.robolectric.Shadows.shadowOf(am).setEnabledAccessibilityServiceList(listOf(android.accessibilityservice.AccessibilityServiceInfo()))
        compose.activityRule.scenario.recreate()
        compose.waitForIdle()
    }

    private fun talkBackOn() {
        val am = ctx.getSystemService(Context.ACCESSIBILITY_SERVICE) as android.view.accessibility.AccessibilityManager
        org.robolectric.Shadows.shadowOf(am).setEnabled(true)
        org.robolectric.Shadows.shadowOf(am).setTouchExplorationEnabled(true)
        org.robolectric.Shadows.shadowOf(am).setEnabledAccessibilityServiceList(listOf(android.accessibilityservice.AccessibilityServiceInfo()))
        compose.activityRule.scenario.recreate()
        compose.waitForIdle()
    }

    private fun touch() {
        compose.runOnUiThread { windowTouchMode(compose.onRoot().fetchSemanticsNode().root as android.view.View, true) }
        compose.waitForIdle()
    }

    private fun openPrompt() {
        compose.onAllNodes(SemanticsMatcher("the consent tile, clickable") { n -> n.config.contains(SemanticsActions.OnClick) && labels(n).any { it.startsWith("Needs OK") } }, useUnmergedTree = true)
            .onFirst().performTouchInput { click() }
        compose.waitForIdle()
        assertTrue("the prompt is showing", ShadowDialog.getLatestDialog()?.isShowing == true)
    }

    private fun allow() {
        openPrompt()
        compose.onNodeWithText(ctx.getString(R.string.consent_allow)).performTouchInput { click() }
        compose.waitForIdle()
        repeat(GONE_WAIT_FRAMES / 3 + FOCUS_RESTORE_FRAMES + 4) { compose.waitForIdle() }
    }

    @Test fun touchUserWithAnotherAccessibilityServiceGetsNoFocusOutlineAfterAllow() {
        otherServiceOn()
        touch()
        allow()
        val f = focused()
        assertEquals("no input focus, so no outline, not $f", emptyList<String>(), f)
    }

    @Test fun talkBackUserGetsFocusBackOnTheApprovedCardAfterAllow() {
        talkBackOn()
        // Grace #550 N1: in touch mode, so the test fails if the gate ignores touch exploration.
        touch()
        allow()
        val f = focused()
        assertEquals("focus is on the approved card, not $f", listOf("Needs OK, widget"), f)
    }

    @Test fun keyboardUserWithAnotherAccessibilityServiceKeepsKeyboardFocusOnTheApprovedCard() {
        otherServiceOn()
        compose.onRoot().performKeyInput { pressKey(Key.Tab) }
        compose.waitForIdle()
        allow()
        val f = focused()
        assertEquals("keyboard focus is on the approved card, not $f", listOf("Needs OK, widget"), f)
    }
}

package dev.nasawa.configlauncher.ui

import android.content.Context
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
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

/**
 * #443 nit: on a single untitled page there is no page label and no dots, so after the last page stop is
 * removed keyboard focus falls back to the top bar, even if it was on the dock. Dropping `top.requestFocus()`
 * when the page/dots cannot take input focus leaves it on the dock and fails this (TalkBack is off).
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class HomeFocusTopBarFallbackTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val seed = HomeScreenSeed.rule(pageItems = emptyList())
    @get:Rule val chain: RuleChain = RuleChain.outerRule(seed).around(compose)

    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()
    private val card = "Agent usage, widget"

    private fun said(n: androidx.compose.ui.semantics.SemanticsNode): String =
        n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ")
            ?: n.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }
            ?: "?"

    private fun keyboardFocus(): List<String> = compose.onAllNodes(
        SemanticsMatcher("input-focused") { it.config.getOrNull(SemanticsProperties.Focused) == true },
        useUnmergedTree = false,
    ).fetchSemanticsNodes().map(::said)

    private fun tab() {
        compose.onAllNodes(isRoot()).onFirst().performKeyInput { pressKey(Key.Tab) }
        compose.waitForIdle()
    }

    private fun labels(n: androidx.compose.ui.semantics.SemanticsNode): List<String> =
        listOfNotNull(n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" "),
            n.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }) + n.children.flatMap(::labels)

    @Test fun removingTheOnlyStopOnASinglePageReturnsKeyboardFocusToTheTopBar() {
        val am = ctx.getSystemService(Context.ACCESSIBILITY_SERVICE) as android.view.accessibility.AccessibilityManager
        assertTrue("TalkBack is off", !am.isEnabled)
        compose.waitForIdle()
        // Park keyboard focus on the dock, then remove the only page stop: the fallback must not leave it there.
        var n = 0
        while (keyboardFocus().none { "DockApp" in it } && n++ < 20) tab()
        assertTrue("keyboard focus reached the dock (was ${keyboardFocus()})", keyboardFocus().any { "DockApp" in it })

        compose.mainClock.autoAdvance = false
        val remove = ctx.getString(R.string.action_remove_home)
        val node = compose.onAllNodes(SemanticsMatcher("card remove") { n ->
            n.config.getOrNull(SemanticsActions.CustomActions)?.any { it.label == remove } == true && labels(n).any { card in it }
        }, useUnmergedTree = true).fetchSemanticsNodes().first()
        val action = node.config.getOrNull(SemanticsActions.CustomActions)!!.first { it.label == remove }
        compose.runOnUiThread { action.action() }
        var frames = 0
        while (compose.onAllNodes(SemanticsMatcher("card") { n -> labels(n).any { card in it } }, useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty() && frames++ < 600) {
            compose.mainClock.advanceTimeByFrame(); Thread.sleep(2)
        }
        assertTrue("the card was removed", frames < 600)
        repeat(FOCUS_RESTORE_FRAMES + 4) { compose.mainClock.advanceTimeByFrame() }
        val focus = keyboardFocus()
        assertEquals("keyboard focus is on the top bar, not left on the dock (was $focus)", listOf("Apps"), focus)
    }
}

package dev.nasawa.configlauncher.ui

import android.app.Dialog
import android.content.Context
import android.view.View
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.MainActivity
import dev.nasawa.configlauncher.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/**
 * Grace's #441 note: focus return also serves a keyboard with TalkBack off. Tab (or any key) puts the window in
 * keyboard input mode; closing the Permissions page then puts keyboard focus back on the card. Narrowing the
 * `inputFocus` condition to "an accessibility service is on" fails this.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class HomeKeyboardFocusReturnTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val seed = HomeScreenSeed.rule(
        pageItems = listOf(
            HomeScreenSeed.folder("f-folder", "Folder", 0, 0),
            HomeScreenSeed.app("a-b", "AppB", 1, 0, HomeScreenSeed.ABSENT),
            HomeScreenSeed.app("a-a", "AppA", 0, 1, HomeScreenSeed.ABSENT),
        ),
    )
    @get:Rule val chain: RuleChain = RuleChain.outerRule(seed).around(compose)

    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()
    private val card = "Agent usage, widget"

    private fun keyboardFocus(): List<String> = compose.onAllNodes(
        SemanticsMatcher("input-focused") { it.config.getOrNull(SemanticsProperties.Focused) == true }, useUnmergedTree = true,
    ).fetchSemanticsNodes().map { n -> n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ") ?: "?" }

    private fun back() {
        compose.runOnUiThread {
            val d: Dialog? = ShadowDialog.getLatestDialog()
            if (d != null && d.isShowing) d.onBackPressed() else compose.activity.onBackPressedDispatcher.onBackPressed()
        }
        compose.waitForIdle()
    }

    @Test fun closingThePermissionsPageReturnsKeyboardFocusToTheCardWithTalkBackOff() {
        val am = ctx.getSystemService(Context.ACCESSIBILITY_SERVICE) as android.view.accessibility.AccessibilityManager
        assertTrue("TalkBack is off", !am.isEnabled)
        // A key press: keyboard input mode, as when someone tabs around home.
        compose.onRoot().performKeyInput { pressKey(Key.Tab) }
        compose.waitForIdle()
        assertTrue("not on the card yet: ${keyboardFocus()}", keyboardFocus().none { card in it })
        val node = compose.onNodeWithContentDescription(card, useUnmergedTree = true).fetchSemanticsNode()
        val action = node.config.getOrNull(SemanticsActions.CustomActions)!!.first { it.label == ctx.getString(R.string.widget_action_permissions) }
        compose.runOnUiThread { action.action() }
        compose.waitForIdle()
        assertTrue("the detail page is showing", ShadowDialog.getLatestDialog()?.isShowing == true)
        back()
        repeat(FOCUS_RESTORE_FRAMES + 4) { compose.waitForIdle() }
        assertTrue("keyboard focus is back on the card, not ${keyboardFocus()}", keyboardFocus().any { card in it })
    }
}

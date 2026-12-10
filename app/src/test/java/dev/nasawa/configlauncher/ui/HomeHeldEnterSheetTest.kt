package dev.nasawa.configlauncher.ui

import android.content.Context
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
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
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.MainActivity
import dev.nasawa.configlauncher.R
import dev.nasawa.configlauncher.hosted.LongPressHostView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * #190: a held Enter on a real keyboard sends a down, key repeats about every 50 ms, then an up. The first repeat opens
 * the item sheet; the sheet is a new window, so the rest of the hold (more repeats and the key up) reaches the sheet,
 * not the tile. Those events must not act on or close the sheet; only a fresh key down (repeat 0) means anything to it.
 * Raw key events, because performKeyInput cannot send repeats for a key already down.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class HomeHeldEnterSheetTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val seed = HomeScreenSeed.rule(
        pageItems = listOf(
            HomeScreenSeed.folder("f-folder", "Folder", 0, 0),
            HomeScreenSeed.app("a-a", "AppA", 0, 1, HomeScreenSeed.ABSENT),
        ),
        extraElements = listOf(HomeScreenSeed.consentCard("w-ok", 0, 3), HomeScreenSeed.widget("w-gal", 2, 2)),
        hostedProvider = true, boundWidget = "w-gal" to 7,
    )
    @get:Rule val chain: RuleChain = RuleChain.outerRule(seed).around(compose)

    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()
    private fun s(id: Int) = ctx.getString(id)
    private val card = "Agent usage, widget"

    private fun focus(n: androidx.compose.ui.test.SemanticsNodeInteraction) {
        compose.runOnIdle { n.fetchSemanticsNode().config[SemanticsActions.RequestFocus].action!!.invoke() }
    }

    private fun said(n: androidx.compose.ui.semantics.SemanticsNode): String =
        (n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ")
            ?: n.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }).orEmpty()
    private fun focused(): String = compose.onAllNodes(SemanticsMatcher("focused") { it.config.getOrNull(SemanticsProperties.Focused) == true })
        .fetchSemanticsNodes().joinToString("|") { said(it) }

    /** Tab to the stop an icon or folder is read as (their nodes take keyboard focus through the tree, not a semantics action). */
    private fun tabTo(name: String) {
        compose.waitForIdle()
        var n = 0
        while (focused() != name) {
            assertTrue("never reached $name (last was ${focused()})", n++ < 30)
            compose.onAllNodes(androidx.compose.ui.test.isRoot()).onFirst().performKeyInput { pressKey(Key.Tab) }
            compose.waitForIdle()
        }
    }

    private fun send(view: View, action: Int, repeat: Int, t: Long, key: Int = KeyEvent.KEYCODE_ENTER, flags: Int = 0) {
        compose.runOnUiThread { view.dispatchKeyEvent(KeyEvent(0L, t, action, key, repeat, 0, 0, 0, flags)) }
        compose.waitForIdle()
    }

    private fun sheetView(text: String): View = compose.onAllNodesWithText(text).fetchSemanticsNodes().last().root as View
    private fun shown(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    private fun holdOnTile(sheetRow: String, repeats: Int = 6) {
        val root = compose.activity.window.decorView
        send(root, KeyEvent.ACTION_DOWN, 0, 0L)
        send(root, KeyEvent.ACTION_DOWN, 1, 500L)
        assertTrue("the first repeat opened the sheet", shown(sheetRow))
        val sheet = sheetView(sheetRow)
        for (r in 2..repeats) send(sheet, KeyEvent.ACTION_DOWN, r, 500L + 50L * r)
        send(sheet, KeyEvent.ACTION_UP, 0, 900L)
    }

    private fun assertQuiet(sheetRow: String) {
        assertTrue("the sheet is still open after the key up", shown(sheetRow))
        assertTrue("edit mode was not entered", !shown(s(R.string.done)))
    }

    @Test fun aHeldEnterOnAnIconKeepsTheSheetOpenAfterTheRelease() {
        tabTo("AppA"); holdOnTile(s(R.string.action_remove_home))
        assertQuiet(s(R.string.action_remove_home))
    }

    @Test fun aHeldEnterOnAFolderKeepsTheSheetOpenAfterTheRelease() {
        tabTo("Folder"); holdOnTile(s(R.string.action_remove_home))
        assertQuiet(s(R.string.action_remove_home))
    }

    @Test fun aHeldEnterOnACardKeepsTheSheetOpenAfterTheRelease() {
        tabTo(card); holdOnTile(s(R.string.widget_action_permissions))
        assertQuiet(s(R.string.widget_action_permissions))
    }

    @Test fun aHeldEnterOnAConsentTileKeepsTheSheetOpenAfterTheRelease() {
        val n = compose.onNode(SemanticsMatcher("consent tile") { it.config.getOrNull(SemanticsProperties.ContentDescription)?.any { d -> "Needs OK" in d } == true }, useUnmergedTree = true)
        focus(n)
        holdOnTile(s(R.string.widget_action_review))
        assertQuiet(s(R.string.widget_action_review))
    }

    private fun hostView(): LongPressHostView {
        fun find(v: View): LongPressHostView? = if (v is LongPressHostView) v else (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
        return find(compose.activity.window.decorView)!!
    }

    @Test fun aHeldEnterOnAHostedWidgetOpensTheLauncherSheetAndTheReleaseDoesNothing() {
        compose.waitForIdle()
        val host = hostView()
        send(host, KeyEvent.ACTION_DOWN, 0, 0L)
        send(host, KeyEvent.ACTION_DOWN, 1, 500L)
        assertTrue("the first repeat opened the sheet", shown(s(R.string.action_edit_layout)))
        val sheet = sheetView(s(R.string.action_edit_layout))
        for (r in 2..6) send(sheet, KeyEvent.ACTION_DOWN, r, 500L + 50L * r)
        send(sheet, KeyEvent.ACTION_UP, 0, 900L)
        assertQuiet(s(R.string.action_edit_layout))
    }
}

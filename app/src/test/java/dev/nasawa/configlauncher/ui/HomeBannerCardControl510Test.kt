package dev.nasawa.configlauncher.ui

import android.view.View
import android.view.ViewGroup
import android.widget.Button
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.MainActivity
import dev.nasawa.configlauncher.R
import dev.nasawa.configlauncher.hosted.LongPressHostView
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import androidx.compose.ui.focus.FocusManager
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * #510 screen level (recheck 13 row 229): touching the permissions banner's close button with focus on a card's inner
 * button (Reload data) keeps focus on that button; with focus on the card's own stop it stays there. Never the page label.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class HomeBannerCardControl510Test {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val seed = HomeScreenSeed.rule(
        pageItems = listOf(
            HomeScreenSeed.folder("f-folder", "Folder", 0, 0),
            HomeScreenSeed.app("a-a", "AppA", 0, 3),
        ),
        extraPages = 1, cx = 2, cy = 0,
        layouts = """{"2x2":[{"type":"row","children":[{"type":"button","label":"Refresh","tap":{"kind":"ui.reload"}}]},{"type":"metric","label":"CPU","value":"12"}]}""", extraElements = listOf(HomeScreenSeed.consentCard("w-ok", 2, 3)),
    )
    @get:Rule val chain: RuleChain = RuleChain.outerRule(seed).around(compose)
    private val ctx get() = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val seen = mutableListOf<String>()
    private var fm: FocusManager? = null
    @Before fun hooks() { HomeTab.focusManagerSeen = { fm = it }; HomeTab.bannerFocusSeen = { seen += it }; compose.waitForIdle() }
    @After fun clearHooks() { HomeTab.focusManagerSeen = null; HomeTab.bannerFocusSeen = null }

    private fun said(n: SemanticsNode): String =
        (n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ")
            ?: n.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }).orEmpty()

    private fun composeFocused(): String? =
        compose.onAllNodes(SemanticsMatcher("focused") { it.config.getOrNull(SemanticsProperties.Focused) == true })
            .fetchSemanticsNodes().singleOrNull()?.let(::said)

    private fun hostView(): LongPressHostView? {
        fun find(v: View): LongPressHostView? =
            if (v is LongPressHostView) v
            else (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
        return find(compose.activity.window.decorView)
    }

    private fun focused(): String? {
        (hostView()?.findFocus() as? Button)?.let { return it.text.toString() }
        return composeFocused()
    }

    private fun tab() { compose.runOnUiThread { windowTouchMode(compose.activity.window.decorView, false) }; compose.onRoot().performKeyInput { pressKey(Key.Tab) }; compose.waitForIdle() }
    private fun tabTo(label: String, max: Int = 24) {
        var n = 0
        while (focused()?.startsWith(label) != true) { assertTrue("Tab never reached " + label + " (focus " + focused() + ")", n++ < max); tab() }
    }
    private fun settle() { repeat(FOCUS_RESTORE_FRAMES + 4) { compose.waitForIdle() } }
    private fun dismiss() = compose.onNode(SemanticsMatcher("Dismiss") { said(it) == "Dismiss" })
    private fun bannerShown() = compose.onAllNodes(SemanticsMatcher("Dismiss") { said(it) == "Dismiss" }, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun enterTouchMode() {
        compose.runOnUiThread {
            val decor = compose.activity.window.decorView
            val root: Any = android.view.View::class.java.getDeclaredMethod("getViewRootImpl").apply { isAccessible = true }.invoke(decor)!!
            root.javaClass.getDeclaredMethod("ensureTouchMode", Boolean::class.javaPrimitiveType).apply { isAccessible = true }.invoke(root, true)
        }
        compose.waitForIdle()
    }

    private fun takeFocusAway() {
        enterTouchMode()
        compose.runOnUiThread { fm!!.clearFocus(force = true) }
        compose.waitForIdle()
    }

    /** The A51 order on the close button: focus lost before the finger lands, then the click. */
    private fun touchClose() {
        takeFocusAway()
                dismiss().performTouchInput { click() }
        settle()
    }

    private fun labels(n: SemanticsNode): List<String> =
        listOfNotNull(n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" "),
            n.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }) + n.children.flatMap(::labels)

    private fun removeViaTalkBackAction(desc: String) {
        val label = ctx.getString(R.string.action_remove_home)
        val n = compose.onAllNodes(SemanticsMatcher("offers " + label) { x ->
            x.config.getOrNull(SemanticsActions.CustomActions)?.any { it.label == label } == true && labels(x).any { desc in it }
        }, useUnmergedTree = true).fetchSemanticsNodes().first()
        compose.runOnUiThread { n.config.getOrNull(SemanticsActions.CustomActions)!!.first { it.label == label }.action() }
        compose.waitForIdle()
        val undo = ctx.getString(R.string.merge_undo)
        assertTrue("snackbar shown", compose.onAllNodesWithText(undo, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
    }

    private fun rootFocus(): String {
        val f = compose.activity.window.decorView.findFocus() ?: return "null"
        return f.javaClass.simpleName + (if (f is Button) "(" + f.text + ")" else "") + "#" + Integer.toHexString(System.identityHashCode(f))
    }

    @Test fun closeWithFocusOnTheCardsReloadButtonKeepsThatButton() {
        compose.waitForIdle()
        assertTrue("the banner is shown", bannerShown())
        tabTo("Reload data")
        touchClose()
        assertFalse("the banner collapsed", bannerShown())
        assertEquals("Reload data", focused())
    }

    @Test fun closeWithFocusOnTheCardsOwnStopKeepsThatStop() {
        compose.waitForIdle()
        tabTo("Agent usage")
        touchClose()
        assertEquals("Agent usage, widget", focused())
    }

    /** #510: a plain touch on close (focus not taken away beforehand) with focus on the card's Reload data button keeps it there. */
    @Test fun aPlainTouchOnCloseWithFocusOnTheCardsReloadButtonKeepsThatButton() {
        compose.waitForIdle()
        tabTo("Reload data")
        dismiss().performTouchInput { click() }
        settle()
        assertFalse("the banner collapsed", bannerShown())
        assertEquals("Reload data", focused())
    }

    /**
     * Grace #516 should-fix 2 (mutant R02): focus on the card's Reload data button; during the close touch the card's layout is
     * rewritten without that button. The held control is gone, so focus goes to the card's own stop, not the page label.
     */
    @Test fun closeWhoseHeldCardControlIsGoneEndsOnTheCardsOwnStop() {
        compose.waitForIdle()
        tabTo("Reload data")
        compose.runOnUiThread { windowTouchMode(compose.activity.window.decorView, true) }
        compose.waitForIdle()
        dismiss().performTouchInput { down(center) }
        val app = ApplicationProvider.getApplicationContext<dev.nasawa.configlauncher.ConfigLauncherApp>()
        val src = java.io.File(app.filesDir, "config/source/launcher.json")
        val json = kotlinx.serialization.json.Json.parseToJsonElement(src.readText()) as kotlinx.serialization.json.JsonObject
        val els = (json["elements"] as kotlinx.serialization.json.JsonArray).map { e ->
            val o = e as kotlinx.serialization.json.JsonObject
            if ("layouts" in o) kotlinx.serialization.json.JsonObject(o + ("layouts" to kotlinx.serialization.json.Json.parseToJsonElement("""{"2x2":[{"type":"metric","label":"CPU","value":"12"}]}"""))) else o
        }
        src.writeText(kotlinx.serialization.json.JsonObject(json + ("elements" to kotlinx.serialization.json.JsonArray(els))).toString())
        kotlinx.coroutines.runBlocking { app.store.engine.flush() }
        assertTrue("the rewritten file was loaded", kotlinx.coroutines.runBlocking { app.store.engine.poll(force = true) })
        compose.waitForIdle()
        assertTrue("the Reload data button is gone", compose.onAllNodesWithText("Reload data", useUnmergedTree = true).fetchSemanticsNodes().isEmpty() &&
            compose.onAllNodes(SemanticsMatcher("Reload data") { said(it) == "Reload data" }, useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        dismiss().performTouchInput { up() }
        settle()
        assertFalse("the banner collapsed", bannerShown())
        assertEquals("Agent usage, widget", focused())
    }

    /**
     * Grace #516 should-fix 1: edit mode's + Page (a title-bar button with no focus record of its own) has focus when close is
     * touched. It can't be given back by name, so focus goes to the page label, not nowhere.
     */
    @Test fun closeWithFocusOnEditModesAddPageGoesToThePageLabel() {
        compose.waitForIdle()
        compose.onAllNodes(androidx.compose.ui.test.hasText("AppA") or androidx.compose.ui.test.hasContentDescription("AppA", substring = true))[0]
            .performTouchInput { longClick() }
        compose.waitForIdle()
        compose.onAllNodesWithText(ctx.getString(R.string.action_edit_layout))[0].performClick()
        compose.waitForIdle()
        assertTrue("edit mode", compose.onAllNodesWithText(ctx.getString(R.string.done)).fetchSemanticsNodes().isNotEmpty())
        assertTrue("the banner is shown in edit mode", bannerShown())
        tabTo(ctx.getString(R.string.edit_add_page_a11y))
        touchClose()
        assertFalse("the banner collapsed", bannerShown())
        assertTrue("focus is on the page label (was " + focused() + ")", focused()?.startsWith("Page 1") == true)
    }

    /**
     * Grace #516 nit (mutant R10): after a keyboard dismissal (focus on the page label) focus moves on to the card's Reload data
     * button; then the banner comes back and the page label is composed anew. The card's button keeps focus: a card control
     * counts as "something else has focus" for the #512 page-label refocus.
     */
    @Test fun theBannerComingBackLeavesFocusOnTheCardsReloadButton() {
        compose.waitForIdle()
        tabTo("Dismiss")
        compose.runOnUiThread { windowTouchMode(compose.activity.window.decorView, false) }; compose.onRoot().performKeyInput { pressKey(Key.Enter) }
        settle()
        assertFalse("the banner collapsed", bannerShown())
        assertTrue("focus on the page label (was " + focused() + ")", focused()?.startsWith("Page 1") == true)
        tabTo("Reload data")
        val app = ApplicationProvider.getApplicationContext<dev.nasawa.configlauncher.ConfigLauncherApp>()
        val src = java.io.File(app.filesDir, "config/source/launcher.json")
        val json = (kotlinx.serialization.json.Json.parseToJsonElement(src.readText()) as kotlinx.serialization.json.JsonObject).toMutableMap()
        json["elements"] = kotlinx.serialization.json.JsonArray((json["elements"] as kotlinx.serialization.json.JsonArray) + HomeScreenSeed.consentCard("w-ok2", 0, 4, 1, 1))
        src.writeText(kotlinx.serialization.json.JsonObject(json).toString())
        kotlinx.coroutines.runBlocking { app.store.engine.flush() }
        assertTrue("the rewritten file was loaded", kotlinx.coroutines.runBlocking { app.store.engine.poll(force = true) })
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        compose.waitForIdle(); settle()
        assertTrue("the banner is back", bannerShown())
        assertEquals("Reload data", focused())
    }
}

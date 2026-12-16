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
 * #512 (recheck 15 row 272): the banner coming back must not move focus from the page label, however old the process is.
 * The banner is dismissed by keyboard and brought back many times in one process, with other focus work in between, and
 * what [HomeTab] holds on to is counted each cycle: the counts must not grow, and every return keeps the page label.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class HomeBannerCycles512Test {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val seed = HomeScreenSeed.rule(
        pageItems = listOf(
            HomeScreenSeed.folder("f-folder", "Folder", 0, 0),
            HomeScreenSeed.app("a-b", "AppB", 1, 0, HomeScreenSeed.ABSENT),
            HomeScreenSeed.app("a-a", "AppA", 0, 1),
            HomeScreenSeed.app("a-c", "AppC", 1, 2),
        ),
        extraPages = 1,
        extraElements = listOf(HomeScreenSeed.consentCard("w-ok", 0, 3), HomeScreenSeed.widget("w-gal", 2, 2)),
        hostedProvider = true, boundWidget = "w-gal" to 7,
    )
    @get:Rule val chain: RuleChain = RuleChain.outerRule(seed).around(compose)
    private val ctx get() = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val seen = mutableListOf<String>()
    private var fm: FocusManager? = null
    @Before fun hooks() { HomeTab.focusManagerSeen = { fm = it }; HomeTab.bannerFocusSeen = { seen += it }; compose.waitForIdle() }
    @After fun clearHooks() { HomeTab.homeTabSeen = null; HomeTab.focusManagerSeen = null; HomeTab.bannerFocusSeen = null }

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

    private fun src() = java.io.File(ApplicationProvider.getApplicationContext<dev.nasawa.configlauncher.ConfigLauncherApp>().filesDir, "config/source/launcher.json")
    private fun setConsents(ids: List<String>) {
        val app = ApplicationProvider.getApplicationContext<dev.nasawa.configlauncher.ConfigLauncherApp>()
        val json = kotlinx.serialization.json.Json.parseToJsonElement(src().readText()).let { it as kotlinx.serialization.json.JsonObject }.toMutableMap()
        val els = (json["elements"] as kotlinx.serialization.json.JsonArray).filterNot { ((it as kotlinx.serialization.json.JsonObject)["id"] as kotlinx.serialization.json.JsonPrimitive).content.startsWith("w-ok") }
        val extra = ids.mapIndexed { n, id -> HomeScreenSeed.consentCard(id, if (id == "w-ok") 0 else 3, 4, 1, 1) }
        json["elements"] = kotlinx.serialization.json.JsonArray(els + extra)
        src().writeText(kotlinx.serialization.json.JsonObject(json).toString())
        kotlinx.coroutines.runBlocking { app.store.engine.flush() }
        val loaded = kotlinx.coroutines.runBlocking { app.store.engine.poll(force = true) }
        assertTrue("the rewritten file was loaded", loaded)
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        compose.waitForIdle(); settle()
    }
    private fun dismissByKeyboard() {
        tabTo("Dismiss")
        compose.runOnUiThread { windowTouchMode(compose.activity.window.decorView, false) }; compose.onRoot().performKeyInput { pressKey(Key.Enter) }
        settle()
        assertFalse("the banner collapsed", bannerShown())
        assertEquals("Page 1, page 1 of 2", focused())
    }


    private var tabRef: HomeTab? = null
    init { HomeTab.homeTabSeen = { tabRef = it } }
    private fun counts(): Map<String, Int> { var m: Map<String, Int> = emptyMap(); compose.runOnUiThread { m = tabRef!!.heldCountsForTest() }; return m }
    private fun pending(): Long = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).nextScheduledTaskTime.toMillis()

    private fun cycle(i: Int) {
        dismissByKeyboard()
        // The count goes down and up again: the dismissal follows it down, so the rise brings the banner back.
        setConsents(listOf("w-ok"))
        assertEquals("cycle " + i + ": the count going down leaves the page label", "Page 1, page 1 of 2", focused())
        setConsents(listOf("w-ok", "w-ok2"))
        assertTrue("cycle " + i + ": the banner is back", bannerShown())
        assertEquals("cycle " + i + ": the banner coming back leaves the page label", "Page 1, page 1 of 2", focused())
    }

    private fun key(k: Key) { compose.runOnUiThread { windowTouchMode(compose.activity.window.decorView, false) }; compose.onRoot().performKeyInput { pressKey(k) }; compose.waitForIdle(); settle() }
    private fun back() {
        val roots = compose.onAllNodes(androidx.compose.ui.test.isRoot())
        if (roots.fetchSemanticsNodes().size > 1) {
            val close = ctx.getString(R.string.close)
            val n = compose.onAllNodes(SemanticsMatcher(close) { (said(it) == close || said(it) == "Close sheet" || said(it) == "Back") && (it.config.contains(SemanticsActions.OnClick) || it.config.contains(SemanticsActions.Dismiss)) })
            val first = n.fetchSemanticsNodes().firstOrNull()
            if (first != null && first.config.contains(SemanticsActions.OnClick)) n[0].performSemanticsAction(SemanticsActions.OnClick)
            else if (first != null) n[0].performSemanticsAction(SemanticsActions.Dismiss)
            else roots[1].performKeyInput { pressKey(Key.Escape) }
        }
        else compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle(); settle()
    }

    private fun dismissByKeyboardFrom() {
        tabTo("Dismiss")
        compose.runOnUiThread { windowTouchMode(compose.activity.window.decorView, false) }; compose.onRoot().performKeyInput { pressKey(Key.Enter) }
        settle()
    }

    /**
     * Ageing, the way a long session does it: a layout write that changes the page's stops (a widget needing approval comes or
     * goes, an agent edit) while a grid tile has keyboard focus. Each one used to leave the old stop's requester noted as
     * focused forever, so the home screen believed something else had focus and the page label was not given focus back
     * when the banner returned: focus stayed on Apps.
     */
    private fun age(times: Int) {
        repeat(times) { n ->
            tabTo("Folder")
            setConsents(if (n % 2 == 0) listOf("w-ok", "w-ok2") else listOf("w-ok"))
            tab()
        }
        setConsents(listOf("w-ok", "w-ok2"))
    }

    @Test fun stopsNotedAsFocusedDoNotPileUpThroughLayoutWrites() {
        compose.waitForIdle()
        tabTo("Folder")
        val before = counts()
        age(6)
        tabTo("Folder")
        val after = counts()
        assertEquals("one stop noted as focused, the one that has it (" + after + ")", 1, after["focusedStops"])
        assertEquals("nothing else grows: " + before + " -> " + after, before - "focusedStops" - "holders", after - "focusedStops" - "holders")
    }

    @Test fun anAgedProcessStillKeepsThePageLabelOnEveryBannerReturn() {
        compose.waitForIdle()
        age(4)
        cycle(0)
        val first = counts()
        for (i in 1 until 8) {
            cycle(i)
            assertEquals("cycle " + i + ": what HomeTab holds stays flat", first, counts())
            assertEquals("cycle " + i + ": no callback left pending once settled", 0L, pending())
        }
    }
}

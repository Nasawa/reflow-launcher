package dev.nasawa.configlauncher.ui

import android.view.View
import android.view.ViewGroup
import android.widget.Button
import androidx.compose.ui.focus.FocusManager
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
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * #504 / #505 screen level (Grace #508 gaps): row 194 (snackbar Undo and X kept), the finger-up wiring in countTouches,
 * and row 195 (focus inside a hosted widget's views goes back to that view). Touches are modelled as in HomeBanner497Test.
 * The clock is the test's; no real clock.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class HomeBannerFocus504ScreenTest {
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

    // ---- row 194 ----

    @Test fun snackbarUndoKeepsFocusWhenTheBannerCloseIsTouched() {
        removeViaTalkBackAction("AppA")
        tabTo(ctx.getString(R.string.merge_undo))
        touchClose()
        assertFalse("the banner collapsed", bannerShown())
        assertEquals("focus is back on the snackbar's Undo", ctx.getString(R.string.merge_undo), focused())
        assertEquals(listOf("keep"), seen.distinct())
    }

    @Test fun snackbarDismissKeepsFocusWhenTheBannerCloseIsTouched() {
        removeViaTalkBackAction("AppA")
        tabTo("✕")
        touchClose()
        assertFalse("the banner collapsed", bannerShown())
        assertEquals("focus is back on the snackbar's X", "✕", focused())
        assertEquals(listOf("keep"), seen.distinct())
    }

    // ---- finger-up wiring ----

    @Test fun anEarlierGridTapThatLiftedDoesNotSpoilALaterGenuineCloseTouch() {
        tabTo("Apps")
        // Tap the empty grid: down, focus lost, up.
        // The device order: the window enters touch mode, then the grid finger's down is delivered, then focus goes.
        enterTouchMode()
        compose.onRoot().performTouchInput { down(androidx.compose.ui.geometry.Offset(width * 0.9f, height * 0.62f)) }
        compose.runOnUiThread { fm!!.clearFocus(force = true) }
        compose.waitForIdle()
        compose.onRoot().performTouchInput { up() }
        settle()
        tab()
        tabTo("AppB")
        touchClose()
        assertEquals("AppB", focused())
        assertEquals(listOf("keep"), seen.distinct())
    }

    // ---- row 195 ----

    @Test fun focusInsideTheHostedWidgetGoesBackToTheSameView() {
        compose.waitForIdle()
        val host = hostView()
        assertNotNull("the widget is bound and its host view is on screen", host)
        for (t in listOf("B1", "B2", "B3")) host!!.addView(Button(compose.activity).apply { text = t; isFocusable = true })
        compose.waitForIdle()
        tabTo("B2")
        touchClose()
        assertFalse("the banner collapsed", bannerShown())
        assertEquals("focus is back on the same view inside the widget", "B2", focused())
        assertEquals(listOf("keep"), seen.distinct())
    }
}

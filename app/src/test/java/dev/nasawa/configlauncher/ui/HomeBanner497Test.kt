package dev.nasawa.configlauncher.ui

import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.MainActivity
import dev.nasawa.configlauncher.R
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * #497 (Recheck 11): touching the permissions banner's close button with keyboard focus on the top bar (Apps, the more button) or
 * the page label dropped focus on the A51 (#491 fixed the dock and the grid only). The touch there costs the focused stop its focus
 * before the first pointer event reaches the button, so the stop is noted continuously and remembered when it is lost
 * ([HomeTab.noteFocus]).
 *  - Focus anywhere outside the banner: touching the close button keeps it where it was.
 *  - Focus on Review or the close button: touching the close button moves it to the page label, as Enter does.
 *  - It never ends with nothing focused (when something had focus), whichever stop it was.
 * The touch's cost is modelled the way the A51 shows it: [FocusManager.clearFocus] takes focus from every stop, and nothing takes
 * it back (the platform does not look for another stop). [losesFocusFirst] does it before the finger goes down;
 * [losesFocusBetween] between the down and the up (the #491 test's way).
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
open class HomeBanner497Test {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val seed = HomeScreenSeed.rule(
        pageItems = listOf(
            HomeScreenSeed.folder("f-folder", "Folder", 0, 0),
            HomeScreenSeed.app("a-b", "AppB", 1, 0, HomeScreenSeed.ABSENT),
        ),
        extraPages = 1,
        extraElementsFor = { listOf(HomeScreenSeed.consentCard("w-ok", 0, 3)) },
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

    private fun focused(): String? =
        compose.onAllNodes(SemanticsMatcher("focused") { it.config.getOrNull(SemanticsProperties.Focused) == true }).fetchSemanticsNodes().singleOrNull()?.let(::said)

    private fun tab() { compose.runOnUiThread { windowTouchMode(compose.activity.window.decorView, false) }; compose.runOnUiThread { windowPress(compose.activity, android.view.KeyEvent.KEYCODE_TAB) }; compose.waitForIdle() }
    private fun tabTo(label: String, max: Int = 14) {
        var n = 0
        while (focused()?.startsWith(label) != true) { assertTrue("Tab never reached " + label + " (focus " + focused() + ")", n++ < max); tab() }
    }
    private fun settle() { repeat(FOCUS_RESTORE_FRAMES + 4) { compose.waitForIdle() } }
    private fun dismiss() = compose.onNode(SemanticsMatcher("Dismiss") { said(it) == "Dismiss" })
    private fun bannerShown() = compose.onAllNodes(SemanticsMatcher("Dismiss") { said(it) == "Dismiss" }, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun onPage() = focused()?.startsWith("Page") == true || focused() == "Folder"
    private fun more() = ctx.getString(R.string.drawer_menu)

    /** What a touch does on Android before its first pointer event: the window goes into touch mode ([android.view.ViewRootImpl.ensureTouchMode]). */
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
        assertNull("nothing is focused (it is " + focused() + ")", focused())
    }

    private fun losesFocusFirst() {
        takeFocusAway()
        dismiss().performTouchInput { click() }
        settle()
    }

    private fun losesFocusBetween() {
        dismiss().performTouchInput { down(center) }
        takeFocusAway()
        dismiss().performTouchInput { up() }
        settle()
    }

    private fun keeps(label: String, touch: () -> Unit) {
        tabTo(label)
        touch()
        assertFalse("the banner collapsed", bannerShown())
        assertNotNull("never nothing focused; hand-off said " + seen, focused())
        assertTrue("focus is back on " + label + " (it is " + focused() + ")", focused()?.startsWith(label) == true)
        assertEquals(listOf("keep"), seen.distinct())
    }

    // ---- outside the banner: kept ----

    @Test fun appsKeepsFocusWhenTheTouchCostsItBeforeTheFingerLands() = keeps("Apps", ::losesFocusFirst)
    @Test fun appsKeepsFocusWhenTheTouchCostsItBetweenDownAndUp() = keeps("Apps", ::losesFocusBetween)
    @Test fun theMoreButtonKeepsFocusWhenTheTouchCostsItBeforeTheFingerLands() = keeps(more(), ::losesFocusFirst)
    @Test fun theMoreButtonKeepsFocusWhenTheTouchCostsItBetweenDownAndUp() = keeps(more(), ::losesFocusBetween)
    @Test fun thePageLabelKeepsFocusWhenTheTouchCostsItBeforeTheFingerLands() = keeps("Page", ::losesFocusFirst)
    @Test fun thePageLabelKeepsFocusWhenTheTouchCostsItBetweenDownAndUp() = keeps("Page", ::losesFocusBetween)
    @Test fun aDockIconKeepsFocusWhenTheTouchCostsItBeforeTheFingerLands() = keeps("DockApp", ::losesFocusFirst)
    @Test fun aGridTileKeepsFocusWhenTheTouchCostsItBeforeTheFingerLands() = keeps("AppB", ::losesFocusFirst)
    @Test fun appsKeepsFocusWhenTheTouchCostsNothing() = keeps("Apps") { dismiss().performTouchInput { click() }; settle() }

    // ---- inside the banner: to the page ----

    private fun toPage(label: String, touch: () -> Unit) {
        tabTo(label)
        touch()
        assertFalse("the banner collapsed", bannerShown())
        assertNotNull("never nothing focused; hand-off said " + seen, focused())
        assertTrue("focus is on the page (it is " + focused() + ")", onPage())
        assertEquals(listOf("page"), seen.distinct())
    }

    @Test fun reviewGoesToThePageWhenTheTouchCostsItBeforeTheFingerLands() = toPage("Review", ::losesFocusFirst)
    @Test fun reviewGoesToThePageWhenTheTouchCostsItBetweenDownAndUp() = toPage("Review", ::losesFocusBetween)
    @Test fun dismissGoesToThePageWhenTheTouchCostsItBeforeTheFingerLands() = toPage("Dismiss", ::losesFocusFirst)
    @Test fun dismissGoesToThePageWhenTheTouchCostsItBetweenDownAndUp() = toPage("Dismiss", ::losesFocusBetween)
    @Test fun dismissGoesToThePageWhenTheTouchCostsNothing() = toPage("Dismiss") { dismiss().performTouchInput { click() }; settle() }

    // ---- nothing focused (a touch elsewhere took it): stays so ----

    @Test fun focusLostToAnEarlierTouchIsNotGivenBackByALaterBannerTouch() {
        tabTo("Apps")
        takeFocusAway()
        // A touch on the page, nowhere near a button (an empty cell): the loss belongs to that touch.
        compose.onRoot().performTouchInput { click(Offset(width * 0.8f, height * 0.4f)) }
        compose.waitForIdle()
        assertNull(focused())
        dismiss().performTouchInput { click() }
        settle()
        assertFalse(bannerShown())
        assertNull("nothing had focus when the banner was touched, so nothing has it (it is " + focused() + ")", focused())
        assertEquals(emptyList<String>(), seen)
    }

    // ---- Enter and an accessibility click are unchanged ----

    @Test fun enterOnDismissStillGoesToThePage() {
        tabTo("Dismiss")
        compose.runOnUiThread { windowTouchMode(compose.activity.window.decorView, false) }; compose.onRoot().performKeyInput { pressKey(Key.Enter) }
        settle()
        assertFalse(bannerShown())
        assertTrue(onPage())
        assertEquals(listOf("page"), seen.distinct())
    }

    @Test fun anAccessibilityClickWithFocusOnAppsMovesNothing() {
        tabTo("Apps")
        dismiss().performSemanticsAction(SemanticsActions.OnClick)
        settle()
        assertFalse(bannerShown())
        assertEquals("Apps", focused())
        assertEquals(emptyList<String>(), seen)
    }
}

/** The same on the A51 in landscape (Apps and the more button on the rail head, 914 x 340 dp), where Recheck 11 saw the loss too. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w914dp-h340dp-land-420dpi")
class HomeBanner497LandscapeTest : HomeBanner497Test()

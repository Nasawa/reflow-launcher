package dev.nasawa.configlauncher.ui

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.view.accessibility.AccessibilityManager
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
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.ConfigLauncherApp
import dev.nasawa.configlauncher.MainActivity
import dev.nasawa.configlauncher.model.Edit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.Shadows
import org.robolectric.annotation.Config

/**
 * #491 (Recheck 10): where keyboard focus goes when the permissions banner's buttons are used.
 *  - A touch on the dismiss button with focus on a dock icon or a tile leaves focus where it was; with focus on the banner
 *    (Review, or the dismiss button itself) focus goes to the page, as Enter on the dismiss button does.
 *  - Back from the review list that Review opened hands focus to the page, not Apps.
 *  - #492 item 6a: TalkBack says "Dismiss" for the dismiss button, no multiplication sign.
 *  - #488 gaps: Shift+Tab from the page label reaches the dismiss button; the hand-off is used up once it has happened.
 * Robolectric's touch does not cost a stop its focus the way the A51 does (the device report), so the hook
 * [HomeTab.bannerFocusSeen] shows that the hand-off ran and which way, next to the focus itself.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class HomeBanner491Test {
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
    private val seen = mutableListOf<String>()
    @After fun clearHook() { HomeTab.bannerFocusSeen = null }

    private fun said(n: SemanticsNode): String =
        (n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ")
            ?: n.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }).orEmpty()

    private fun focused(): String? =
        compose.onAllNodes(SemanticsMatcher("focused") { it.config.getOrNull(SemanticsProperties.Focused) == true }).fetchSemanticsNodes().singleOrNull()?.let(::said)

    private fun tab(shift: Boolean = false) {
        compose.onRoot().performKeyInput { if (shift) keyDown(Key.ShiftLeft); pressKey(Key.Tab); if (shift) keyUp(Key.ShiftLeft) }
        compose.waitForIdle()
    }

    private fun tabTo(label: String, max: Int = 14) {
        var n = 0
        while (focused()?.startsWith(label) != true) { assertTrue("Tab never reached " + label + " (focus " + focused() + ")", n++ < max); tab() }
    }

    private fun settle() { repeat(FOCUS_RESTORE_FRAMES + 4) { compose.waitForIdle() } }

    private fun dismissNodes() = compose.onAllNodes(SemanticsMatcher("Dismiss") { said(it) == "Dismiss" }, useUnmergedTree = true).fetchSemanticsNodes()
    private fun bannerShown() = dismissNodes().isNotEmpty()
    private fun onPage() = focused()?.startsWith("Page") == true || focused() == "Folder"
    private fun reviewListShown() = compose.onAllNodes(SemanticsMatcher("t") { said(it) == "Widget permissions" }, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun touchDismiss() {
        compose.onNode(SemanticsMatcher("Dismiss") { said(it) == "Dismiss" }).performTouchInput { click() }
        settle()
    }

    private fun hook() { HomeTab.bannerFocusSeen = { seen += it } }

    // ---- #491: touching the dismiss button ----

    @Test fun touchingDismissWithFocusOnADockIconKeepsFocusThere() {
        hook(); tabTo("DockApp")
        touchDismiss()
        assertFalse("the banner collapsed", bannerShown())
        assertTrue("focus stayed on the dock icon (it is " + focused() + ")", focused()?.startsWith("DockApp") == true)
        assertEquals("the hand-off kept it where it was", listOf("keep"), seen.distinct())
    }

    @Test fun aTouchThatCostsTheFocusGivesItBackToTheStopThatHadIt() {
        hook(); tabTo("DockApp")
        val dismiss = compose.onNode(SemanticsMatcher("Dismiss") { said(it) == "Dismiss" })
        dismiss.performTouchInput { down(center) }
        // What the A51 does on the touch (#491): the stop loses focus before the click lands (here the platform's own search
        // puts it on Apps; on the A51 nothing had focus).
        compose.runOnUiThread { compose.activity.window.decorView.findFocus()?.clearFocus() }
        compose.waitForIdle()
        assertTrue("the touch cost the dock icon its focus (it is " + focused() + ")", focused()?.startsWith("DockApp") != true)
        dismiss.performTouchInput { up() }
        settle()
        assertFalse(bannerShown())
        assertTrue("focus is back on the dock icon (it is " + focused() + ")", focused()?.startsWith("DockApp") == true)
        assertEquals(listOf("keep"), seen.distinct())
    }

    @Test fun touchingDismissWithFocusOnATileKeepsFocusThere() {
        hook(); tabTo("AppB")
        touchDismiss()
        assertFalse(bannerShown())
        assertTrue("focus is on AppB (it is " + focused() + ")", focused()?.startsWith("AppB") == true)
        assertEquals(listOf("keep"), seen.distinct())
    }

    @Test fun touchingDismissWithFocusOnReviewMovesFocusToThePage() {
        hook(); tabTo("Review")
        touchDismiss()
        assertFalse(bannerShown())
        assertTrue("focus is on the page, not nowhere and not Apps (it is " + focused() + ")", onPage())
        assertEquals(listOf("page"), seen.distinct())
    }

    @Test fun touchingDismissWithFocusOnDismissMovesFocusToThePage() {
        hook(); tabTo("Dismiss")
        touchDismiss()
        assertFalse(bannerShown())
        assertEquals(listOf("page"), seen.distinct())
        assertTrue("on the page (" + focused() + ")", onPage())
    }

    @Test fun anAccessibilityClickOnDismissWithNoTouchBeforeItDoesNotMoveFocus() {
        hook(); tabTo("DockApp")
        compose.onNode(SemanticsMatcher("Dismiss") { said(it) == "Dismiss" }).performSemanticsAction(SemanticsActions.OnClick)
        settle()
        assertFalse(bannerShown())
        assertTrue("no touch, nothing is moved: focus stays on the dock icon (it is " + focused() + ")", focused()?.startsWith("DockApp") == true)
        assertEquals(emptyList<String>(), seen)
    }

    @Test fun enterOnDismissStillGoesToThePage() {
        hook(); tabTo("Dismiss")
        compose.onRoot().performKeyInput { pressKey(Key.Enter) }
        settle()
        assertFalse(bannerShown())
        assertEquals(listOf("page"), seen.distinct())
        assertTrue(onPage())
    }

    @Test fun aHandOffIsUsedUpSoALaterBannerIsNotMovedByIt() {
        hook(); tabTo("Dismiss")
        compose.onRoot().performKeyInput { pressKey(Key.Enter) }
        settle()
        assertFalse(bannerShown())
        seen.clear()
        // A second card needs OK: the count rises past the dismissed one and the banner comes back.
        val app = ApplicationProvider.getApplicationContext<ConfigLauncherApp>()
        val ok = kotlinx.coroutines.runBlocking { app.store.tryEdit(Edit.AddElement(HomeScreenSeed.consentCard("w-ok2", 2, 3))) }
        assertTrue("the second card was written", ok)
        settle()
        assertTrue("the banner is back", bannerShown())
        tabTo("DockApp")
        touchDismiss()
        assertFalse(bannerShown())
        assertTrue("the old hand-off did not drag focus to the page (it is " + focused() + ")", focused()?.startsWith("DockApp") == true)
        assertEquals("only this touch's own hand-off ran", listOf("keep"), seen.distinct())
    }

    // ---- Review, then Back ----

    private fun back() {
        compose.onNode(SemanticsMatcher("Back") { said(it) == "Back" }).performClick()
        settle()
    }

    @Test fun backFromTheReviewListOpenedByReviewGoesToThePageNotApps() {
        hook(); tabTo("Review")
        compose.onRoot().performKeyInput { pressKey(Key.Enter) }
        settle()
        assertTrue("the review list is up", reviewListShown())
        back()
        assertFalse("the review list is closed", reviewListShown())
        assertTrue("page, not Apps (focus is " + focused() + ")", onPage())
        assertTrue("the page hand-off ran: " + seen, "page" in seen)
    }

    @Test fun backFromTheReviewListAfterATouchOnReviewKeepsFocusWhereItWas() {
        hook(); tabTo("DockApp")
        compose.onNode(SemanticsMatcher("Review") { said(it) == "Review" }).performTouchInput { click() }
        settle()
        assertTrue(reviewListShown())
        back()
        assertTrue("focus is on DockApp (it is " + focused() + ")", focused()?.startsWith("DockApp") == true)
        assertTrue("the keep hand-off ran: " + seen, "keep" in seen)
    }

    // ---- #492 item 6a ----

    @Test fun talkBackReadsOnlyDismissForTheBannersCloseButton() {
        val am = ApplicationProvider.getApplicationContext<Context>().getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        Shadows.shadowOf(am).setEnabled(true); Shadows.shadowOf(am).setTouchExplorationEnabled(true)
        Shadows.shadowOf(am).setEnabledAccessibilityServiceList(listOf(AccessibilityServiceInfo()))
        compose.activityRule.scenario.recreate(); compose.waitForIdle()
        val node = compose.onAllNodes(SemanticsMatcher("Dismiss") { said(it).startsWith("Dismiss") }).fetchSemanticsNodes().single()
        assertEquals("only Dismiss, no glyph name", "Dismiss", said(node))
        assertTrue("no text is merged in for TalkBack to read", node.config.getOrNull(SemanticsProperties.Text).isNullOrEmpty())
        assertEquals("still a button", androidx.compose.ui.semantics.Role.Button, node.config.getOrNull(SemanticsProperties.Role))
        assertNotNull("and still clickable", node.config.getOrNull(SemanticsActions.OnClick))
    }

    // ---- Shift+Tab back to the dismiss button ----

    @Test fun shiftTabFromThePageLabelGoesBackToTheDismissButton() {
        tabTo("Page")
        tab(shift = true)
        assertEquals("Dismiss", focused())
        tab(shift = true)
        assertEquals("Review", focused())
    }
}

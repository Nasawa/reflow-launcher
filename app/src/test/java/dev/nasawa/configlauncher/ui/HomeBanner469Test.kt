package dev.nasawa.configlauncher.ui

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.os.Bundle
import android.view.View
import android.view.accessibility.AccessibilityManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.Shadows
import org.robolectric.annotation.Config

/**
 * #469 item 5: the permissions banner's Review and x (Dismiss) are Tab stops in the page walk, after the top bar and
 * before the grid; Shift+Tab walks back through them; and TalkBack reads the banner text, Review, Dismiss in that order in
 * LTR and RTL (in RTL it read Dismiss, Review, text: Compose sorted the row by screen position, right to left).
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class HomeBanner469Test {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val seed = HomeScreenSeed.rule(
        pageItems = listOf(
            HomeScreenSeed.folder("f-folder", "Folder", 0, 0),
            HomeScreenSeed.app("a-b", "AppB", 1, 0, HomeScreenSeed.ABSENT),
        ),
        extraElementsFor = { m -> if (m.startsWith("noBanner")) emptyList() else listOf(HomeScreenSeed.consentCard("w-ok", 0, 3)) },
    )
    @get:Rule val chain: RuleChain = RuleChain.outerRule(seed).around(compose)
    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()

    private fun said(n: SemanticsNode): String =
        (n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ")
            ?: n.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }).orEmpty()

    private fun focused(): String? =
        compose.onAllNodes(SemanticsMatcher("focused") { it.config.getOrNull(SemanticsProperties.Focused) == true }).fetchSemanticsNodes().singleOrNull()?.let(::said)

    private fun tab(shift: Boolean = false) {
        compose.onRoot().performKeyInput { if (shift) keyDown(Key.ShiftLeft); pressKey(Key.Tab); if (shift) keyUp(Key.ShiftLeft) }
        compose.waitForIdle()
    }

    private fun enter() {
        compose.onRoot().performKeyInput { pressKey(Key.Enter) }
        compose.waitForIdle()
    }

    private fun bannerShown() = compose.onAllNodes(SemanticsMatcher("Dismiss") { said(it) == "Dismiss" }, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    /** Tab until a stop named [label] has focus (the first focus on a window differs by layout direction). */
    private fun tabTo(label: String, max: Int = 12) {
        var n = 0
        while (focused()?.startsWith(label) != true) { assertTrue("Tab never reached " + label + " (focus " + focused() + ")", n++ < max); tab() }
    }

    private fun forward(n: Int) = List(n) { tab(); focused().orEmpty().let { s -> if (s.startsWith("More options")) "More options" else s } }
    private fun backward(n: Int) = List(n) { tab(shift = true); focused().orEmpty().let { s -> if (s.startsWith("More options")) "More options" else s } }

    // ---- the Tab walk (LTR and RTL: Tab is logical order, so it is the same list) ----

    private fun theWalkIsTopBarReviewDismissGrid() {
        assertTrue("the permissions banner is up", bannerShown())
        tabTo("More options")
        assertEquals(listOf("Review", "Dismiss", "Folder", "AppB"), forward(4))
        assertEquals("Shift+Tab walks the same stops back to the top bar", listOf("Folder", "Dismiss", "Review", "More options"), backward(4))
    }

    @Test fun tabVisitsReviewThenDismissBeforeTheGridAndShiftTabComesBack() = theWalkIsTopBarReviewDismissGrid()

    @Test @Config(qualifiers = "ar-ldrtl-w411dp-h891dp-port-xhdpi")
    fun theTabWalkIsTheSameInRtl() = theWalkIsTopBarReviewDismissGrid()

    @Test fun noBannerTabGoesStraightFromTheTopBarToTheGrid() {
        assertFalse("no banner here", bannerShown())
        tabTo("More options")
        assertEquals(listOf("Folder", "AppB"), forward(2))
        assertEquals(listOf("Folder", "More options"), backward(2))
    }

    @Test fun enterOnReviewOpensTheReviewListAndTheBannerGoesAway() {
        tabTo("Review")
        assertEquals("Review", focused())
        enter()
        assertFalse("the banner collapses to the chip", bannerShown())
        assertTrue("the review list is showing", compose.onAllNodes(SemanticsMatcher("review title") { said(it) == "Widget permissions" }, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
    }

    @Test fun enterOnDismissRemovesTheBannerAndFocusGoesOnToTheGrid() {
        tabTo("Dismiss")
        enter()
        repeat(FOCUS_RESTORE_FRAMES + 4) { compose.waitForIdle() }
        assertFalse("× collapsed the banner to the chip", bannerShown())
        assertEquals("focus went to the stop that followed the banner", "Folder", focused())
        // And the walk is the plain one again, with no stale banner stops.
        assertEquals(listOf("AppB"), forward(1))
    }

    // ---- TalkBack order ----

    private val beforeKey = "android.view.accessibility.extra.EXTRA_DATA_TEST_TRAVERSALBEFORE_VAL"

    private fun swipeOrder(): List<String> {
        val v = compose.onRoot().fetchSemanticsNode().root as View
        val provider = v.accessibilityNodeProvider!!
        val sem = compose.onAllNodes(SemanticsMatcher("all") { true }, useUnmergedTree = true).fetchSemanticsNodes().associateBy { it.id }
        fun labelsUnder(n: SemanticsNode): List<String> {
            val own = said(n)
            return (if (own.isNotEmpty()) listOf(own) else emptyList()) + n.children.sortedWith(compareBy({ it.boundsInRoot.top }, { it.boundsInRoot.left })).flatMap { labelsUnder(it) }
        }
        val next = mutableMapOf<Int, Int>(); val hasPrev = mutableSetOf<Int>()
        for (id in sem.keys) {
            val info = provider.createAccessibilityNodeInfo(id) ?: continue
            provider.addExtraDataToAccessibilityNodeInfo(id, info, beforeKey, Bundle().apply { putString("android.view.accessibility.extra.EXTRA_DATA_REQUESTED", beforeKey) })
            val n = info.extras.getInt(beforeKey, -1)
            if (n >= 0) { next[id] = n; hasPrev += n }
        }
        val order = mutableListOf<String>(); val seen = mutableSetOf<Int>()
        var cur: Int? = next.keys.first { it !in hasPrev }
        while (cur != null && seen.add(cur)) { order += (sem[cur]?.let { labelsUnder(it).distinct().joinToString(" ") }.orEmpty()); cur = next[cur] }
        return order
    }

    private fun theBannerReadsTextReviewDismissBeforeTheGrid() {
        val am = ctx.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        Shadows.shadowOf(am).setEnabled(true); Shadows.shadowOf(am).setTouchExplorationEnabled(true)
        Shadows.shadowOf(am).setEnabledAccessibilityServiceList(listOf(AccessibilityServiceInfo()))
        compose.activityRule.scenario.recreate(); compose.waitForIdle()
        val order = swipeOrder()
        val text = order.indexOfFirst { it.contains("widget needs your OK") }
        val review = order.indexOf("Review")
        val dismiss = order.indexOfFirst { it.startsWith("Dismiss") }
        val folder = order.indexOf("Folder")
        assertTrue("every banner stop is read: " + order, text >= 0 && review >= 0 && dismiss >= 0 && folder >= 0)
        assertEquals("text, then Review, then Dismiss, right after one another: " + order, listOf(text + 1, text + 2), listOf(review, dismiss))
        assertTrue("and all before the grid: " + order, dismiss < folder)
    }

    @Test fun talkBackReadsTheBannerTextThenReviewThenDismissInLtr() = theBannerReadsTextReviewDismissBeforeTheGrid()

    @Test @Config(qualifiers = "ar-ldrtl-w411dp-h891dp-port-xhdpi")
    fun talkBackReadsTheBannerTextThenReviewThenDismissInRtlToo() = theBannerReadsTextReviewDismissBeforeTheGrid()
}

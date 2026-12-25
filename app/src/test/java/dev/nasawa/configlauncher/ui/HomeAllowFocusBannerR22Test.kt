package dev.nasawa.configlauncher.ui

import android.content.Context
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.MainActivity
import dev.nasawa.configlauncher.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLooper

/**
 * Recheck 22 slice 1: after `Allow`, focus goes back to the approved card even when another card still needs OK, so the
 * approved tile can still be attached when the prompt closes. Covers the needs-OK banner dismissed (count chip showing)
 * and the banner still showing, with TalkBack touch exploration, the keyboard, and a plain touch user (no input focus).
 * The two cards needing OK sit side by side; the approved one is the left (`w-ok`), the one still waiting is the right.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class HomeAllowFocusBannerR22Test {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val seed = HomeScreenSeed.rule(
        pageItems = listOf(HomeScreenSeed.app("a-b", "AppB", 1, 0, HomeScreenSeed.ABSENT)),
        extraElementsFor = { n ->
            val two = listOf(HomeScreenSeed.consentCard("w-ok", 0, 3), HomeScreenSeed.consentCard("w-two", 2, 3))
            // Grace #558 N2 (g5): one pending card next to an already-allowed live card.
            val live = kotlinx.serialization.json.Json.parseToJsonElement("""{"id":"w-live","type":"card","requires":4,"page":"usage","x":2,"y":3,"w":2,"h":2,"title":"Live Card",
                "capabilities":[{"kind":"data.file"}],"layouts":{"2x2":[{"type":"text","text":"l"}]}}""") as kotlinx.serialization.json.JsonObject
            if (n.contains("WithLive")) two.take(1) + live else if (n.contains("OneCard")) two.take(1) else two
        },
    )
    @get:Rule val chain: RuleChain = RuleChain.outerRule(seed).around(compose)

    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()

    private fun labels(n: androidx.compose.ui.semantics.SemanticsNode): List<String> =
        listOfNotNull(n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" "),
            n.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }) + n.children.flatMap(::labels)

    /** The input-focused nodes, each as its label and whether it sits on the left (approved) card's side. */
    private fun focused(): List<Pair<String, Boolean>> = compose.onAllNodes(
        SemanticsMatcher("input-focused") { it.config.getOrNull(SemanticsProperties.Focused) == true }, useUnmergedTree = true,
    ).fetchSemanticsNodes().map { n -> (labels(n).firstOrNull() ?: "?") to (n.boundsInRoot.left < 411f) }

    private val approved = "Needs OK, widget"
    private fun bannerShown() = compose.onAllNodes(SemanticsMatcher("Dismiss") { labels(it).contains("Dismiss") }, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun chipShown() = compose.onAllNodes(SemanticsMatcher("chip") { labels(it).any { l -> l.startsWith("Widget permissions") } }, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun setService(on: Boolean, touchExploration: Boolean) {
        val am = ctx.getSystemService(Context.ACCESSIBILITY_SERVICE) as android.view.accessibility.AccessibilityManager
        org.robolectric.Shadows.shadowOf(am).setEnabled(on)
        org.robolectric.Shadows.shadowOf(am).setTouchExplorationEnabled(touchExploration)
        org.robolectric.Shadows.shadowOf(am).setEnabledAccessibilityServiceList(if (on) listOf(android.accessibilityservice.AccessibilityServiceInfo()) else emptyList())
        compose.activityRule.scenario.recreate()
        compose.waitForIdle()
    }
    private fun touch() {
        compose.runOnUiThread { windowTouchMode(compose.onRoot().fetchSemanticsNode().root as android.view.View, true) }
        compose.waitForIdle()
    }
    private fun dismissBanner() {
        assertTrue("the needs-OK banner is showing first", bannerShown())
        compose.onAllNodes(SemanticsMatcher("Dismiss") { labels(it).contains("Dismiss") && it.config.contains(SemanticsActions.OnClick) }, useUnmergedTree = true)
            .onFirst().performTouchInput { click() }
        compose.waitForIdle()
        assertTrue("the banner is dismissed", !bannerShown())
        assertTrue("the count chip shows instead", chipShown())
    }

    /** Opens the prompt of the left consent tile (w-ok) and taps Allow, then follows every frame for a while. */
    private fun allowLeftCardAndFollow(): List<Pair<Int, List<Pair<String, Boolean>>>> {
        val tiles = compose.onAllNodes(SemanticsMatcher("a consent tile, clickable") { n -> n.config.contains(SemanticsActions.OnClick) && labels(n).any { it.startsWith("Needs OK") && it.contains("needs your OK") } }, useUnmergedTree = true)
            .fetchSemanticsNodes().sortedBy { it.boundsInRoot.left }
        val left = tiles.first()
        compose.onAllNodes(SemanticsMatcher("the left consent tile") { it.id == left.id }, useUnmergedTree = true).onFirst().performTouchInput { click() }
        compose.waitForIdle()
        assertTrue("the prompt is showing", ShadowDialog.getLatestDialog()?.isShowing == true)
        val frames = mutableListOf<Pair<Int, List<Pair<String, Boolean>>>>()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithText(ctx.getString(R.string.consent_allow)).performTouchInput { click() }
        for (i in 0 until 120) {
            compose.mainClock.advanceTimeByFrame()
            ShadowLooper.idleMainLooper()
            frames += i to focused()
        }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        return frames
    }

    private fun assertStaysOnApprovedCard(frames: List<Pair<Int, List<Pair<String, Boolean>>>>) {
        // Focus held before the prompt closed (Apps or More options, from dismissing the banner) is not the landing.
        val landed = frames.indexOfFirst { (_, f) -> f == listOf(approved to true) }
        assertTrue("focus landed somewhere: " + frames.take(10), landed >= 0)
        val after = frames.drop(landed)
        val bad = after.filter { (_, f) -> f != listOf(approved to true) }
        assertTrue("from frame " + frames[landed].first + " focus stays on the approved card, but saw " + bad.take(5), bad.isEmpty())
        assertTrue("followed for many frames after landing", after.size >= 60)
    }

    @Test fun bannerDismissedTalkBackAllowEndsOnTheApprovedCardAndStays() {
        setService(on = true, touchExploration = true)
        touch()
        dismissBanner()
        assertStaysOnApprovedCard(allowLeftCardAndFollow())
    }

    @Test fun bannerDismissedKeyboardAllowEndsOnTheApprovedCardAndStays() {
        compose.onRoot().performKeyInput { pressKey(Key.Tab) }
        compose.waitForIdle()
        dismissBanner()
        assertStaysOnApprovedCard(allowLeftCardAndFollow())
    }

    @Test fun bannerDismissedPlainTouchAllowGivesNoInputFocus() {
        touch()
        dismissBanner()
        // The banner hand-off puts input back in keyboard mode; the next finger-down on a device enters touch mode again.
        touch()
        val frames = allowLeftCardAndFollow()
        val bad = frames.filter { (_, f) -> f.isNotEmpty() }
        assertTrue("a plain touch user gets no input focus, so no outline, but saw " + bad.take(5), bad.isEmpty())
    }

    @Test fun bannerShownTalkBackAllowEndsOnTheApprovedCardAndStays() {
        setService(on = true, touchExploration = true)
        touch()
        assertTrue("the needs-OK banner is showing", bannerShown())
        assertStaysOnApprovedCard(allowLeftCardAndFollow())
    }

    @Test fun bannerShownKeyboardAllowEndsOnTheApprovedCardAndStays() {
        compose.onRoot().performKeyInput { pressKey(Key.Tab) }
        compose.waitForIdle()
        assertTrue("the needs-OK banner is showing", bannerShown())
        assertStaysOnApprovedCard(allowLeftCardAndFollow())
    }

    @Test fun bannerDismissedOneCardTalkBackAllowEndsOnTheApprovedCardAndStays() {
        setService(on = true, touchExploration = true)
        touch()
        dismissBanner()
        assertStaysOnApprovedCard(allowLeftCardAndFollow())
    }

    @Test fun bannerDismissedDismissingThePromptReturnsToTheTile() {
        setService(on = true, touchExploration = true)
        touch()
        dismissBanner()
        val tiles = compose.onAllNodes(SemanticsMatcher("a consent tile, clickable") { n -> n.config.contains(SemanticsActions.OnClick) && labels(n).any { it.startsWith("Needs OK") && it.contains("needs your OK") } }, useUnmergedTree = true)
            .fetchSemanticsNodes().sortedBy { it.boundsInRoot.left }
        compose.onAllNodes(SemanticsMatcher("the left consent tile") { it.id == tiles.first().id }, useUnmergedTree = true).onFirst().performTouchInput { click() }
        compose.waitForIdle()
        compose.runOnUiThread { ShadowDialog.getLatestDialog()!!.onBackPressed() }
        compose.waitForIdle()
        repeat(GONE_WAIT_FRAMES / 3 + FOCUS_RESTORE_FRAMES + 4) { compose.waitForIdle() }
        val f = focused()
        assertTrue("focus is back on the left tile, not " + f, f.isNotEmpty() && f.all { it.second && it.first.startsWith("Needs OK, widget, needs your OK") })
    }

    /** Grace #558 N2, probe g1: the last pending card, banner shown, TalkBack. The banner leaves in the same frame as Allow. */
    @Test fun lastPendingOneCardBannerShownTalkBackEndsOnTheApprovedCardAndStays() {
        setService(on = true, touchExploration = true)
        touch()
        assertTrue("the needs-OK banner is showing", bannerShown())
        assertStaysOnApprovedCard(allowLeftCardAndFollow())
        assertTrue("the banner is gone after the last Allow", !bannerShown())
    }

    /** Grace #558 N2, probe g5: one pending card next to an already-allowed live card; dismissing the prompt returns to its tile. */
    @Test fun dismissPromptWithLiveCardPresentReturnsToTile() {
        setService(on = true, touchExploration = true)
        touch()
        val tiles = compose.onAllNodes(SemanticsMatcher("a consent tile, clickable") { n -> n.config.contains(SemanticsActions.OnClick) && labels(n).any { it.startsWith("Needs OK") && it.contains("needs your OK") } }, useUnmergedTree = true)
            .fetchSemanticsNodes().sortedBy { it.boundsInRoot.left }
        assertEquals("one pending tile", 1, tiles.size)
        compose.onAllNodes(SemanticsMatcher("the pending tile") { it.id == tiles.first().id }, useUnmergedTree = true).onFirst().performTouchInput { click() }
        compose.waitForIdle()
        assertTrue("the prompt is showing", ShadowDialog.getLatestDialog()?.isShowing == true)
        compose.runOnUiThread { ShadowDialog.getLatestDialog()!!.onBackPressed() }
        compose.waitForIdle()
        repeat(GONE_WAIT_FRAMES / 3 + FOCUS_RESTORE_FRAMES + 4) { compose.waitForIdle() }
        val f = focused()
        assertTrue("focus is back on the pending tile, not " + f, f.isNotEmpty() && f.all { it.first.startsWith("Needs OK, widget, needs your OK") })
    }

    /**
     * Grace #559 N2: Allow is refused because the card changed after the prompt opened (the file poll lands, but the screen
     * hasn't recomposed to close the sheet yet). The card stays a tile, so focus goes back to the tile, not to a live card
     * `l:<id>` that never appears.
     */
    @Test fun refusedAllowBecauseTheCardChangedReturnsFocusToTheTile() {
        setService(on = true, touchExploration = true)
        touch()
        val tiles = compose.onAllNodes(SemanticsMatcher("a consent tile, clickable") { n -> n.config.contains(SemanticsActions.OnClick) && labels(n).any { it.startsWith("Needs OK") && it.contains("needs your OK") } }, useUnmergedTree = true)
            .fetchSemanticsNodes().sortedBy { it.boundsInRoot.left }
        compose.onAllNodes(SemanticsMatcher("the left consent tile") { it.id == tiles.first().id }, useUnmergedTree = true).onFirst().performTouchInput { click() }
        compose.waitForIdle()
        assertTrue("the prompt is showing", ShadowDialog.getLatestDialog()?.isShowing == true)
        val app = ApplicationProvider.getApplicationContext<dev.nasawa.configlauncher.ConfigLauncherApp>()
        val file = java.io.File(app.filesDir, "config/source/launcher.json")
        val root = kotlinx.serialization.json.Json.parseToJsonElement(file.readText()).jsonObject.toMutableMap()
        root["elements"] = kotlinx.serialization.json.JsonArray(root["elements"]!!.jsonArray.map { e ->
            val o = e.jsonObject
            if ((o["id"] as? kotlinx.serialization.json.JsonPrimitive)?.content != "w-ok") e
            else kotlinx.serialization.json.JsonObject(o + ("source" to kotlinx.serialization.json.JsonPrimitive("other.example.com")))
        })
        val rev = (root["revision"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toIntOrNull() ?: 1
        root["revision"] = kotlinx.serialization.json.JsonPrimitive(rev + 1)
        file.writeText(kotlinx.serialization.json.JsonObject(root).toString())
        compose.mainClock.autoAdvance = false
        assertEquals(dev.nasawa.configlauncher.store.ReloadOutcome.RELOADED, kotlinx.coroutines.runBlocking { app.store.engine.reloadForAgent() })
        ShadowLooper.idleMainLooper()
        assertTrue("the prompt is still showing before the screen sees the change", ShadowDialog.getLatestDialog()?.isShowing == true)
        // A semantics click, not a touch: a touch input pass lets the screen recompose first, and the sheet then closes by
        // itself because the card changed, so `Allow` would never run.
        compose.onNodeWithText(ctx.getString(R.string.consent_allow)).performSemanticsAction(SemanticsActions.OnClick)
        val frames = mutableListOf<Pair<Int, List<Pair<String, Boolean>>>>()
        for (i in 0 until 120) {
            compose.mainClock.advanceTimeByFrame()
            ShadowLooper.idleMainLooper()
            frames += i to focused()
        }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals("Allow was refused: w-ok still needs approval", dev.nasawa.configlauncher.consent.Consent.State.NeedsApproval,
            app.store.engine.consentReport().first { it.id == "w-ok" }.state)
        val end = focused()
        assertTrue("focus is back on the left tile, not " + end + "; frames " + frames.map { it.second }.distinct().take(8),
            end.isNotEmpty() && end.all { it.second && it.first.startsWith("Needs OK, widget, needs your OK") })
    }
}

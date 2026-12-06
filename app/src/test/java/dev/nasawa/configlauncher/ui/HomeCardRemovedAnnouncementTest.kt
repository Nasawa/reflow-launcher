package dev.nasawa.configlauncher.ui

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.MainActivity
import dev.nasawa.configlauncher.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * #457: removing a card says `Removed "…" from home.` (the polite Undo snackbar, as for an icon, a folder or a dock item)
 * and nothing else: the separate `"…" removed.` announcement is gone, so TalkBack does not read two different sentences.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class HomeCardRemovedAnnouncementTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val seed = HomeScreenSeed.rule(pageItems = listOf(HomeScreenSeed.app("a-a", "AppA", 0, 2, HomeScreenSeed.ABSENT)))
    @get:Rule val chain: RuleChain = RuleChain.outerRule(seed).around(compose)

    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()
    private val card = "Agent usage, widget"
    private lateinit var am: AccessibilityManager

    @Before fun talkBackOn() {
        am = ctx.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        shadowOf(am).setEnabled(true)
        shadowOf(am).setTouchExplorationEnabled(true)
        shadowOf(am).setEnabledAccessibilityServiceList(listOf(AccessibilityServiceInfo()))
        compose.activityRule.scenario.recreate()
        compose.waitForIdle()
    }

    private fun labels(n: androidx.compose.ui.semantics.SemanticsNode): List<String> =
        listOfNotNull(n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" "),
            n.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }) + n.children.flatMap(::labels)

    private fun remove(name: String) {
        val label = ctx.getString(R.string.action_remove_home)
        compose.mainClock.autoAdvance = false
        val node = compose.onAllNodes(SemanticsMatcher("offers remove") { n ->
            n.config.getOrNull(SemanticsActions.CustomActions)?.any { it.label == label } == true && labels(n).any { name in it }
        }, useUnmergedTree = true).fetchSemanticsNodes().first()
        val action: CustomAccessibilityAction = node.config.getOrNull(SemanticsActions.CustomActions)!!.first { it.label == label }
        compose.runOnUiThread { action.action() }
        // The write and the Undo hold run off the main thread: step the clock until the snackbar is up.
        var frames = 0
        while (shown().none { it.startsWith("Removed ") && name.substringBefore(",") in it } && frames++ < 600) { compose.mainClock.advanceTimeByFrame(); Thread.sleep(2) }
        assertTrue("the removed line appeared", frames < 600)
    }

    private fun announcements() = shadowOf(am).sentAccessibilityEvents
        .filter { it.eventType == AccessibilityEvent.TYPE_ANNOUNCEMENT }.flatMap { e -> e.text.map { it.toString() } }

    private fun shown(): List<String> = compose.onAllNodes(SemanticsMatcher("a removed line") { n ->
        n.config.getOrNull(SemanticsProperties.Text)?.any { it.text.startsWith("Removed ") } == true || n.children.isEmpty() && false
    }, useUnmergedTree = true).fetchSemanticsNodes().flatMap { n -> n.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } }

    @Test fun removingACardShowsTheSameSentenceAsAnIconAndAnnouncesNothingElse() {
        remove(card)
        val cardLine = shown().single { it.startsWith("Removed ") }
        assertTrue("`Removed \"…\" from home.` (was $cardLine)", Regex("Removed \".+\" from home\\.").matches(cardLine))
        assertEquals("no separate announcement of the old form", emptyList<String>(), announcements().filter { it.endsWith("\" removed.") || it.endsWith(" removed.") })
        remove("AppA")
        assertTrue(shown().any { it == ctx.getString(R.string.removed_element, "AppA") })
    }
}

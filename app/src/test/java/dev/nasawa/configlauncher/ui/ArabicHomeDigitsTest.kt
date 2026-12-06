package dev.nasawa.configlauncher.ui

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.ConfigLauncherApp
import dev.nasawa.configlauncher.MainActivity
import dev.nasawa.configlauncher.R
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/**
 * Grace's #437 nit (a), on the real HomeScreen with an Arabic device locale (no `values-ar`): the page-added
 * announcement and the untitled page name in the put-it-back note use Latin digits, as the page dots do.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "ar-ldrtl-w411dp-h891dp-port-xhdpi")
class ArabicHomeDigitsTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val seed = HomeScreenSeed.rule(pageItems = listOf(HomeScreenSeed.app("a-x", "AppX", 0, 3, HomeScreenSeed.ABSENT)))
    @get:Rule val chain: RuleChain = RuleChain.outerRule(seed).around(compose)

    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()
    private val card = "Agent usage, widget"

    @Before fun talkBackOn() {
        val am = ctx.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        shadowOf(am).setEnabled(true)
        shadowOf(am).setTouchExplorationEnabled(true)
        shadowOf(am).setEnabledAccessibilityServiceList(listOf(AccessibilityServiceInfo()))
        compose.activityRule.scenario.recreate()
        compose.waitForIdle()
    }

    private fun announcements(): List<String> {
        val am = ctx.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        return shadowOf(am).sentAccessibilityEvents.filter { it.eventType == AccessibilityEvent.TYPE_ANNOUNCEMENT }.map { it.text.joinToString(" ") }
    }

    private fun openCardSheet() {
        compose.onNodeWithContentDescription(card, useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnLongClick)
        compose.waitForIdle()
    }

    @Test fun addingASecondPageAnnouncesItInLatinDigits() {
        openCardSheet()
        compose.onNodeWithText(ctx.getString(R.string.action_edit_layout)).performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription(ctx.getString(R.string.edit_add_page_a11y)).performClick()
        compose.waitForIdle()
        repeat(30) { compose.mainClock.advanceTimeByFrame() }
        compose.waitForIdle()
        val said = announcements()
        assertTrue("announced Page 2 of 2 in Latin digits: $said", "Page 2 of 2" in said)
    }

    @Test fun thePutBackNoteNamesAnUntitledPageInLatinDigits() {
        openCardSheet()
        compose.onNodeWithText(ctx.getString(R.string.action_remove_home)).performClick()
        compose.waitForIdle()
        // Something else takes the card's spot (an agent edit), so Undo has to put it back somewhere else on the page.
        val app = ApplicationProvider.getApplicationContext<ConfigLauncherApp>()
        val f = File(app.filesDir, "config/source/launcher.json")
        compose.waitUntil(10_000) { "w-usage" !in f.readText() }      // the Remove has been written
        val json = Json.parseToJsonElement(f.readText()).jsonObject.toMutableMap()
        val page = json["pages"]!!.jsonArray[0].jsonObject.toMutableMap()
        page["items"] = JsonArray(page["items"]!!.jsonArray + HomeScreenSeed.app("a-block", "Blocker", 2, 0, HomeScreenSeed.ABSENT))
        json["pages"] = JsonArray(listOf(kotlinx.serialization.json.JsonObject(page)) + json["pages"]!!.jsonArray.drop(1))
        f.writeText(kotlinx.serialization.json.JsonObject(json).toString())
        kotlinx.coroutines.runBlocking { app.store.engine.poll(force = true) }
        compose.waitForIdle()
        compose.onNodeWithText(ctx.getString(R.string.merge_undo)).performClick()
        compose.waitForIdle()
        // #456: the English fallback is LRI…PDI-wrapped in an RTL locale; digits in the note stay Latin.
        val note = "\u2066Put \"Agent usage\" back on Page 1.\u2069"
        compose.waitUntil(5_000) { compose.onAllNodesWithText(note).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(note).assertExists()
    }
}

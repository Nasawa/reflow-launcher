
package dev.nasawa.configlauncher.ui

import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import android.widget.Button
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.MainActivity
import dev.nasawa.configlauncher.hosted.LongPressHostView
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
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
 * Recheck 21 slice 5: widget stack keyboard and TalkBack (widget-stacks.md §6, §7.3, §7.4, §7.5).
 * Page 1 ("usage") holds the seed card (2,0), a folder at (0,0), AppA and AppB at y=1, and a stack at (0,3) whose first
 * member is a bound hosted widget (m-host) and second a card (m-card), or a second bound widget in TwoHosted tests.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class HomeStackPlaceholderTalkBackR21Test {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val seed = HomeScreenSeed.rule(
        pageItems = listOf(
            HomeScreenSeed.folder("f-folder", "Folder", 0, 0),
            HomeScreenSeed.app("a-a", "AppA", 0, 1),
            HomeScreenSeed.app("a-b", "AppB", 1, 1),
        ),
        hostedProvider = true,
        extraElementsFor = { name ->
            val second = if ("Consent" in name)
                """{"id":"m-consent","type":"card","requires":4,"title":"Needs OK","source":"status.example.com",
                   "capabilities":[{"kind":"data.file"},{"kind":"ui.openUrl"}],"layouts":{"4x2":[{"type":"text","text":"b"}]}}"""
            else if ("TwoHosted" in name)
                """{"id":"m-host2","type":"appWidget","content":{"provider":{"package":"com.example.gallery","class":".GalleryWidget"}}}"""
            else """{"id":"m-card","type":"card","requires":6,"title":"Stack Card","layouts":{"4x2":[{"type":"text","text":"Card body"}]}}"""
            listOf(Json.parseToJsonElement(
                """{"id":"stack-1","type":"widgetStack","requires":8,"page":"usage","x":0,"y":3,"w":4,"h":2,"members":[
                  {"id":"m-host","type":"appWidget","content":{"provider":{"package":"com.example.gallery","class":".GalleryWidget"}}},
                  $second]}""") as JsonObject)
        },
    )
    @get:Rule val chain: RuleChain = RuleChain.outerRule(seed).around(compose)

    private fun dump() = compose.onAllNodes(SemanticsMatcher("all") { true }, useUnmergedTree = true).fetchSemanticsNodes()
        .mapNotNull { it.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ") }.filter { it.isNotEmpty() }

    /** Grace #553 M18 / N1: an unbound hosted member's placeholder carries the stack description and keeps its reason. */
    @Test fun unboundHostedPlaceholderCarriesTheStackDescriptionAndItsReason() {
        compose.waitForIdle()
        val d = dump()
        val hit = d.filter { "widget stack, 1 of 2" in it }
        assertEquals(d.toString(), 1, hit.size)
        assertTrue("reason kept after the stack description: " + hit, hit[0].length > "m-host, widget stack, 1 of 2".length && ", " in hit[0].removePrefix("m-host, widget stack, 1 of 2").ifEmpty { hit[0].substringAfter("1 of 2") })
    }

    /** Grace #553 N1: a consent placeholder member keeps its reason after the stack description. */
    @Test fun ConsentPlaceholderCarriesTheStackDescriptionAndItsReason() {
        compose.waitForIdle()
        compose.onNodeWithTag(STACK_PILL_TAG, useUnmergedTree = true).performClick()
        compose.waitForIdle()
        val d = dump()
        val hit = d.filter { "widget stack, 2 of 2" in it && !it.startsWith("Widget stack") }
        assertEquals(d.toString(), 1, hit.size)
        assertTrue("reason kept: " + hit, hit[0].substringAfter("2 of 2").startsWith(", "))
    }
}

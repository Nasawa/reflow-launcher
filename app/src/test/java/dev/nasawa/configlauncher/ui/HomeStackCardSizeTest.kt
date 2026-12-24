package dev.nasawa.configlauncher.ui

import android.content.Context
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.MainActivity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Recheck 21 slice 3: a card member of a widget stack has no `w`/`h` of its own, so it uses the stack's size for the
 * layout choice, the `as of` header and the size cue. A standalone card is unchanged.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class HomeStackCardSizeTest {
    private val compose = createAndroidComposeRule<MainActivity>()

    private fun card(id: String, placement: String) =
        """{"id":"$id","type":"card","requires":6,$placement"title":"$id","minSpan":{"w":3,"h":2},
           "capabilities":[{"kind":"data.file"}],
           "layouts":{
             "4x1":[{"type":"text","text":"Layout 4x1"}],
             "4x2":[{"type":"text","text":"Layout 4x2"}],
             "4x5":[{"type":"text","text":"Layout 4x5"}]}}"""

    private fun stack(w: Int, h: Int) = Json.parseToJsonElement(
        """{"id":"stack-1","type":"widgetStack","requires":8,"page":"p2","x":0,"y":0,"w":$w,"h":$h,"members":[
          ${card("m-card", "")},
          {"id":"m-card2","type":"card","requires":6,"title":"Other","layouts":{"2x1":[{"type":"text","text":"Other"}]}}
        ]}""") as JsonObject

    private fun standalone(w: Int, h: Int) = Json.parseToJsonElement(card("s-card", "\"page\":\"p2\",\"x\":0,\"y\":0,\"w\":$w,\"h\":$h,")) as JsonObject

    private val seed = HomeScreenSeed.rule(
        pageItems = emptyList(), extraPages = 1,
        extraElementsFor = { name ->
            when {
                name.contains("stack4x1") -> listOf(stack(4, 1))
                name.contains("stack4x2") -> listOf(stack(4, 2))
                name.contains("stack4x5") -> listOf(stack(4, 5))
                name.contains("standalone4x2") -> listOf(standalone(4, 2))
                else -> listOf(standalone(2, 1))
            }
        },
    )
    @get:Rule val chain: RuleChain = RuleChain.outerRule(seed).around(compose)

    private fun text(t: String) = compose.onAllNodes(androidx.compose.ui.test.hasText(t) or androidx.compose.ui.test.hasContentDescription(t), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun cue(name: String) = compose.onAllNodes(androidx.compose.ui.test.hasContentDescription("$name, widget", substring = true) and androidx.compose.ui.test.hasContentDescription("size may be wrong", substring = true), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun shown(name: String) = compose.onAllNodesWithContentDescription("$name, widget", substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun layouts() = listOf("4x1", "4x2", "4x5").filter { text("Layout $it") }

    /** Card data with an updatedAt, so the header can show "as of". Written before the activity starts. */
    private fun writeData() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val d = java.io.File(app.filesDir, "cards"); d.mkdirs()
        val now = java.time.Instant.now().toString()
        for (id in listOf("m-card", "m-card2", "s-card")) java.io.File(d, "$id.json").writeText("""{"updatedAt":"$now"}""")
    }

    private fun asOf() = compose.onAllNodes(androidx.compose.ui.test.hasText("as of", substring = true), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun page2() {
        writeData()
        compose.activityRule.scenario.recreate()
        compose.waitForIdle()
        compose.onAllNodes(androidx.compose.ui.test.isRoot()).onFirst().performTouchInput { swipeLeft() }
        compose.waitForIdle()
    }

    private fun dump(): String = compose.onAllNodes(androidx.compose.ui.test.SemanticsMatcher("any") { true }, useUnmergedTree = true).fetchSemanticsNodes()
        .flatMap { listOfNotNull(it.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(), it.config.getOrNull(SemanticsProperties.Text)?.joinToString()) }.distinct().toString()

    @Test fun stack4x1MemberUsesTheStackSize() {
        page2()
        assertTrue("member shown: ${dump()}", shown("m-card"))
        assertEquals(listOf("4x1"), layouts())
        assertTrue("no as of header at 4x1: ${dump()}", !asOf())
        assertTrue("4x1 is under minSpan 3x2, so the size cue shows: ${dump()}", cue("m-card"))
    }

    @Test fun stack4x2MemberUsesTheStackSize() {
        page2()
        assertEquals("layouts ${dump()}", listOf("4x2"), layouts())
        assertTrue("header title at 4x2: ${dump()}", asOf())
        assertTrue("4x2 meets minSpan 3x2, no cue", !cue("m-card"))
    }

    @Test fun stack4x5MemberUsesTheStackSize() {
        page2()
        assertEquals("layouts ${dump()}", listOf("4x5"), layouts())
        assertTrue("header title at 4x5: ${dump()}", asOf())
        assertTrue(!cue("m-card"))
    }

    @Test fun standalone4x2CardIsUnchanged() {
        page2()
        assertEquals(listOf("4x2"), layouts())
        assertTrue("as of header on standalone 4x2: ${dump()}", asOf())
        assertTrue(!cue("s-card"))
    }

    @Test fun standalone2x1CardKeepsItsSizeCue() {
        page2()
        assertTrue("cue on 2x1 standalone: ${dump()}", cue("s-card"))
    }
}

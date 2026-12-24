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
 * Grace #551 note 2: resizing a stack (4x1 -> 4x3 -> 4x5 -> 4x1) and the card member follows live.
 *
 * Recheck 21 slice 3: a card member of a widget stack has no `w`/`h` of its own, so it uses the stack's size for the
 * layout choice, the `as of` header and the size cue. A standalone card is unchanged.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class HomeStackResizeMemberTest {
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
                name.contains("stackResize") -> listOf(stack(4, 1))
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

    private val source get() = java.io.File(ApplicationProvider.getApplicationContext<Context>().filesDir, "config/source/launcher.json")

    private fun resizeStack(from: Int, to: Int) {
        val t = source.readText()
        val a = "\"w\":4,\"h\":$from,\"members\""
        check(a in t) { "missing $a" }
        source.writeText(t.replace(a, "\"w\":4,\"h\":$to,\"members\""))
        kotlinx.coroutines.runBlocking { (ApplicationProvider.getApplicationContext<Context>() as dev.nasawa.configlauncher.ConfigLauncherApp).store.engine.poll(force = true) }
        compose.waitForIdle(); Thread.sleep(150); org.robolectric.shadows.ShadowLooper.idleMainLooper(); compose.waitForIdle()
    }

    @Test fun stackResizeMovesTheCardMemberLive() {
        page2()
        assertEquals(listOf("4x1"), layouts())
        assertTrue("no as of at 4x1: ${dump()}", !asOf())
        assertTrue("cue at 4x1: ${dump()}", cue("m-card"))
        resizeStack(1, 3)
        assertEquals("4x3 picks the 4x2 layout: ${dump()}", listOf("4x2"), layouts())
        assertTrue("as of at 4x3: ${dump()}", asOf())
        assertTrue("no cue at 4x3: ${dump()}", !cue("m-card"))
        resizeStack(3, 5)
        assertEquals("4x5 picks the 4x5 layout: ${dump()}", listOf("4x5"), layouts())
        assertTrue("as of at 4x5: ${dump()}", asOf())
        assertTrue(!cue("m-card"))
        resizeStack(5, 1)
        assertEquals("back to 4x1: ${dump()}", listOf("4x1"), layouts())
        assertTrue(!asOf())
        assertTrue(cue("m-card"))
    }
}

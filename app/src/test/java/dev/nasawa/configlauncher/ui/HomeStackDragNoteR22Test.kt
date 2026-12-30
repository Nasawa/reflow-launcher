package dev.nasawa.configlauncher.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.ConfigLauncherApp
import dev.nasawa.configlauncher.MainActivity
import dev.nasawa.configlauncher.R
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.rules.RuleChain
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Grace #563: a drag move or drag resize that is refused names a stack by its active member, not the raw stack id. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class HomeStackDragNoteR22Test {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val seed = HomeScreenSeed.rule(
        pageItems = listOf(HomeScreenSeed.app("a-a", "QA Settings", 0, 0)),
        extraElements = listOf(kotlinx.serialization.json.Json.parseToJsonElement(
            """{"id":"stack-1","type":"widgetStack","requires":8,"page":"usage","x":0,"y":3,"w":2,"h":2,"members":[
              {"id":"m-card","type":"card","requires":6,"title":"Stack Card","layouts":{"2x2":[{"type":"text","text":"Card body"}]}}]}""") as kotlinx.serialization.json.JsonObject),
    )
    @get:Rule val chain: RuleChain = RuleChain.outerRule(seed).around(compose)
    private val app get() = ApplicationProvider.getApplicationContext<ConfigLauncherApp>()
    private val source get() = File(app.filesDir, "config/source/launcher.json")

    private fun enterEdit() {
        compose.waitForIdle()
        compose.onAllNodes(hasText("QA Settings") or hasContentDescription("QA Settings", substring = true)).onFirst()
            .performTouchInput { longClick() }
        compose.onAllNodes(hasText(app.getString(R.string.action_edit_layout))).onFirst().performClick()
        compose.waitForIdle()
    }

    @Test fun aRefusedDragMoveNamesTheStackByItsActiveMember() {
        enterEdit()
        val stack = compose.onAllNodes(hasContentDescription("widget stack", substring = true), useUnmergedTree = true).fetchSemanticsNodes().first().boundsInRoot
        val start = stack.center
        compose.mainClock.autoAdvance = false
        compose.onRoot().performTouchInput { down(start); advanceEventTime(1_000); moveBy(Offset(0f, 40f)); moveBy(Offset(120f, 0f)) }
        compose.mainClock.advanceTimeBy(200)
        val root = kotlinx.serialization.json.Json.parseToJsonElement(source.readText()) as kotlinx.serialization.json.JsonObject
        val els = root["elements"] as kotlinx.serialization.json.JsonArray
        source.writeText(kotlinx.serialization.json.JsonObject(root + ("elements" to kotlinx.serialization.json.JsonArray(els.filter {
            (it as kotlinx.serialization.json.JsonObject)["id"].toString() != "\"stack-1\""
        }))).toString())
        runBlocking { app.store.engine.poll(force = true) }
        compose.onRoot().performTouchInput { up() }
        compose.mainClock.advanceTimeBy(500)
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        Thread.sleep(400)
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        compose.waitForIdle()
        val texts = compose.onAllNodes(SemanticsMatcher("all") { true }, useUnmergedTree = true).fetchSemanticsNodes()
            .flatMap { it.config.getOrElse(androidx.compose.ui.semantics.SemanticsProperties.Text) { emptyList() }.map { t -> t.text } }
        assertTrue("drag note names the active member: " + texts, texts.any { it.contains("Stack Card") && it.contains("move") })
        assertTrue("drag note does not use the raw stack id: " + texts, texts.none { it.contains("stack-1") && it.contains("move") })
        println("FILE " + source.readText())
    }

    private fun texts() = compose.onAllNodes(SemanticsMatcher("all") { true }, useUnmergedTree = true).fetchSemanticsNodes()
        .flatMap { it.config.getOrElse(androidx.compose.ui.semantics.SemanticsProperties.Text) { emptyList() }.map { t -> t.text } }

    private fun dropStackFromConfig() {
        val root = kotlinx.serialization.json.Json.parseToJsonElement(source.readText()) as kotlinx.serialization.json.JsonObject
        val els = root["elements"] as kotlinx.serialization.json.JsonArray
        source.writeText(kotlinx.serialization.json.JsonObject(root + ("elements" to kotlinx.serialization.json.JsonArray(els.filter {
            (it as kotlinx.serialization.json.JsonObject)["id"].toString() != "\"stack-1\""
        }))).toString())
        runBlocking { app.store.engine.poll(force = true) }
    }

    /** Grace #564: a refused drag resize names the stack by its active member. */
    @Test fun aRefusedDragResizeNamesTheStackByItsActiveMember() {
        enterEdit()
        val stack = compose.onAllNodes(hasContentDescription("widget stack", substring = true), useUnmergedTree = true).fetchSemanticsNodes().first().boundsInRoot
        compose.onRoot().performTouchInput { down(stack.center); up() }
        compose.waitForIdle()
        val handle = compose.onAllNodes(SemanticsMatcher("handle") { it.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.TestTag) == "resize-END" }, useUnmergedTree = true)
        assertTrue("end handle showing", handle.fetchSemanticsNodes().isNotEmpty())
        compose.mainClock.autoAdvance = false
        val hc = handle.fetchSemanticsNodes().first().boundsInRoot.center
        compose.onRoot().performTouchInput {
            down(hc)
            repeat(10) { moveBy(Offset(14f, 0f)) }
        }
        compose.mainClock.advanceTimeBy(200)
        dropStackFromConfig()
        compose.onRoot().performTouchInput { up() }
        compose.mainClock.advanceTimeBy(500)
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        Thread.sleep(400)
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        compose.waitForIdle()
        val shown = texts()
        assertTrue("resize note names the active member: " + shown, shown.any { "resize" in it && "Stack Card" in it })
        assertTrue("resize note does not use the raw stack id: " + shown, shown.none { "resize" in it && "stack-1" in it })
        println("FILE " + source.readText().substringAfter("stack-1").take(80))
    }

    /** Grace #564: a card that reuses a removed stack's id is named by its own title. */
    @Test fun removingACardThatReusesAStackIdUsesTheCardsTitle() {
        compose.waitForIdle()
        val root = kotlinx.serialization.json.Json.parseToJsonElement(source.readText()) as kotlinx.serialization.json.JsonObject
        val els = root["elements"] as kotlinx.serialization.json.JsonArray
        val card = kotlinx.serialization.json.Json.parseToJsonElement(
            """{"id":"stack-1","type":"card","requires":6,"page":"usage","x":0,"y":3,"w":2,"h":2,"title":"New Card","layouts":{"2x2":[{"type":"text","text":"New body"}]}}""")
        source.writeText(kotlinx.serialization.json.JsonObject(root + ("elements" to kotlinx.serialization.json.JsonArray(els.map {
            if ((it as kotlinx.serialization.json.JsonObject)["id"].toString() == "\"stack-1\"") card else it
        }))).toString())
        runBlocking { app.store.engine.poll(force = true) }
        compose.waitForIdle()
        Thread.sleep(300)
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        compose.waitForIdle()
        val node = compose.onAllNodes(SemanticsMatcher("offers remove") { n ->
            n.config.getOrElse(androidx.compose.ui.semantics.SemanticsActions.CustomActions) { emptyList() }.any { it.label == "Remove from home" }
        }, useUnmergedTree = true).fetchSemanticsNodes()
        println("NODES " + node.map { n -> n.config.getOrElse(androidx.compose.ui.semantics.SemanticsProperties.ContentDescription) { emptyList() }.joinToString() + " / " + n.config.getOrElse(androidx.compose.ui.semantics.SemanticsProperties.Text) { emptyList() }.joinToString { it.text } })
        val action = node.first { it.config.getOrElse(androidx.compose.ui.semantics.SemanticsProperties.ContentDescription) { emptyList() }.any { d -> "New Card" in d } }.config[androidx.compose.ui.semantics.SemanticsActions.CustomActions].first { it.label == "Remove from home" }
        compose.runOnUiThread { action.action() }
        var frames = 0
        while (compose.onAllNodesWithText("Undo").fetchSemanticsNodes().isEmpty() && frames++ < 4000) {
            compose.mainClock.advanceTimeByFrame(); org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle(); Thread.sleep(4)
        }
        val removed = texts().filter { it.startsWith("Removed") }
        assertEquals(listOf("Removed " + "\"New Card\"" + " from home."), removed.distinct())
    }

    /** Grace #566 test gap: the stack-name prune runs (several frames pass) before the refused drag is released. */
    @Test fun aRefusedDragMoveStillNamesTheStackWhenThePruneRanBeforeRelease() {
        enterEdit()
        val stack = compose.onAllNodes(hasContentDescription("widget stack", substring = true), useUnmergedTree = true).fetchSemanticsNodes().first().boundsInRoot
        val start = stack.center
        compose.mainClock.autoAdvance = false
        compose.onRoot().performTouchInput { down(start); advanceEventTime(1_000); moveBy(Offset(0f, 40f)); moveBy(Offset(120f, 0f)) }
        compose.mainClock.advanceTimeBy(200)
        dropStackFromConfig()
        repeat(5) { org.robolectric.shadows.ShadowLooper.idleMainLooper(); Thread.sleep(50) }
        compose.onRoot().performTouchInput { up() }
        compose.mainClock.advanceTimeBy(500)
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        Thread.sleep(400)
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        compose.waitForIdle()
        val shown = texts()
        assertTrue("drag note names the active member after the prune: " + shown, shown.any { it.contains("Stack Card") && it.contains("move") })
        assertTrue("drag note does not use the raw stack id: " + shown, shown.none { it.contains("stack-1") && it.contains("move") })
    }
}

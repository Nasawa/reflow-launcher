package dev.nasawa.configlauncher.ui

import android.content.Context
import androidx.compose.ui.test.*
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.ConfigLauncherApp
import dev.nasawa.configlauncher.MainActivity
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Recheck 21 slice 4: the dropped-rows note follows a resize or a content change, survives a swipe, and clears on removal. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class HomeDroppedRowsLifecycleTest {
    private val compose = createAndroidComposeRule<MainActivity>()

    private fun lines(prefix: String, n: Int, bind: Boolean = false) = (1..n).joinToString(",") {
        val t = if (bind) "{data:$prefix$it|default:}" else "$prefix $it"
        """{"type":"text","text":"$t","priority":${if (it > 2) 1 else 9}}"""
    }

    private fun card(id: String, placement: String, bind: Boolean = false) =
        """{"id":"$id","type":"card","requires":6,$placement"title":"$id","capabilities":[{"kind":"data.file"}],
           "layouts":{"4x2":[${lines("Row", 12, bind)}],"4x5":[${lines("Row", 12, bind)}]}}"""

    private fun standalone(h: Int, bind: Boolean = false) =
        Json.parseToJsonElement(card("d-card", "\"page\":\"p2\",\"x\":0,\"y\":0,\"w\":4,\"h\":$h,", bind)) as JsonObject

    private fun stack(h: Int) = Json.parseToJsonElement(
        """{"id":"stack-1","type":"widgetStack","requires":8,"page":"p2","x":0,"y":0,"w":4,"h":$h,"members":[
          ${card("m-drop", "")},
          {"id":"m-other","type":"card","requires":6,"title":"Other","layouts":{"2x1":[{"type":"text","text":"Other"}]}}
        ]}""") as JsonObject

    private val seed = HomeScreenSeed.rule(
        pageItems = emptyList(), extraPages = 1,
        extraElementsFor = { name ->
            when {
                name.contains("stackMember") -> listOf(stack(2))
                false -> listOf(standalone(2, bind = true))
                else -> listOf(standalone(2))
            }
        },
    )
    @get:Rule val chain: RuleChain = RuleChain.outerRule(seed).around(compose)

    private val app get() = ApplicationProvider.getApplicationContext<ConfigLauncherApp>()
    private val source get() = File(app.filesDir, "config/source/launcher.json")

    private fun notes() = app.store.engine.warnings.value.filter { "left out" in it }

    private fun settle() { compose.waitForIdle(); Thread.sleep(150); org.robolectric.shadows.ShadowLooper.idleMainLooper(); compose.waitForIdle() }

    private fun swipe(left: Boolean) {
        compose.onAllNodes(isRoot()).onFirst().performTouchInput { if (left) swipeLeft() else swipeRight() }
        settle()
    }

    private fun page2() {
        compose.waitForIdle()
        swipe(left = true)
    }

    private fun dump() = compose.onAllNodes(SemanticsMatcher("any") { true }, useUnmergedTree = true).fetchSemanticsNodes()
        .flatMap { listOfNotNull(it.config.getOrNull(SemanticsProperties.Text)?.joinToString(), it.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString()) }.distinct().toString()

    private fun rewrite(from: String, to: String) {
        val t = source.readText()
        check(from in t) { "missing $from" }
        source.writeText(t.replace(from, to))
        runBlocking { app.store.engine.poll(force = true) }
        settle()
    }

    private fun data(id: String, n: Int) {
        val d = File(app.filesDir, "cards"); d.mkdirs()
        Thread.sleep(1100) // the change check compares the file stamp
        File(d, "$id.json").writeText("{" + (1..n).joinToString(",") { "\"Row$it\":\"Row $it\"" } + "}")
        runBlocking { app.store.engine.pollWidgets(force = true) }
        settle()
    }

    private fun writeData(id: String, rows: List<Int>) {
        val d = File(app.filesDir, "cards"); d.mkdirs()
        Thread.sleep(1100) // the change check compares the file stamp
        File(d, "$id.json").writeText("{" + rows.joinToString(",") { "\"Row$it\":\"Row $it\"" } + "}")
        runBlocking { app.store.engine.poll(force = true); app.store.engine.pollWidgets(force = true) }
        settle()
    }

    @Test fun resizeToFitClearsTheNoteAndResizingBackDownBringsItBack() {
        page2()
        assertEquals("note at 4x2: ${dump()}", 1, notes().size)
        rewrite("\"w\":4,\"h\":2,", "\"w\":4,\"h\":5,")
        assertEquals("resized to 4x5, everything fits", emptyList<String>(), notes())
        rewrite("\"w\":4,\"h\":5,", "\"w\":4,\"h\":2,")
        assertEquals("resized back to 4x2, the note is back", 1, notes().size)
    }

    @Test fun contentShrinksSoEverythingFitsClearsTheNote() {
        page2()
        assertEquals("note with 12 rows: ${dump()}", 1, notes().size)
        // The card's content shrinks to two rows (same size), so everything fits.
        val t = source.readText()
        val twelve = (1..12).joinToString(",") { """{"type":"text","text":"Row $it","priority":${if (it > 2) 1 else 9}}""" }
        val two = (1..2).joinToString(",") { """{"type":"text","text":"Row $it","priority":9}""" }
        check(twelve in t)
        source.writeText(t.replace(twelve, two))
        runBlocking { app.store.engine.poll(force = true) }
        settle()
        assertEquals("content shrunk, everything fits: ${dump()}", emptyList<String>(), notes())
    }

    @Test fun pathDisappearedWithinTheSameCardIsPruned() {
        page2()
        assertEquals(1, notes().size)
        // Same card, same size: rows 3..6 are removed from its content. The card still drops rows, so the note stays,
        // but the removed paths must not be counted any more.
        val t = source.readText()
        val twelve = (1..12).joinToString(",") { """{"type":"text","text":"Row $it","priority":${if (it > 2) 1 else 9}}""" }
        val fewer = (listOf(1, 2) + (7..12)).joinToString(",") { """{"type":"text","text":"Row $it","priority":${if (it > 2) 1 else 9}}""" }
        source.writeText(t.replace(twelve, fewer))
        runBlocking { app.store.engine.poll(force = true) }
        settle()
        val after = notes()
        assertEquals("still dropping: $after", 1, after.size)
        assertTrue("fewer rows left out than before: $after", "so 6 rows" !in after[0])
    }

    @Test fun swipeAwayKeepsTheNote() {
        page2()
        assertEquals(1, notes().size)
        swipe(left = false)
        assertEquals("swiped back to page 1, note kept", 1, notes().size)
    }

    @Test fun removingTheCardClearsTheNote() {
        page2()
        assertEquals(1, notes().size)
        val root = Json.parseToJsonElement(source.readText()) as JsonObject
        val els = root["elements"] as kotlinx.serialization.json.JsonArray
        source.writeText(JsonObject(root + ("elements" to kotlinx.serialization.json.JsonArray(els.filter { (it as JsonObject)["id"].toString() != "\"d-card\"" }))).toString())
        runBlocking { app.store.engine.poll(force = true) }
        settle()
        assertEquals("card removed", emptyList<String>(), notes())
    }

    @Test fun stackMemberResizeToFitClearsTheNoteAtTheMemberPath() {
        page2()
        val start = notes()
        assertEquals("member note: $start", 1, start.size)
        assertTrue("member path elements[1].members[0]: $start", start[0].startsWith("elements[1].members[0]:"))
        rewrite("\"w\":4,\"h\":2,\"members\"", "\"w\":4,\"h\":5,\"members\"")
        assertEquals("stack resized to 4x5, member fits", emptyList<String>(), notes())
        rewrite("\"w\":4,\"h\":5,\"members\"", "\"w\":4,\"h\":2,\"members\"")
        val back = notes()
        assertEquals("stack resized back to 4x2, member note is back", 1, back.size)
        assertTrue("member path again: $back", back[0].startsWith("elements[1].members[0]:"))
    }
}

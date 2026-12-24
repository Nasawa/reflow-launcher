package dev.nasawa.configlauncher.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.foundation.layout.size
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.card.CardFixtures
import dev.nasawa.configlauncher.card.CardSpec
import dev.nasawa.configlauncher.consent.ConsentStore
import dev.nasawa.configlauncher.store.ConfigEngine
import dev.nasawa.configlauncher.store.LastGoodStore
import dev.nasawa.configlauncher.store.LocalFileSource
import dev.nasawa.configlauncher.store.droppedRowsWarning
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** #535 item 5: a card whose layout leaves nodes out for space adds a note to status.json, and drops it when all fit again. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w320dp-h711dp-xhdpi")
class CardDroppedRows535Test {
    private val tickLocal = androidx.compose.runtime.staticCompositionLocalOf { 0 }
    @get:Rule val rule = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()

    private val crowded = CardFixtures.spec(
        """{"id":"w-x","type":"card","requires":6,"page":"home","x":0,"y":0,"w":2,"h":2,"title":"T",
           "capabilities":[{"kind":"ui.reload"}],
           "layouts":{"2x2":[{"type":"text","role":"title","text":"Line 1","priority":9},{"type":"text","role":"title","text":"Line 2","priority":9},{"type":"text","role":"title","text":"Line 3","priority":9},{"type":"text","role":"title","text":"Line 4","priority":9},{"type":"text","role":"title","text":"Line 5","priority":9},{"type":"text","role":"title","text":"Line 6","priority":9},{"type":"text","role":"title","text":"Line 7","priority":9},{"type":"text","role":"title","text":"Line 8","priority":9}]}}""")

    private val reports = mutableListOf<Pair<String, Int>>()

    @Composable
    private fun card(h: Float) {
        CompositionLocalProvider(LocalDroppedRowsReport provides { id, n -> reports += id to n }) {
            CardTile(CardView(crowded, CardFixtures.env(null), false), 80f, androidx.compose.ui.Modifier.size(160.dp, h.dp))
        }
    }

    @Test fun aCardReportsTheNodesItLeftOutAndZeroWhenTheyFitButNothingWhenItLeaves() {
        val height = androidx.compose.runtime.mutableStateOf(80f)
        val shown = androidx.compose.runtime.mutableStateOf(true)
        rule.setContent { if (shown.value) card(height.value) }
        rule.waitForIdle()
        val small = reports.last { it.first == "w-x" }.second
        assertTrue("a short card leaves nodes out, reported $small", small > 0)
        height.value = 1200f
        rule.waitForIdle()
        assertEquals("a tall card fits everything", 0, reports.last { it.first == "w-x" }.second)
        height.value = 80f
        rule.waitForIdle()
        assertTrue(reports.last().second > 0)
        // Grace #547: leaving composition (a page swipe) reports nothing; the engine keeps the last count while the card is in the config.
        val before = reports.size
        shown.value = false
        rule.waitForIdle()
        assertTrue("no 0 report on leaving composition: $reports", reports.drop(before).none { it.second == 0 })
    }

    @Test fun theEngineWritesTheNoteToStatusJsonAndRemovesItWhenNothingIsLeftOut() = runBlocking {
        val dir = tmp.newFolder()
        val src = LocalFileSource(dir)
        src.file.writeText("""{"schemaVersion":1,"grid":{"columns":4,"rows":6},"pages":[{"id":"home","items":[]}],"elements":[{"id":"w-x","type":"card","requires":4,"page":"home","x":0,"y":0,"w":2,"h":2,"title":"T","capabilities":[{"kind":"data.file"}],"layouts":{"2x2":[{"type":"text","text":"{data:a}"}]}}]}""")
        val consent = ConsentStore(tmp.newFolder())
        val e = ConfigEngine(src, LastGoodStore(tmp.newFolder()), 0, clock = { 1_000_000L }, consent = consent)
        e.poll(force = true)
        fun warnings() = Json.parseToJsonElement(File(dir, ".configlauncher/status.json").readText()).jsonObject["warnings"]!!.jsonArray.map { it.jsonPrimitive.content }
        e.reportDroppedRows("w-x", 2)
        e.refreshStatus()
        assertTrue(warnings().toString(), droppedRowsWarning("elements[0]", "w-x", 2) in warnings())
        e.reportDroppedRows("w-x", 0)
        e.refreshStatus()
        assertFalse(warnings().any { "left out" in it })
        assertEquals("""elements[0]: widget "w-x" doesn't have room for all of its content at this size, so 1 row or item is left out. Make the widget larger to show everything.""", droppedRowsWarning("elements[0]", "w-x", 1))
        assertEquals("""elements[0]: widget "w-x" doesn't have room for all of its content at this size, so 2 rows or items are left out. Make the widget larger to show everything.""", droppedRowsWarning("elements[0]", "w-x", 2))
    }

    private val one = """{"schemaVersion":1,"grid":{"columns":4,"rows":6},"pages":[{"id":"home","items":[]}],"elements":[{"id":"w-x","type":"card","requires":4,"page":"home","x":0,"y":0,"w":2,"h":2,"title":"T","capabilities":[{"kind":"data.file"}],"layouts":{"2x2":[{"type":"text","text":"{data:a}"}]}}]}"""
    private val none = """{"schemaVersion":1,"grid":{"columns":4,"rows":6},"pages":[{"id":"home","items":[]}],"elements":[]}"""

    private fun warningsOf(dir: File) = Json.parseToJsonElement(File(dir, ".configlauncher/status.json").readText()).jsonObject["warnings"]!!.jsonArray.map { it.jsonPrimitive.content }

    @Test fun reportDroppedRowsWritesTheNoteItselfAndAFitClearsIt() {
        val dir = tmp.newFolder()
        val src = LocalFileSource(dir)
        src.file.writeText(one)
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Unconfined)
        val e = ConfigEngine(src, LastGoodStore(tmp.newFolder()), 0, scope = scope, clock = { 1_000_000L }, consent = ConsentStore(tmp.newFolder()))
        runBlocking { e.poll(force = true) }
        e.reportDroppedRows("w-x", 2)
        assertTrue(warningsOf(dir).toString(), droppedRowsWarning("elements[0]", "w-x", 2) in warningsOf(dir))
        // A page swipe leaves composition and reports nothing: a later status write keeps the note.
        runBlocking { e.refreshStatus() }
        assertTrue(warningsOf(dir).toString(), droppedRowsWarning("elements[0]", "w-x", 2) in warningsOf(dir))
        e.reportDroppedRows("w-x", 0)
        assertFalse(warningsOf(dir).toString(), warningsOf(dir).any { "left out" in it })
    }

    @Test fun removingTheCardFromTheConfigClearsItsNote() = runBlocking {
        val dir = tmp.newFolder()
        val src = LocalFileSource(dir)
        src.file.writeText(one)
        val e = ConfigEngine(src, LastGoodStore(tmp.newFolder()), 0, clock = { 1_000_000L }, consent = ConsentStore(tmp.newFolder()))
        e.poll(force = true)
        e.reportDroppedRows("w-x", 2)
        e.refreshStatus()
        assertTrue(warningsOf(dir).toString(), droppedRowsWarning("elements[0]", "w-x", 2) in warningsOf(dir))
        src.file.writeText(none)
        e.poll(force = true)
        assertFalse(warningsOf(dir).toString(), warningsOf(dir).any { "left out" in it })
        src.file.writeText(one)
        e.poll(force = true)
        assertFalse(warningsOf(dir).toString(), warningsOf(dir).any { "left out" in it })
    }

    private fun boundRows(rows: List<Int>, group: Boolean) : String {
        val items = rows.joinToString(",") { """{"type":"text","text":"{data:Row$it|default:}","priority":${if (it > 2) 1 else 9}}""" }
        return items
    }

    private fun boundSpec(group: Boolean) = CardFixtures.spec(
        """{"id":"w-b","type":"card","requires":6,"page":"home","x":0,"y":0,"w":2,"h":2,"title":"T",
           "capabilities":[{"kind":"ui.reload"}],
           "layouts":{"2x2":[${if (group) """{"type":"column","children":[${boundRows((1..12).toList(), true)}]},{"type":"column","children":[${boundRows((21..32).toList(), true)}]}""" else boundRows((1..12).toList(), false)}]}}""")

    private fun dataOf(rows: List<Int>) = "{" + rows.joinToString(",") { "\"Row$it\":\"Row $it\"" } + "}"

    @Composable
    private fun boundCard(spec: CardSpec.Spec, rows: List<Int>, h: Float) {
        tickLocal.current
        CompositionLocalProvider(LocalDroppedRowsReport provides { id, n -> reports += id to n }) {
            CardTile(CardView(spec, CardFixtures.env(dataOf(rows)), false), 80f, androidx.compose.ui.Modifier.size(160.dp, h.dp))
        }
    }

    @Test fun contentShrinksThroughDataSoEverythingFitsClearsTheReport() {
        val rows = androidx.compose.runtime.mutableStateOf((1..12).toList() + (21..32).toList())
        rule.setContent { boundCard(boundSpec(false), rows.value, 80f) }
        rule.waitForIdle()
        assertTrue("12 rows leave some out: $reports", reports.last().second > 0)
        rows.value = listOf(1)
        rule.waitForIdle()
        assertEquals("3 rows fit: $reports", 0, reports.last().second)
    }

    @Test fun aPathThatDisappearedWithinTheSameCardIsPrunedAndOtherContainersKeepTheirs() {
        val rows = androidx.compose.runtime.mutableStateOf((1..12).toList() + (21..32).toList())
        rule.setContent { boundCard(boundSpec(true), rows.value, 80f) }
        rule.waitForIdle()
        val before = reports.last().second
        assertTrue("both columns drop rows: $reports", before > 0)
        // The first column loses rows 3..12, so its dropped paths disappear; the second column still drops rows.
        rows.value = listOf(1, 2) + (21..32)
        rule.waitForIdle()
        val after = reports.last().second
        assertTrue("the second column's dropped rows are still counted: $reports", after > 0)
        assertTrue("the disappeared paths of the first column are pruned: before $before after $after", after < before)
    }

    private fun rowOfColumnsSpec() = CardFixtures.spec(
        """{"id":"w-r","type":"card","requires":6,"page":"home","x":0,"y":0,"w":2,"h":2,"title":"T",
           "capabilities":[{"kind":"ui.reload"}],
           "layouts":{"2x2":[{"type":"row","children":[
             {"type":"column","children":[${boundRows((1..12).toList(), true)}]},
             {"type":"column","children":[${boundRows((21..32).toList(), true)}]}]}]}}""")

    /** Grace #552 B1: a nested column whose rows all resolve to nothing leaves composition; its dropped paths must go too. */
    @Test fun nestedContainerVanishingThroughDataLeavesNoOrphans() {
        val rows = androidx.compose.runtime.mutableStateOf((1..12).toList() + (21..32).toList())
        rule.setContent { boundCard(rowOfColumnsSpec(), rows.value, 80f) }
        rule.waitForIdle()
        assertTrue("both columns drop rows: $reports", reports.last().second > 0)
        rows.value = listOf(21)
        rule.waitForIdle()
        assertEquals("only Row21 is left and fits: $reports", 0, reports.last().second)
    }

    /** Grace #552 D1: a layout with nested containers resized to a layout without them; the nested flows' paths must be cleared. */
    @Test fun resizeFromANestedLayoutToAFlatOneClearsTheNestedPaths() {
        val rows = (1..12).map { """{"type":"text","text":"Row $it","priority":${if (it > 2) 1 else 9}}""" }.joinToString(",")
        val spec = CardFixtures.spec(
            """{"id":"w-n","type":"card","requires":6,"page":"home","x":0,"y":0,"w":2,"h":2,"title":"T",
               "capabilities":[{"kind":"ui.reload"}],
               "layouts":{"2x1":[{"type":"row","children":[{"type":"column","children":[$rows]}]}],
                            "2x2":[{"type":"text","text":"Short","priority":9}]}}""")
        val span = androidx.compose.runtime.mutableStateOf(spec.copy(h = 1))
        rule.setContent {
            CompositionLocalProvider(LocalDroppedRowsReport provides { id, n -> reports += id to n }) {
                CardTile(CardView(span.value, CardFixtures.env(null), false), 80f, androidx.compose.ui.Modifier.size(160.dp, if (span.value.h == 1) 80.dp else 160.dp))
            }
        }
        rule.waitForIdle()
        assertTrue("nested layout drops rows: $reports", reports.last().second > 0)
        span.value = spec
        rule.waitForIdle()
        assertEquals("the flat 2x2 layout fits, so the nested flows' dropped paths are gone: $reports", 0, reports.last().second)
    }

    /** Grace #547 with the #552 B1 dispose cleanup: a nested card leaving composition (a page swipe) reports nothing. */
    @Test fun nestedCardLeavingCompositionReportsNoZero() {
        val shown = androidx.compose.runtime.mutableStateOf(true)
        rule.setContent { if (shown.value) boundCard(rowOfColumnsSpec(), (1..12).toList() + (21..32).toList(), 80f) }
        rule.waitForIdle()
        assertTrue("both columns drop rows: $reports", reports.last().second > 0)
        val before = reports.size
        shown.value = false
        rule.waitForIdle()
        assertTrue("no 0 report when the nested card leaves composition: $reports", reports.drop(before).none { it.second == 0 })
    }

    /** Grace #552 D8: recompose the card between two reports; a `reported` set that isn't remembered would forget the first report's paths. */
    @Test fun recomposeBetweenReportsStillPrunesDisappearedPaths() {
        val rows = androidx.compose.runtime.mutableStateOf((1..12).toList() + (21..32).toList())
        val tick = androidx.compose.runtime.mutableIntStateOf(0)
        rule.setContent { CompositionLocalProvider(tickLocal provides tick.intValue) { boundCard(boundSpec(true), rows.value, 80f) } }
        rule.waitForIdle()
        val before = reports.last().second
        assertTrue("both columns drop rows: $reports", before > 0)
        tick.intValue++
        rule.waitForIdle()
        rows.value = listOf(1, 2) + (21..32)
        rule.waitForIdle()
        val after = reports.last().second
        assertTrue("the second column's dropped rows are still counted: $reports", after > 0)
        assertTrue("paths that disappeared after a recomposition are pruned: before $before after $after", after < before)
    }

    /** Grace #552 N3: when the first of the columns in a row vanishes, the others' dropped rows are never undercounted. */
    @Test fun firstColumnVanishingDoesNotUndercountTheOthersTransiently() {
        val rows = androidx.compose.runtime.mutableStateOf((1..12).toList() + (21..32).toList())
        rule.setContent { boundCard(rowOfColumnsSpec(), rows.value, 80f) }
        rule.waitForIdle()
        val before = reports.size
        rows.value = (21..32).toList()
        rule.waitForIdle()
        val seq = reports.drop(before - 1).map { it.second }
        val settled = reports.last().second
        assertTrue("the remaining column still drops rows: $reports", settled > 0)
        assertTrue("no report dips below the settled count: $seq", seq.all { it >= settled })
    }

    private fun rowOfThreeColumnsSpec() = CardFixtures.spec(
        """{"id":"w-r3","type":"card","requires":6,"page":"home","x":0,"y":0,"w":2,"h":2,"title":"T",
           "capabilities":[{"kind":"ui.reload"}],
           "layouts":{"2x2":[{"type":"row","children":[
             {"type":"column","children":[${boundRows((1..12).toList(), true)}]},
             {"type":"column","children":[${boundRows((21..32).toList(), true)}]},
             {"type":"column","children":[${boundRows((41..52).toList(), true)}]}]}]}}""")

    /** Grace #552 N3: emptying the first of three columns never reports fewer dropped rows than settle. */
    @Test fun firstOfThreeColumnsVanishingDoesNotUndercountTransiently() {
        val rows = androidx.compose.runtime.mutableStateOf((1..12).toList() + (21..32).toList() + (41..52).toList())
        rule.setContent { boundCard(rowOfThreeColumnsSpec(), rows.value, 80f) }
        rule.waitForIdle()
        val before = reports.size
        rows.value = (21..32).toList() + (41..52).toList()
        rule.waitForIdle()
        val seq = reports.drop(before - 1).map { it.second }
        println("N3SEQ " + seq)
        val settled = reports.last().second
        assertTrue("the remaining columns still drop rows: $reports", settled > 0)
        assertTrue("no report dips below the settled count: $seq", seq.all { it >= settled })
    }
}

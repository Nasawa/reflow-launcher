package dev.nasawa.configlauncher.model

import dev.nasawa.configlauncher.card.CardFixtures
import dev.nasawa.configlauncher.card.CardResolve
import dev.nasawa.configlauncher.card.CardResolve.EnglishWords
import dev.nasawa.configlauncher.card.CardSpec
import dev.nasawa.configlauncher.config.Bindings
import dev.nasawa.configlauncher.config.ConfigCodec
import dev.nasawa.configlauncher.config.Elements
import dev.nasawa.configlauncher.config.ParseResult
import dev.nasawa.configlauncher.consent.Consent
import dev.nasawa.configlauncher.consent.ConsentStore
import dev.nasawa.configlauncher.model.RecipeEdits.Recipe
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.Instant

/** #364 RW-5: the `Reflow Launcher` picker recipes (reflow-widgets.md §9): one write each, valid, Show-only, and what they draw. */
class RecipeEditsTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun cfg(columns: Int = 4, rows: Int = 6, pages: Int = 1, extra: String = "") =
        (ConfigCodec.decode("""{"schemaVersion":1,"grid":{"columns":$columns,"rows":$rows},"pages":[${(1..pages).joinToString(",") { """{"id":"page-$it","items":[]}""" }}]$extra}""") as ParseResult.Ok).config
    private fun id(e: Edit.AddElement) = e.element["id"]!!.jsonPrimitive.content

    // ---- one write

    @Test fun eachRecipeIsOneAddElementThatAppliesAndRoundTripsThroughTheCodec() {
        for (r in RecipeEdits.ALL) {
            val c = cfg()
            val edit = RecipeEdits.place(c, "page-1", r) { 12345 }!!
            val applied = Edits.apply(c, edit)
            assertTrue("$r applies", applied.applied)
            assertEquals("$r: one element added", 1, applied.config.elements!!.size)
            assertNull("$r: fits the page, no new page", edit.newPage)
            val e = edit.element
            assertEquals("card", e["type"]!!.jsonPrimitive.content)
            assertEquals(r.w, e["w"]!!.jsonPrimitive.int); assertEquals(r.h, e["h"]!!.jsonPrimitive.int)
            assertTrue(id(edit).startsWith("w-${r.key}-"))
            // What would be written is a valid file, with no warning (no unknown icon, no skipped card).
            val text = ConfigCodec.encode(applied.config)
            val back = (ConfigCodec.decode(text) as? ParseResult.Ok)?.config ?: error("$r: ${(ConfigCodec.decode(text) as ParseResult.Invalid).errors}")
            assertEquals("$r: no warnings", emptyList<String>(), Elements.warnings(back))
            assertEquals("$r: stable on a second write", text, ConfigCodec.encode(back))
        }
    }

    @Test fun placementFollowsThePickerOrder() {
        // Page 1 is full of a 4x6 element: the recipe goes to the next page, then wraps to an earlier one, then a new page.
        val full = ""","elements":[{"id":"w-full","type":"card","requires":6,"page":"page-1","x":0,"y":0,"w":4,"h":6,"layouts":{"1x1":[{"type":"text","text":"x"}]}}]"""
        val c = cfg(pages = 2, extra = full)
        assertEquals("page-2", RecipeEdits.place(c, "page-1", Recipe.Battery)!!.element["page"]!!.jsonPrimitive.content)
        assertEquals("page-2", RecipeEdits.place(c, "page-2", Recipe.Battery)!!.element["page"]!!.jsonPrimitive.content)
        val one = cfg(pages = 1, extra = full)
        val e = RecipeEdits.place(one, "page-1", Recipe.Battery)!!
        assertEquals("page-2", e.newPage); assertEquals("page-2", e.element["page"]!!.jsonPrimitive.content)
        assertTrue(Edits.apply(one, e).applied)
        // Nothing fits and the page limit is reached: null (the picker toasts `home_full`).
        val many = cfg(pages = Edits.MAX_PAGES, extra = full.replace("page-1", "page-1"))
        val allFull = many.copy(elements = many.pages.mapIndexed { i, p ->
            (many.elements!![0] as kotlinx.serialization.json.JsonObject).let { o -> kotlinx.serialization.json.JsonObject(o + mapOf("id" to JsonPrimitive("w-full-$i"), "page" to JsonPrimitive(p.id))) }
        })
        assertNull(RecipeEdits.place(allFull, "page-1", Recipe.Battery))
        // A grid narrower than the recipe is full too (here every page is taken up, so no new page either).
        val narrow = cfg(columns = 3).let { c3 ->
            val pages = (1..Edits.MAX_PAGES).map { Page("p$it") }
            c3.copy(pages = pages, elements = pages.mapIndexed { i, p -> kotlinx.serialization.json.JsonObject(mapOf(
                "id" to JsonPrimitive("w-$i"), "type" to JsonPrimitive("card"), "requires" to JsonPrimitive(6), "page" to JsonPrimitive(p.id),
                "x" to JsonPrimitive(0), "y" to JsonPrimitive(0), "w" to JsonPrimitive(3), "h" to JsonPrimitive(6))) })
        }
        assertNull(RecipeEdits.place(narrow, "p1", Recipe.SearchBar))
    }

    @Test fun idsAreUniqueAcrossTheWholeFile() {
        var c = cfg(rows = 12)
        var n = 0   // 7 for the first two draws (so the second add collides and is redrawn), then 100, 101, ...
        repeat(3) {
            val e = RecipeEdits.place(c, "page-1", Recipe.Note) { if (n++ < 2) 7 else 100 + n }!!
            c = Edits.apply(c, e).config
        }
        assertEquals(3, c.elements!!.map { id(Edit.AddElement(it)) }.toSet().size)
    }

    // ---- the fixture pins the recipes (a copy for the Python validator and the JSON Schema check)

    @Test fun recipesMatchTheSharedFixtureExactly() {
        val pos = mapOf("clock" to (0 to 2), "battery" to (2 to 2), "alarm" to (0 to 4), "note" to (2 to 4), "glance" to (0 to 6), "search" to (0 to 7))
        assertEquals(pos.keys, RecipeEdits.ALL.map { it.key }.toSet())
        for (r in RecipeEdits.ALL) {
            val (x, y) = pos.getValue(r.key)
            val want = CardFixtures.card("card-recipes", "w-${r.key}")
            assertEquals("${r.key}: test-fixtures/configs/valid/card-recipes.json and RecipeEdits.kt drifted", want, RecipeEdits.element(r, "w-${r.key}", "home", x, y))
        }
    }

    // ---- no prompt

    @Test fun everyRecipeGoesLiveWithNoPrompt() {
        val s = ConsentStore(tmp.newFolder())
        var c = cfg(rows = 12, pages = 1)
        for (r in RecipeEdits.ALL) c = Edits.apply(c, RecipeEdits.place(c, "page-1", r)!!).config
        assertEquals(6, c.elements!!.size)
        val report = s.report(c)
        assertEquals(6, report.size)
        assertTrue("no recipe asks: ${report.map { it.id to it.state }}", report.all { it.state == Consent.State.Allowed })
        assertTrue("and none has a line that needs an OK", report.all { st -> st.lines.none(Consent::needsOk) && st.missing.isEmpty() })
    }

    @Test fun anAmbientCardWithTheShowKindsGoesLiveWithNoPrompt() {
        val s = ConsentStore(tmp.newFolder())
        val c = cfg(extra = ""","elements":[{"id":"w-1","type":"card","requires":6,"page":"page-1","x":0,"y":0,"w":2,"h":2,
            "capabilities":[{"kind":"data.file"},{"kind":"ui.reload"},{"kind":"ui.openDrawer"}],
            "layouts":{"2x2":[{"type":"text","text":"{battery}% {batteryState} {nextAlarm} {time} {date}","tap":{"kind":"ui.openDrawer"}},
                              {"type":"button","label":"Reload","tap":{"kind":"ui.reload"}}]}}]""")
        assertEquals(Consent.State.Allowed, s.report(c).single().state)
        assertEquals("ui.openDrawer is silent: it adds no line", listOf("data.file", "ui.reload"), Consent.lines(c.elements!![0]))
    }

    // ---- what they draw

    private val denver = CardFixtures.ZONE
    private fun env(percent: Int?, charging: Boolean = false, full: Boolean = false, plugged: Boolean = false, alarm: Instant? = null) =
        CardFixtures.env().copy(batteryPercent = percent, charging = charging, full = full, plugged = plugged, nextAlarm = alarm)

    private fun texts(r: Recipe, env: Bindings.Env, w: Int = r.w, h: Int = r.h): List<String> {
        val spec = CardSpec.parse(RecipeEdits.element(r, "w-x", "home", 0, 0))!!
        val layout = CardResolve.chooseLayout(spec.layouts, w, h)!!
        return CardResolve.flatten(CardResolve.nodes(spec, layout.nodes, env, EnglishWords)).filterIsInstance<CardResolve.Text>().map { it.text }
    }

    @Test fun clockShowsTheTimeAndTheDate() {
        assertEquals(listOf("9:00", "Oct 19, 2026"), texts(Recipe.ClockDate, env(80)))
        assertEquals("the 2x1 layout is the time alone", listOf("9:00"), texts(Recipe.ClockDate, env(80), 2, 1))
    }

    @Test fun batteryDrawsTheFractionAndTheStateWhenThereIsOne() {
        val low = CardSpec.parse(RecipeEdits.element(Recipe.Battery, "w-x", "home", 0, 0))!!.let { s ->
            CardResolve.flatten(CardResolve.nodes(s, CardResolve.chooseLayout(s.layouts, 2, 2)!!.nodes, env(14), EnglishWords))
        }
        assertEquals(14.0, low.filterIsInstance<CardResolve.Progress>().single().percent!!, 1e-9)
        assertEquals(listOf("14%", "low"), low.filterIsInstance<CardResolve.Text>().map { it.text })
        assertEquals("a healthy battery draws no state line", listOf("80%"), texts(Recipe.Battery, env(80)))
        assertEquals(listOf("80%", "not charging"), texts(Recipe.Battery, env(80, plugged = true)))
        assertEquals(listOf("80%", "charging"), texts(Recipe.Battery, env(80, charging = true)))
        assertEquals(listOf("100%", "full"), texts(Recipe.Battery, env(100, charging = true, full = true)))
        // No reading yet: the bar is an empty track and the number is a dash.
        val none = CardSpec.parse(RecipeEdits.element(Recipe.Battery, "w-x", "home", 0, 0))!!.let { s ->
            CardResolve.flatten(CardResolve.nodes(s, CardResolve.chooseLayout(s.layouts, 2, 2)!!.nodes, env(null), EnglishWords))
        }
        assertNull(none.filterIsInstance<CardResolve.Progress>().single().percent)
    }

    @Test fun nextAlarmShowsNoAlarmSetWhenThereIsNone() {
        assertEquals(listOf("No alarm set"), texts(Recipe.NextAlarm, env(80)))
        val alarm = Instant.parse("2026-10-20T13:30:00Z")   // 07:30 in Denver
        assertEquals(listOf("7:30"), texts(Recipe.NextAlarm, env(80, alarm = alarm)))
    }

    @Test fun atAGlanceDropsTheUninterestingParts() {
        assertEquals("time and date only", listOf("9:00", "Oct 19, 2026"), texts(Recipe.AtAGlance, env(80)))
        assertEquals(listOf("9:00", "Oct 19, 2026", "low"), texts(Recipe.AtAGlance, env(14)))
        assertEquals(listOf("9:00", "Oct 19, 2026", "7:30", "charging"), texts(Recipe.AtAGlance, env(50, charging = true, alarm = Instant.parse("2026-10-20T13:30:00Z"))))
    }

    @Test fun searchBarTapsOpenTheDrawerWithTheKeyboardByDefault() {
        val spec = CardSpec.parse(RecipeEdits.element(Recipe.SearchBar, "w-x", "home", 0, 0))!!
        val tile = CardResolve.nodes(spec, spec.layouts.single().nodes, env(80), EnglishWords).single() as CardResolve.Group
        assertEquals(CardSpec.Tap.OpenDrawer(keyboard = true), tile.tap)
        assertTrue(CardResolve.allowed(spec, tile.tap))
        assertEquals(listOf("Search apps"), CardResolve.flatten(listOf(tile)).filterIsInstance<CardResolve.Text>().map { it.text })
    }

    private fun summary(r: Recipe, env: Bindings.Env): String {
        val spec = CardSpec.parse(RecipeEdits.element(r, "w-x", "home", 0, 0))!!
        return Bindings.expand(spec.summary!!, env).text
    }

    @Test fun talkBackSummariesDoNotRepeatTheTitleAndUseCommas() {
        assertEquals("9:00, Oct 19, 2026", summary(Recipe.ClockDate, env(80)))
        assertEquals("82 percent, charging", summary(Recipe.Battery, env(82, charging = true)))
        assertEquals("82 percent", summary(Recipe.Battery, env(82)))
        assertEquals("82 percent, not charging", summary(Recipe.Battery, env(82, plugged = true)))
        assertEquals("15 percent, low", summary(Recipe.Battery, env(15)))
        assertEquals("14 percent, low", summary(Recipe.Battery, env(14)))
        assertEquals("100 percent, full", summary(Recipe.Battery, env(100, charging = true, full = true)))
        assertEquals("No alarm set", summary(Recipe.NextAlarm, env(80)))
        assertEquals("7:30", summary(Recipe.NextAlarm, env(80, alarm = Instant.parse("2026-10-20T13:30:00Z"))))
        assertEquals("9:00, Oct 19, 2026", summary(Recipe.AtAGlance, env(80)))
        assertEquals("9:00, Oct 19, 2026, 7:30, charging", summary(Recipe.AtAGlance, env(50, charging = true, alarm = Instant.parse("2026-10-20T13:30:00Z"))))
        assertEquals("Your note goes here. Change it in your layout file.", summary(Recipe.Note, env(null)))
        assertEquals("Search apps", summary(Recipe.SearchBar, env(80)))
    }

    @Test fun noteIsLiteralText() {
        assertEquals(1, texts(Recipe.Note, env(null)).size)
        assertEquals("Your note goes here. Change it in your layout file.", texts(Recipe.Note, env(null))[0])
    }
}

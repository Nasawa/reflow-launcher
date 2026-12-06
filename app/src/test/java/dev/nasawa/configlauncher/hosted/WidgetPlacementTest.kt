package dev.nasawa.configlauncher.hosted

import dev.nasawa.configlauncher.config.ConfigCodec
import dev.nasawa.configlauncher.config.Elements
import dev.nasawa.configlauncher.config.ParseResult
import dev.nasawa.configlauncher.hosted.WidgetPlacement.Sizes
import dev.nasawa.configlauncher.model.Edit
import dev.nasawa.configlauncher.model.Edits
import dev.nasawa.configlauncher.model.LauncherConfig
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** #302 NW-5: size-to-cells and the free-rectangle search (ux.md §16.1). */
class WidgetPlacementTest {
    private fun cfg(s: String) = (ConfigCodec.decode(s) as? ParseResult.Ok)?.config ?: error("invalid: $s")
    private fun doc(cols: Int, rows: Int, pages: String, els: String = "") =
        """{"schemaVersion":1,"grid":{"columns":$cols,"rows":$rows},"pages":[$pages]${if (els.isEmpty()) "" else ""","elements":[$els]"""}}"""
    private fun app(id: String, x: Int, y: Int) = """{"id":"$id","type":"app","package":"p.${id.replace("-", "_")}","x":$x,"y":$y}"""
    private fun page(id: String, vararg items: String) = """{"id":"$id","items":[${items.joinToString(",")}]}"""
    private fun fullPage(id: String, cols: Int, rows: Int) =
        page(id, *(0 until rows).flatMap { y -> (0 until cols).map { x -> app("$id-$x-$y", x, y) } }.toTypedArray())
    private val rnd = { 7 }

    @Test fun defaultCellsPreferTargetCellsElseRoundMinUp() {
        // Target cells (API 31+) win.
        assertEquals(3 to 2, WidgetPlacement.defaultCells(Sizes(40f, 40f, 3, 2), 80f, 100f, 4, 5))
        // min 180×110 dp on 80×100 cells → 3×2 (rounded up, 0.5 dp tolerance as in HostedWidgets.cells).
        assertEquals(3 to 2, WidgetPlacement.defaultCells(Sizes(180f, 110f), 80f, 100f, 4, 5))
        assertEquals(2 to 1, WidgetPlacement.defaultCells(Sizes(160.4f, 100.4f), 80f, 100f, 4, 5))
        // Clamped to the grid, never below 1×1.
        assertEquals(4 to 5, WidgetPlacement.defaultCells(Sizes(1000f, 1000f, 0, 9), 80f, 100f, 4, 5))
        assertEquals(1 to 1, WidgetPlacement.defaultCells(Sizes(0f, 0f), 80f, 100f, 4, 5))
    }

    /** #444: the default never exceeds the provider's maximum, and never goes below its minimum. */
    @Test fun defaultCellsStayWithinTheProvidersBounds() {
        // Claw's shortcuts widget: target 3×2, a maximum that fits 6 cells wide but one row tall (cells 80×100 dp).
        val shortcuts = Sizes(40f, 40f, 3, 2, maxResizeWDp = 480f, maxResizeHDp = 100f)
        assertEquals("the 2-row target is held to the 1-row maximum", 3 to 1, WidgetPlacement.defaultCells(shortcuts, 80f, 100f, 4, 5))
        // A maximum above the target changes nothing; so does none (0 = unset).
        assertEquals(3 to 2, WidgetPlacement.defaultCells(Sizes(40f, 40f, 3, 2, 480f, 300f), 80f, 100f, 4, 5))
        assertEquals(3 to 2, WidgetPlacement.defaultCells(Sizes(40f, 40f, 3, 2), 80f, 100f, 4, 5))
        // Width held too; the other axis is left alone.
        assertEquals(2 to 2, WidgetPlacement.defaultCells(Sizes(40f, 40f, 3, 2, maxResizeWDp = 170f), 80f, 100f, 4, 5))
        // The same without target cells (older Android or none declared): min rounded up, then held to the maximum.
        assertEquals(2 to 2, WidgetPlacement.defaultCells(Sizes(100f, 110f, 4, 0, maxResizeWDp = 170f, maxResizeHDp = 220f), 80f, 100f, 4, 5))
        // A target below the provider's minimum size is raised to the minimum (180×110 dp is 3×2 cells).
        assertEquals(3 to 2, WidgetPlacement.defaultCells(Sizes(180f, 110f, 1, 1), 80f, 100f, 4, 5))
        // Minimum above what the maximum fits: our cells can't satisfy both, the minimum wins (facts does not raise the max).
        assertEquals(2 to 2, WidgetPlacement.defaultCells(Sizes(160f, 190f, 0, 0, maxResizeWDp = 79f, maxResizeHDp = 150f), 80f, 100f, 4, 5))
    }

    @Test fun aPlacedDefaultIsInRangeWhenMinAndMaxDontConflict() {
        // At the same cell size as the pick: when min and max don't conflict, the placed default is inside facts().
        // When they do (min > max), the picker still places the minimum, and facts no longer raises the max to it.
        for (maxH in listOf(0f, 60f, 100f, 150f, 260f, 400f)) for (maxW in listOf(0f, 60f, 170f, 480f)) for (tH in 0..3) for (tW in 0..4) {
            val s = Sizes(120f, 60f, tW, tH, maxW, maxH)
            val (w, h) = WidgetPlacement.defaultCells(s, 80f, 100f, 4, 5)
            val facts = HostedWidgets.facts(null, HostedWidgets.ProviderSize(true, true, s.minWDp, s.minHDp, 0f, 0f, maxW, maxH, tW, tH), 80f, 100f)
            val conflict = (facts.maxW != null && (facts.minW ?: 0) > facts.maxW!!) ||
                (facts.maxH != null && (facts.minH ?: 0) > facts.maxH!!)
            if (conflict) {
                if (facts.maxW != null && (facts.minW ?: 0) > facts.maxW!!) assertEquals("min wins on width", facts.minW, w)
                if (facts.maxH != null && (facts.minH ?: 0) > facts.maxH!!) assertEquals("min wins on height", facts.minH, h)
            } else {
                assertNull("$s placed at ${w}×$h is outside ${facts}", HostedWidgets.range(w, h, facts))
            }
        }
    }

    @Test fun factsDoesNotRaiseTheMaxToTheDefaultOrTheMin() {
        // Target 3×2, maxResizeHeight 100 dp, cells 80×100: the max is one row, not raised to the 2-row default.
        val f = HostedWidgets.facts(null, HostedWidgets.ProviderSize(true, true, 40f, 40f, 0f, 0f, 480f, 100f, 3, 2), 80f, 100f)
        assertEquals(6, f.maxW)
        assertEquals(1, f.maxH)
        assertEquals(3 to 1, WidgetPlacement.defaultCells(Sizes(40f, 40f, 3, 2, 480f, 100f), 80f, 100f, 4, 5))
    }

    @Test fun freeRectSkipsItemsAndElementCellsRowByRow() {
        val c = cfg(doc(4, 5, page("home", app("a", 0, 0), app("b", 3, 0)),
            """{"id":"w-x","type":"appWidget","requires":5,"page":"home","x":0,"y":1,"w":2,"h":2,"content":{"provider":{"package":"a.b","class":".W"}}}"""))
        val home = c.pages.single()
        assertEquals(1 to 0, WidgetPlacement.freeRect(c, home, 2, 1))
        assertEquals(2 to 1, WidgetPlacement.freeRect(c, home, 2, 2))
        assertEquals(0 to 3, WidgetPlacement.freeRect(c, home, 4, 2))
        assertNull(WidgetPlacement.freeRect(c, home, 4, 3))
    }

    @Test fun placeUsesCurrentPageThenTheNextThenEarlierThenANewPage() {
        val c = cfg(doc(4, 5, fullPage("p1", 4, 5) + "," + page("p2", app("a", 0, 0)) + "," + page("p3")))
        // Current page p3 has room.
        assertEquals("p3", WidgetPlacement.place(c, "p3", "com.x", "com.x.W", 2, 2, "Clock", rnd)!!.element.page())
        // Current p1 is full → the next page, p2.
        val e = WidgetPlacement.place(c, "p1", "com.x", "com.x.W", 2, 2, "Clock", rnd)!!
        assertEquals("p2", e.element.page()); assertEquals(1, e.element.int("x")); assertEquals(0, e.element.int("y"))
        assertNull(e.newPage)
        // A 4×5 widget only fits an empty page: p3, even from p2 (wraps forward).
        assertEquals("p3", WidgetPlacement.place(c, "p2", "com.x", "com.x.W", 4, 5, null, rnd)!!.element.page())
        // Nothing fits anywhere → a new page (lowest unused page-N), in the same write.
        val full = cfg(doc(4, 5, fullPage("p1", 4, 5) + "," + fullPage("page-1", 4, 5)))
        val n = WidgetPlacement.place(full, "p1", "com.x", "com.x.W", 1, 1, null, rnd)!!
        assertEquals("page-2", n.newPage); assertEquals("page-2", n.element.page())
        assertEquals(0, n.element.int("x")); assertEquals(0, n.element.int("y"))
    }

    @Test fun twentyFullPagesIsHomeFull() {
        val c = cfg(doc(4, 5, (1..Edits.MAX_PAGES).joinToString(",") { fullPage("p$it", 4, 5) }))
        assertNull(WidgetPlacement.place(c, "p1", "com.x", "com.x.W", 1, 1, null, rnd))
    }

    @Test fun pickingWritesExactlyOneElementWithProviderPageAndCells() {
        val c = cfg(doc(4, 5, page("home", app("a", 0, 0))))
        val e = WidgetPlacement.place(c, "home", "com.example.clock", "com.example.clock.Digital", 2, 1, "Digital clock", rnd)!!
        val r = Edits.apply(c, e)
        assertTrue(r.applied)
        assertEquals(c.pages, r.config.pages)
        assertEquals(c.dock, r.config.dock)
        val el = r.config.elements!!.single()
        assertEquals(listOf("id", "type", "requires", "page", "x", "y", "w", "h", "content"), el.keys.toList())
        assertTrue(el["id"]!!.jsonPrimitive.content.startsWith("w-digital-clock-"))
        assertEquals("""{"provider":{"package":"com.example.clock","class":"com.example.clock.Digital"}}""", el["content"].toString())
        assertEquals(Elements.Placement("home", 1, 0, 2, 1), Elements.placement(el))
        // It round-trips through the codec and validator as a valid level-5 appWidget.
        assertTrue(ConfigCodec.decode(ConfigCodec.encode(r.config)) is ParseResult.Ok)
        // New page: that page and the element, nothing else.
        val full = cfg(doc(4, 5, fullPage("home", 4, 5)))
        val n = Edits.apply(full, WidgetPlacement.place(full, "home", "com.x", "com.x.W", 2, 2, null, rnd)!!)
        assertEquals(listOf("home", "page-1"), n.config.pages.map { it.id })
        assertTrue(n.config.pages[1].items.isEmpty())
        assertEquals(1, n.config.elements!!.size)
    }

    @Test fun addElementSkipsWhenTheCellsAreNoLongerFree() {
        val c = cfg(doc(4, 5, page("home")))
        val e = WidgetPlacement.place(c, "home", "com.x", "com.x.W", 2, 2, null, rnd)!!
        // A merge put an app into the rectangle before the edit replayed: skipped, not an overlap (B2).
        val moved = cfg(doc(4, 5, page("home", app("z", 1, 1))))
        assertFalse(Edits.apply(moved, e).applied)
        // Outside the grid is skipped too.
        assertFalse(Edits.apply(c, Edit.AddElement(WidgetPlacement.element("w-o", "home", 3, 0, 2, 1, "a.b", "a.b.W"))).applied)
    }

    // #313 review (Grace's surviving mutants): a replayed AddElement must hold on its own, not only through place().
    @Test fun addElementNewPageRespectsThe20PageCap() {
        val full = cfg(doc(4, 5, (1..20).joinToString(",") { page("p$it") }))
        val e = Edit.AddElement(WidgetPlacement.element("w-n", "page-21", 0, 0, 1, 1, "a.b", "a.b.W"), newPage = "page-21")
        val r = Edits.apply(full, e)
        assertFalse("21st page refused", r.applied)
        assertEquals(20, r.config.pages.size)
        // One below the cap: the page is added with the element, in one edit.
        val ok = Edits.apply(cfg(doc(4, 5, (1..19).joinToString(",") { page("p$it") })), e)
        assertTrue(ok.applied)
        assertEquals(20, ok.config.pages.size)
        assertEquals("page-21", ok.config.pages.last().id)
    }

    @Test fun addElementOnAMissingPageIsRefused() {
        val c = cfg(doc(4, 5, page("home")))
        val r = Edits.apply(c, Edit.AddElement(WidgetPlacement.element("w-x", "gone", 0, 0, 1, 1, "a.b", "a.b.W")))
        assertFalse(r.applied)
        assertTrue(r.config.elements.orEmpty().isEmpty())
        assertEquals(listOf("home"), r.config.pages.map { it.id })
    }

    /** The screen-matrix fixtures (the grids Grace's harness runs): every default size places, and never overlaps. */
    @Test fun screenMatrixGridsPlaceWithoutOverlap() {
        val dir = listOf(File("../scripts/screen-matrix"), File("scripts/screen-matrix")).first { it.isDirectory }
        val files = dir.listFiles { f -> f.name.endsWith(".json") }!!.sortedBy { it.name }
        assertTrue(files.size >= 5)
        for (f in files) {
            var c: LauncherConfig = cfg(f.readText())
            for ((w, h) in listOf(1 to 1, 2 to 1, 2 to 2, 4 to 1, 4 to 2, 3 to 3)) {
                val e = WidgetPlacement.place(c, c.pages.first().id, "com.x", "com.x.W$w$h", w, h, null, { w * 10 + h }) ?: continue
                val r = Edits.apply(c, e)
                assertTrue("${f.name} ${w}x$h", r.applied)
                c = r.config
                assertTrue("${f.name} ${w}x$h valid", ConfigCodec.decode(ConfigCodec.encode(c)) is ParseResult.Ok)
            }
        }
    }

    private fun JsonObject.page() = this["page"]!!.jsonPrimitive.content
    private fun JsonObject.int(k: String) = this[k]!!.jsonPrimitive.int
}

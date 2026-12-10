package dev.nasawa.configlauncher.hosted

import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.config.ConfigCodec
import dev.nasawa.configlauncher.config.ParseResult
import dev.nasawa.configlauncher.model.Grid
import dev.nasawa.configlauncher.ui.ElementInfo
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * #466 (Archimedes' ruling): a landscape pick on a 4-column grid. A provider that fits gets an in-range default with no
 * frame and no status line; one whose minimum exceeds the grid is clamped to the grid and warned (never refused, never a
 * smaller "safe" default); the stepper runs from the provider's minimum to its maximum at the current cell, capped by the
 * grid; and a rotation (a new cell size) never re-runs, adds or clears the check. Cells are fed in directly: the tests
 * never depend on a device.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class WidgetLandscapeSizeTest {
    @get:Rule val tmp = TemporaryFolder()
    private val app = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val d get() = app.resources.displayMetrics.density
    private val grid = Grid(4, 5)

    /** A shortcuts-style provider: min 250 × 56 dp, resizable both ways, no maximum. */
    private fun shortcuts() = AppWidgetProviderInfo().apply {
        provider = ComponentName("com.s", "com.s.Shortcuts"); minWidth = (250 * d).toInt(); minHeight = (56 * d).toInt()
        resizeMode = AppWidgetProviderInfo.RESIZE_BOTH
    }

    private val info = shortcuts()
    private fun runtime(): WidgetRuntime {
        val r = WidgetRuntime(app, WidgetHost(app), WidgetBindings(tmp.newFolder(), object : WidgetBindings.Host {
            override fun ids() = IntArray(0); override fun delete(appWidgetId: Int) {}
        }), installedProviders = { listOf(info) }, background = { it.run() }, startConfigure = { _, _, _ -> })
        r.refresh(); return r
    }

    private fun cfgOf(w: Int, h: Int) = (ConfigCodec.decode(
        """{"schemaVersion":1,"grid":{"columns":4,"rows":5},"pages":[{"id":"home","items":[]}],"elements":[${
            WidgetPlacement.element("w-s", "home", 0, 0, w, h, "com.s", "com.s.Shortcuts")}]}""") as ParseResult.Ok).config

    @Test fun aProviderThatFitsGetsAnInRangeDefaultWithNoFrameAndNoStatusLine() {
        val r = runtime()
        r.setCell(90.3f, 72f)                                    // an A51 landscape cell, measured without the keyboard
        val pick = r.picks(grid).single()
        val f = r.facts(info)
        assertEquals(3 to 1, pick.w to pick.h)
        assertTrue("the default is in the provider's range: ${f.minW}×${f.minH}", pick.w >= f.minW!! && pick.h >= f.minH!!)
        val c = cfgOf(pick.w, pick.h)
        assertNull("no frame", r.tiles(c).single().range)
        assertTrue("no status line", r.warnings(c).isEmpty())
        val b = ElementInfo.sizeBounds(c, "w-s", f)!!
        assertEquals("the stepper offers the 1-row height", 1, b.minH)
    }

    @Test fun aMinimumAboveTheGridIsClampedToTheGridAndWarnedNeverRefusedOrShrunk() {
        val r = runtime()
        r.setCell(62f, 50f)                                      // cells so small that 250 dp needs 5 columns of a 4-column grid
        val f = r.facts(info)
        assertEquals(5, f.minW); assertEquals(2, f.minH)
        val pick = r.picks(grid).single()
        assertTrue("sized", pick.sized)
        assertEquals("clamped to the grid, not a smaller default", 4 to 2, pick.w to pick.h)
        val placed = r.placeFromPick(cfgOf(1, 1).let { c -> c.copy(elements = emptyList()) }, "home", pick)
        assertNotNull("add is never refused", placed)
        val c = cfgOf(pick.w, pick.h)
        val t = r.tiles(c).single()
        assertTrue("framed: below the minimum", t.range!!.below)
        assertEquals(5, t.range!!.limitW); assertEquals(2, t.range!!.limitH)
        assertEquals(listOf("elements[0]: size 4×2 is below the provider's minimum 5×2. Shown at 4×2 anyway."), r.warnings(c))
        val b = ElementInfo.sizeBounds(c, "w-s", f)!!
        assertEquals("the stepper's minimum is clamped to the grid", 4, b.minW); assertEquals(4, b.maxW)
        assertEquals(2, b.minH)
    }

    @Test fun aRotationNeverReRunsAddsOrClearsTheCheck() {
        val r = runtime()
        r.setCell(62f, 50f)
        val framed = cfgOf(4, 2)
        assertTrue(r.tiles(framed).single().range!!.below)
        r.setCell(98f, 100f)                                     // portrait cells: 4×2 is now in range, but the check is not re-run
        assertTrue("the frame stays for the same placement", r.tiles(framed).single().range!!.below)
        val ok = cfgOf(3, 1)
        r.setCell(98f, 100f)
        assertNull(r.tiles(ok).single().range)
        r.setCell(62f, 50f)                                      // landscape: 3×1 would now be below the minimum, still no warning
        assertNull("no warning from a cell change alone", r.tiles(ok).single().range)
        assertTrue(r.warnings(ok).isEmpty())
    }

    /**
     * #466 (Archimedes, issue comment 7577194624): the A51 in landscape, 4 × 6 grid, title bar off, rail dock, page slot
     * about 752.8 × 254.9 dp. The pitch fills the page, so a 260 × 48 dp shortcuts provider with no targetCellWidth/Height
     * gets an in-range default of about 2 × 2, with no frame and no status line, and the stepper offers the provider's
     * range capped by the grid.
     */
    @Test fun a51LandscapePageSlotGivesTheShortcutsProviderAnInRange2x2() {
        val pageW = 752.8f
        val pageH = 254.9f
        val pitch = dev.nasawa.configlauncher.ui.HomeGeometry.pitch(pageW, pageH, 4, 6, dev.nasawa.configlauncher.ui.HomeGeometry.WidthClass.Expanded, 2.625f)
        assertEquals("cell width = page width ÷ 4 columns", pageW / 4f, pitch.pitchW, 0.01f)
        assertEquals("cell height = page height ÷ 6 rows", pageH / 6f, pitch.pitchH, 0.01f)

        val provider = AppWidgetProviderInfo().apply {
            provider = ComponentName("com.s", "com.s.Shortcuts260")
            minWidth = (260 * d).toInt(); minHeight = (48 * d).toInt()
            resizeMode = AppWidgetProviderInfo.RESIZE_BOTH
            if (android.os.Build.VERSION.SDK_INT >= 31) { targetCellWidth = 0; targetCellHeight = 0 }
        }
        val r = WidgetRuntime(app, WidgetHost(app), WidgetBindings(tmp.newFolder(), object : WidgetBindings.Host {
            override fun ids() = IntArray(0); override fun delete(appWidgetId: Int) {}
        }), installedProviders = { listOf(provider) }, background = { it.run() }, startConfigure = { _, _, _ -> })
        r.refresh()
        r.setCell(pitch.pitchW, pitch.pitchH)
        val grid46 = Grid(4, 6)
        val pick = r.picks(grid46).single()
        assertEquals("about 2 × 2", 2 to 2, pick.w to pick.h)
        val f = r.facts(provider)
        assertEquals(2, f.minW); assertEquals(2, f.minH)
        val c = (ConfigCodec.decode(
            """{"schemaVersion":1,"grid":{"columns":4,"rows":6},"pages":[{"id":"home","items":[]}],"elements":[${
                WidgetPlacement.element("w-s", "home", 0, 0, pick.w, pick.h, "com.s", "com.s.Shortcuts260")}]}""") as ParseResult.Ok).config
        assertNull("no frame", r.tiles(c).single().range)
        assertTrue("no status line", r.warnings(c).isEmpty())
        val b = ElementInfo.sizeBounds(c, "w-s", f)!!
        assertEquals("stepper width from the provider minimum to the grid", 2, b.minW); assertEquals(4, b.maxW)
        assertEquals("stepper height from the provider minimum to the grid", 2, b.minH); assertEquals(6, b.maxH)
    }
}

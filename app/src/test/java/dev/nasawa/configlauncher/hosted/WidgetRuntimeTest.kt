package dev.nasawa.configlauncher.hosted

import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.config.ConfigCodec
import dev.nasawa.configlauncher.config.ParseResult
import dev.nasawa.configlauncher.hosted.HostedWidgets.State
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** #309 review (blocking): a provider reinstall flips the tile live, and a deleted ID goes back to `Tap to set up`. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class WidgetRuntimeTest {
    @get:Rule val tmp = TemporaryFolder()
    private val app = ApplicationProvider.getApplicationContext<android.app.Application>()

    /** Our host's allocated IDs as Android sees them. */
    private class FakeHost(vararg ids: Int) : WidgetBindings.Host {
        val alive = ids.toMutableSet()
        override fun ids() = alive.toIntArray()
        override fun delete(appWidgetId: Int) { alive -= appWidgetId }
    }

    private val search = AppWidgetProviderInfo().apply { provider = ComponentName("com.android.quicksearchbox", "com.android.quicksearchbox.SearchWidgetProvider") }
    private val cfg = (ConfigCodec.decode("""{"schemaVersion":1,"pages":[{"id":"home","items":[]}],"elements":[{"id":"w-search","type":"appWidget","requires":5,"page":"home","x":0,"y":0,"w":3,"h":1,"content":{"provider":{"package":"com.android.quicksearchbox","class":".SearchWidgetProvider"}}}]}""") as ParseResult.Ok).config

    private var installed = listOf<AppWidgetProviderInfo>()
    private val configures = mutableListOf<Pair<android.app.Activity, Int>>()
    private fun runtime(bindings: WidgetBindings) = WidgetRuntime(app, WidgetHost(app), bindings, installedProviders = { installed },
        background = { it.run() }, startConfigure = { a, id, _ -> configures += a to id })
    private fun WidgetRuntime.state() = tiles(cfg).single().state
    /** What AppWidgetService does once the reinstalled provider is registered (while home listens). */
    private fun providersChanged(h: WidgetHost) =
        AppWidgetHost::class.java.getDeclaredMethod("onProvidersChanged").apply { isAccessible = true }.invoke(h.host)

    @Test fun reinstalledProviderLeavesNotInstalledFromTheHostCallbackAlone() {
        val host = FakeHost(6, 9)                         // 9: another widget on home, so the host list isn't empty
        val b = WidgetBindings(tmp.newFolder(), host).apply {
            put("w-search", WidgetBindings.Binding(6, WidgetBindings.Provider(search.provider.packageName, ".SearchWidgetProvider"), "personal", WidgetBindings.State.BOUND))
            put("w-other", WidgetBindings.Binding(9, WidgetBindings.Provider("com.other", ".W"), "personal", WidgetBindings.State.BOUND))
        }
        installed = listOf(search)
        val r = runtime(b)
        r.refresh()
        assertEquals(State.BOUND, r.state())
        // `pm uninstall -k`: the provider is gone and Android deletes ID 6.
        installed = emptyList(); host.alive -= 6
        r.refresh()
        assertEquals(State.NOT_INSTALLED, r.state())
        assertNull("deleted ID pruned", b.binding("w-search"))
        // `install-existing`: no app-list event reaches us; only AppWidgetHost.onProvidersChanged.
        installed = listOf(search)
        val v = r.version.value
        providersChanged(r.host)
        assertTrue(r.version.value > v)
        assertEquals(State.NEEDS_SETUP, r.state())
        // Recovers: a new bind shows live.
        host.alive += 7
        b.put("w-search", WidgetBindings.Binding(7, WidgetBindings.Provider(search.provider.packageName, ".SearchWidgetProvider"), "personal", WidgetBindings.State.BOUND))
        assertEquals(State.BOUND, r.state())
    }

    private fun searchBound(id: Int) = WidgetBindings.Binding(id, WidgetBindings.Provider(search.provider.packageName, ".SearchWidgetProvider"), "personal", WidgetBindings.State.BOUND)

    // #499 (row 159): the Undo's element is in the shown model before its write restores the binding (750 ms debounce).
    // That gap drew "Tap to set up": a valid binding whose view is about to be created is the loading tile.
    @Test fun aSetAsideValidBindingWithItsElementBackIsTheLoadingTileNotTheSetupPlaceholder() {
        val host = FakeHost(6)
        val b = WidgetBindings(tmp.newFolder(), host).apply { put("w-search", searchBound(6)); hold("w-search") }
        b.settle(ConfigCodec.decode("""{"schemaVersion":1,"pages":[{"id":"home","items":[]}]}""").let { (it as ParseResult.Ok).config })
        assertTrue(b.isAside("w-search")); assertNull(b.binding("w-search"))
        installed = listOf(search)
        val r = runtime(b)
        r.refresh()
        val t = r.tiles(cfg).single()
        assertEquals(State.BOUND, t.state)
        assertEquals(6, t.appWidgetId)
        assertNull("no reason line: the host view is created, blank until the provider answers", dev.nasawa.configlauncher.ui.reasonRes(t))
        assertEquals(mapOf("w-search" to "bound"), r.states(cfg))
        assertTrue(r.warnings(cfg).isEmpty())
    }

    @Test fun aDeadSetAsideIdStillShowsTheSetupPlaceholderOnceTheHostReportsItDead() {
        val host = FakeHost(6)
        val b = WidgetBindings(tmp.newFolder(), host).apply { put("w-search", searchBound(6)); hold("w-search") }
        b.settle(ConfigCodec.decode("""{"schemaVersion":1,"pages":[{"id":"home","items":[]}]}""").let { (it as ParseResult.Ok).config })
        installed = listOf(search)
        val r = runtime(b)
        r.refresh()
        assertEquals(State.BOUND, r.state())
        host.alive -= 6                                   // AppWidgetManager has no info for it: the grid cannot make a view
        r.viewMissing("w-search", 6)
        assertEquals(State.NEEDS_SETUP, r.state())
        assertEquals("not 'Can't show this widget'", mapOf("w-search" to "needsSetup"), r.states(cfg))
        // A live id whose view is only slow is not forgotten by a view check.
        host.alive += 7
        b.put("w-search", searchBound(7))
        assertEquals(State.BOUND, r.state())
    }

    @Test fun noBindingAtAllIsStillTheSetupPlaceholder() {
        val b = WidgetBindings(tmp.newFolder(), FakeHost())
        installed = listOf(search)
        val r = runtime(b)
        r.refresh()
        assertEquals(State.NEEDS_SETUP, r.state())
    }

    /**
     * #499 end to end on the real engine: the Undo edit shows the element at once and its write (and the binding's restore)
     * waits out the debounce. In that gap the tile is the loading tile; after the write it is the same live binding.
     */
    @Test fun undoGapOnTheRealEngineDrawsTheLoadingTileThenTheRestoredBinding() = kotlinx.coroutines.runBlocking {
        val src = dev.nasawa.configlauncher.store.LocalFileSource(tmp.newFolder())
        src.file.writeText("""{"schemaVersion":1,"pages":[{"id":"home","items":[]}],"elements":[{"id":"w-search","type":"appWidget","requires":5,"page":"home","x":0,"y":0,"w":3,"h":1,"content":{"provider":{"package":"com.android.quicksearchbox","class":".SearchWidgetProvider"}}}]}""")
        val host = FakeHost(6)
        val b = WidgetBindings(tmp.newFolder(), host).apply { put("w-search", searchBound(6)) }
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)
        try {
            val e = dev.nasawa.configlauncher.store.ConfigEngine(src, dev.nasawa.configlauncher.store.LastGoodStore(tmp.newFolder()), 0,
                scope = scope, debounceMs = 600_000, bindings = b)
            e.poll(force = true)
            installed = listOf(search)
            val r = runtime(b)
            r.refresh()
            val hold = object : dev.nasawa.configlauncher.ui.ElementUndo.Hold {
                override fun hold(id: String) = b.hold(id); override fun restore(id: String) = b.restore(id)
                override fun release(id: String) = b.release(id); override fun setAside(id: String) = b.setAside(id)
            }
            val undo = dev.nasawa.configlauncher.ui.ElementUndo({ e.state.value.config }, { e.edit(it) }, listOf(hold)) { ed, ok, un -> e.editKept(ed, un, ok) }
            val removed = undo.remove("w-search")!!
            e.flush()
            assertTrue(b.isAside("w-search"))
            val job = scope.async { undo.undo(removed) }
            var n = 0
            while (e.state.value.config.elements.orEmpty().isEmpty() && n++ < 2000) Thread.sleep(5)
            // The gap: the element is shown, its write has not run, so the binding is not restored yet.
            assertEquals(1, e.state.value.config.elements.orEmpty().size)
            assertNull(b.binding("w-search"))
            val gap = r.tiles(e.state.value.config).single()
            assertEquals(State.BOUND, gap.state); assertEquals(6, gap.appWidgetId)
            assertNull(dev.nasawa.configlauncher.ui.reasonRes(gap))
            assertFalse("the silent bind must not take a new id for it", b.all().isNotEmpty())
            e.flush()
            assertEquals(dev.nasawa.configlauncher.ui.ElementUndo.Undone.Same, job.await())
            assertEquals(searchBound(6), b.binding("w-search"))
            val after = r.tiles(e.state.value.config).single()
            assertEquals(State.BOUND, after.state); assertEquals(6, after.appWidgetId)
            b.release("w-search")
            assertTrue("a restored widget is never freed", 6 in host.alive)
        } finally { scope.cancel() }
    }

    @Test fun staleIdShowsNeedsSetupNotCantShowAndRecovers() {
        val host = FakeHost(6)
        val b = WidgetBindings(tmp.newFolder(), host).apply { put("w-search", WidgetBindings.Binding(6, WidgetBindings.Provider(search.provider.packageName, ".SearchWidgetProvider"), "personal", WidgetBindings.State.BOUND)) }
        installed = listOf(search)
        val r = runtime(b)
        r.refresh()
        // The grid can't make a view: Android has no widget for ID 6 (getAppWidgetInfo is null) → setup, not failed.
        r.viewMissing("w-search", 6)
        assertEquals(State.NEEDS_SETUP, r.state())
        assertNull(b.binding("w-search"))
        assertFalse("its ID is freed", 6 in host.alive)
        // A real failure on a later binding is `failed`; a new binding for the element isn't.
        host.alive += 7
        b.put("w-search", WidgetBindings.Binding(7, WidgetBindings.Provider(search.provider.packageName, ".SearchWidgetProvider"), "personal", WidgetBindings.State.BOUND))
        r.markFailed("w-search", 7)
        assertEquals(State.FAILED, r.state())
        host.alive += 8
        b.put("w-search", WidgetBindings.Binding(8, WidgetBindings.Provider(search.provider.packageName, ".SearchWidgetProvider"), "personal", WidgetBindings.State.BOUND))
        assertEquals("the failure was ID 7's", State.BOUND, r.state())
    }

    // #309 review nit 5: a binding stored as `failed` recovers through Retry (→ `Tap to set up`).
    @Test fun retryRecoversAStoredFailedBinding() {
        val host = FakeHost(6)
        val b = WidgetBindings(tmp.newFolder(), host).apply { put("w-search", WidgetBindings.Binding(6, WidgetBindings.Provider(search.provider.packageName, ".SearchWidgetProvider"), "personal", WidgetBindings.State.FAILED)) }
        installed = listOf(search)
        val r = runtime(b)
        r.refresh()
        assertEquals(State.FAILED, r.state())
        r.retry("w-search")
        assertEquals(State.NEEDS_SETUP, r.state())
        assertTrue(host.alive.isEmpty())
    }

    // #310 review (blocking): the bind result arrives before onResume (MainActivity.onPause cleared `activity`), and
    // the configure screen must still start, from the activity that received the result.
    @Test fun configureStartsFromTheResultActivityWhileDetached() {
        val gallery = AppWidgetProviderInfo().apply {
            provider = ComponentName("com.android.gallery3d", "com.android.gallery3d.gadget.PhotoAppWidgetProvider")
            configure = ComponentName("com.android.gallery3d", "com.android.gallery3d.gadget.WidgetConfigure")
            widgetFeatures = AppWidgetProviderInfo.WIDGET_FEATURE_RECONFIGURABLE
            // `profile` reads providerInfo's uid; Robolectric leaves it unset.
            org.robolectric.util.ReflectionHelpers.setField(this, "providerInfo", android.content.pm.ActivityInfo().apply {
                packageName = "com.android.gallery3d"; applicationInfo = android.content.pm.ApplicationInfo().apply { uid = android.os.Process.myUid() }
            })
        }
        installed = listOf(gallery)
        org.robolectric.Shadows.shadowOf(android.appwidget.AppWidgetManager.getInstance(app)).setAllowedToBindAppWidgets(false)
        val host = FakeHost()
        val r = runtime(WidgetBindings(tmp.newFolder(), host))
        r.refresh()
        dev.nasawa.configlauncher.settings.Prefs(app).widgetExplained = setOf(gallery.provider.packageName)
        val activity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        r.activity = activity; r.flow.resumed = true
        assertNotNull("target", r.info(gallery.provider.packageName, ".gadget.PhotoAppWidgetProvider"))
        val tapped = r.flow.tap("w-g", gallery.provider.packageName, ".gadget.PhotoAppWidgetProvider")
        assertTrue("tap: pending=${r.flow.pending.value} hint=${r.flow.hint("w-g")} bound=${r.bindings!!.all()}", tapped)
        val id = r.flow.pending.value!!.appWidgetId
        assertEquals(BindFlow.Step.BIND, r.flow.pending.value!!.step)
        // The bind dialog covers home: onPause.
        r.flow.resumed = false; r.activity = null
        // Allow (CREATE) without "Always": the result is delivered before onResume.
        r.onActivityResult(activity, WidgetRuntime.REQ_BIND, android.app.Activity.RESULT_OK)
        assertEquals(listOf(activity to id), configures)
        assertEquals(BindFlow.Step.CONFIGURE, r.flow.pending.value!!.step)
        assertNull("not Tap to finish setup", r.flow.hint("w-g"))
        r.onActivityResult(activity, WidgetRuntime.REQ_CONFIGURE, android.app.Activity.RESULT_OK)
        assertEquals(id, r.bindings!!.binding("w-g")!!.appWidgetId)
        // #310 review (Grace, surviving mutant): the result activity is only lent for the result. Afterwards nothing
        // starts from it: with no attached activity, Reconfigure can't launch (no stale reference kept).
        r.flow.resumed = true
        assertFalse(r.flow.reconfigure("w-g"))
        assertEquals(1, configures.size)
        r.activity = activity
        assertTrue(r.flow.reconfigure("w-g"))
        assertEquals(activity to id, configures.last())
    }

    // #310 review (e): the debug provider file is written only once the grid has a cell size, so sizes aren't null.
    @Test fun debugProvidersWaitForTheCellSize() {
        installed = listOf(AppWidgetProviderInfo().apply { provider = search.provider; minWidth = 200; minHeight = 40 })
        val r = runtime(WidgetBindings(tmp.newFolder(), FakeHost()))
        r.refresh()
        assertNull(r.debugProviders())
        r.setCell(80f, 100f)
        val p = kotlinx.serialization.json.Json.parseToJsonElement(String(r.debugProviders()!!)).let { it as kotlinx.serialization.json.JsonObject }["providers"]!!
            .let { (it as kotlinx.serialization.json.JsonArray).single() as kotlinx.serialization.json.JsonObject }
        assertNotEquals(kotlinx.serialization.json.JsonNull, p["minW"])
        assertNotEquals(kotlinx.serialization.json.JsonNull, p["minH"])
    }

    // Grace's #309 repro with a single widget: the host list goes empty, so (a) skips the prune, and the grid's
    // view check still sends the stale ID to `Tap to set up` after the reinstall.
    @Test fun onlyWidgetsDeletedIdStillRecoversThroughTheViewCheck() {
        val host = FakeHost(6)
        val b = WidgetBindings(tmp.newFolder(), host).apply { put("w-search", WidgetBindings.Binding(6, WidgetBindings.Provider(search.provider.packageName, ".SearchWidgetProvider"), "personal", WidgetBindings.State.BOUND)) }
        installed = listOf(search)
        val r = runtime(b)
        r.refresh()
        installed = emptyList(); host.alive -= 6
        r.refresh()
        assertEquals(State.NOT_INSTALLED, r.state())
        installed = listOf(search)
        providersChanged(r.host)
        r.viewMissing("w-search", 6)                     // what HostedWidgetCell does when the view can't be made
        assertEquals(State.NEEDS_SETUP, r.state())
    }

    // #444 (Claw's recheck 4): a shortcuts widget with a 3×2 target but a maximum one row tall is listed, placed and
    // written to apps.json at 3×1, and a widget placed at that size is not flagged.
    @Test fun pickerAndAppsJsonHoldTheDefaultSizeToTheProvidersMaximum() {
        val d = app.resources.displayMetrics.density
        installed = listOf(AppWidgetProviderInfo().apply {
            provider = ComponentName("com.c", "com.c.Shortcuts"); minWidth = (40 * d).toInt(); minHeight = (40 * d).toInt()
            resizeMode = AppWidgetProviderInfo.RESIZE_BOTH; targetCellWidth = 3; targetCellHeight = 2
            maxResizeWidth = (480 * d).toInt(); maxResizeHeight = (100 * d).toInt()
        })
        val r = runtime(WidgetBindings(tmp.newFolder(), FakeHost()))
        r.refresh(); r.setCell(80f, 100f)
        val grid = dev.nasawa.configlauncher.model.Grid(4, 5)
        val pick = r.picks(grid).single()
        assertEquals("3x1", "${pick.w}x${pick.h}")
        assertEquals("""{"w":3,"h":1}""", r.appsEntries(grid)!!.single()["size"].toString())
        val placed = dev.nasawa.configlauncher.hosted.WidgetPlacement.element("w-c", "home", 0, 0, pick.w, pick.h, "com.c", "com.c.Shortcuts")
        val c = (dev.nasawa.configlauncher.config.ConfigCodec.decode("""{"schemaVersion":1,"grid":{"columns":4,"rows":5},"pages":[{"id":"home","items":[]}],"elements":[$placed]}""")
            as dev.nasawa.configlauncher.config.ParseResult.Ok).config
        assertNull("no size cue on a freshly placed widget", r.tiles(c).single().range)
    }

    /**
     * #444 (Grace's reproduction): no targetCell*, min 200×90 dp, max 500×170 dp, picked at 80×80 cells (3×2, in
     * range of a 6×2 max) and later checked at 80×100 (max 6×1). The placement stays 3×2 and status does not warn.
     */
    @Test fun aCellSizeChangeAfterPickLeavesThePlacementAndDoesNotWarn() {
        val d = app.resources.displayMetrics.density
        installed = listOf(AppWidgetProviderInfo().apply {
            provider = ComponentName("com.c", "com.c.Clock"); minWidth = (200 * d).toInt(); minHeight = (90 * d).toInt()
            resizeMode = AppWidgetProviderInfo.RESIZE_BOTH
            maxResizeWidth = (500 * d).toInt(); maxResizeHeight = (170 * d).toInt()
        })
        val r = runtime(WidgetBindings(tmp.newFolder(), FakeHost()))
        r.refresh(); r.setCell(80f, 80f)
        val grid = dev.nasawa.configlauncher.model.Grid(5, 6)
        val pick = r.picks(grid).single()
        assertEquals("3x2", "${pick.w}x${pick.h}")
        val placed = WidgetPlacement.element("w-c", "home", 0, 0, pick.w, pick.h, "com.c", "com.c.Clock")
        val c = (ConfigCodec.decode("""{"schemaVersion":1,"grid":{"columns":5,"rows":6},"pages":[{"id":"home","items":[]}],"elements":[$placed]}""")
            as ParseResult.Ok).config
        assertNull("in range at the pick cell size", r.tiles(c).single().range)
        assertEquals(3, r.tiles(c).single().placement.w)
        assertEquals(2, r.tiles(c).single().placement.h)
        r.setCell(80f, 100f)
        val t = r.tiles(c).single()
        assertEquals("placement is never rewritten", 3, t.placement.w)
        assertEquals(2, t.placement.h)
        assertNull("no §16.5 warning just because the cell size changed", t.range)
        assertTrue(r.warnings(c).isEmpty())
        // The live facts at the new cell would have flagged it; we must not use that for status.
        val later = HostedWidgets.facts(null, HostedWidgets.ProviderSize(true, true, 200f, 90f, 0f, 0f, 500f, 170f), 80f, 100f)
        assertEquals(6, later.maxW); assertEquals(1, later.maxH)
        assertNotNull(HostedWidgets.range(3, 2, later))
    }

    /**
     * #444 S2 (Grace): same A as [aCellSizeChangeAfterPickLeavesThePlacementAndDoesNotWarn], plus unrelated B at 1×1.
     * After the cells change to 80×100, A still has no warning; resizing B to 2×1 must not recompute A at the new cells.
     */
    @Test fun aSecondWidgetChangeAfterACellSizeChangeDoesNotReWarnTheFirst() {
        val d = app.resources.displayMetrics.density
        installed = listOf(
            AppWidgetProviderInfo().apply {
                provider = ComponentName("com.c", "com.c.Clock"); minWidth = (200 * d).toInt(); minHeight = (90 * d).toInt()
                resizeMode = AppWidgetProviderInfo.RESIZE_BOTH
                maxResizeWidth = (500 * d).toInt(); maxResizeHeight = (170 * d).toInt()
            },
            AppWidgetProviderInfo().apply {
                provider = ComponentName("com.b", "com.b.Bar"); minWidth = (40 * d).toInt(); minHeight = (40 * d).toInt()
                resizeMode = AppWidgetProviderInfo.RESIZE_BOTH
            },
        )
        val r = runtime(WidgetBindings(tmp.newFolder(), FakeHost()))
        r.refresh(); r.setCell(80f, 80f)
        val grid = dev.nasawa.configlauncher.model.Grid(5, 6)
        val pickA = r.picks(grid).single { it.pkg == "com.c" }
        assertEquals("3x2", "${pickA.w}x${pickA.h}")
        val a = WidgetPlacement.element("w-a", "home", 0, 0, pickA.w, pickA.h, "com.c", "com.c.Clock")
        fun cfg(bw: Int, bh: Int) = (ConfigCodec.decode(
            """{"schemaVersion":1,"grid":{"columns":5,"rows":6},"pages":[{"id":"home","items":[]}],"elements":[$a,${WidgetPlacement.element("w-b", "home", 0, 3, bw, bh, "com.b", "com.b.Bar")}]}"""
        ) as ParseResult.Ok).config
        val c = cfg(1, 1)
        assertNull("in range at the pick cell size", r.tiles(c).single { it.id == "w-a" }.range)
        r.setCell(80f, 100f)
        assertNull("no warning after the cell-size change", r.tiles(c).single { it.id == "w-a" }.range)
        val after = r.tiles(cfg(2, 1))
        assertNull("resizing an unrelated widget does not re-flag A at the new cell size", after.single { it.id == "w-a" }.range)
        assertTrue("no §16.5 sentence for A", r.warnings(cfg(2, 1)).none { "3×2" in it })
        val later = HostedWidgets.facts(null, HostedWidgets.ProviderSize(true, true, 200f, 90f, 0f, 0f, 500f, 170f), 80f, 100f)
        assertEquals(6, later.maxW); assertEquals(1, later.maxH)
        assertNotNull(HostedWidgets.range(3, 2, later))
    }

    /**
     * #444 nit: a check with no provider facts must not cache `range = null`, or a later-installed provider's
     * oversize placement stays unflagged until the size changes.
     */
    @Test fun aRangeComputedWithNoFactsIsNotCachedSoALaterInstallCanFlagOversize() {
        val d = app.resources.displayMetrics.density
        installed = emptyList()
        val r = runtime(WidgetBindings(tmp.newFolder(), FakeHost()))
        r.refresh(); r.setCell(80f, 100f)
        val placed = WidgetPlacement.element("w-c", "home", 0, 0, 4, 3, "com.c", "com.c.Clock")
        val c = (ConfigCodec.decode("""{"schemaVersion":1,"grid":{"columns":5,"rows":6},"pages":[{"id":"home","items":[]}],"elements":[$placed]}""")
            as ParseResult.Ok).config
        assertEquals(State.NOT_INSTALLED, r.tiles(c).single().state)
        assertNull("no facts: no range cue", r.tiles(c).single().range)
        installed = listOf(AppWidgetProviderInfo().apply {
            provider = ComponentName("com.c", "com.c.Clock"); minWidth = (200 * d).toInt(); minHeight = (90 * d).toInt()
            resizeMode = AppWidgetProviderInfo.RESIZE_BOTH
            maxResizeWidth = (500 * d).toInt(); maxResizeHeight = (170 * d).toInt()
        })
        r.refresh()
        val t = r.tiles(c).single()
        assertNotNull("once facts exist, 4×3 is above the 6×1 maximum", t.range)
        assertFalse(t.range!!.below)
        assertEquals(6, t.range!!.limitW)
        assertEquals(1, t.range!!.limitH)
        val w = r.warnings(c).single()
        assertTrue(w, "above the provider's maximum 6×1" in w && "Shown at 4×3 anyway" in w)
    }

    /** The Grace #444 probe provider: no targetCell*, min 200×90 dp, max 500×170 dp (6×2 at 80×80, 6×1 at 80×100). */
    private fun clockProvider(): AppWidgetProviderInfo {
        val d = app.resources.displayMetrics.density
        return AppWidgetProviderInfo().apply {
            provider = ComponentName("com.c", "com.c.Clock"); minWidth = (200 * d).toInt(); minHeight = (90 * d).toInt()
            resizeMode = AppWidgetProviderInfo.RESIZE_BOTH
            maxResizeWidth = (500 * d).toInt(); maxResizeHeight = (170 * d).toInt()
        }
    }

    private fun cfgOf(vararg elements: kotlinx.serialization.json.JsonObject) = (ConfigCodec.decode(
        """{"schemaVersion":1,"grid":{"columns":5,"rows":6},"pages":[{"id":"home","items":[]},{"id":"two","items":[]}],"elements":[${elements.joinToString(",")}]}"""
    ) as ParseResult.Ok).config

    @Test fun changingTheSameWidgetsSizeUpdatesTheCue() {
        installed = listOf(clockProvider())
        val r = runtime(WidgetBindings(tmp.newFolder(), FakeHost()))
        r.refresh(); r.setCell(80f, 80f)
        val c32 = cfgOf(WidgetPlacement.element("w-a", "home", 0, 0, 3, 2, "com.c", "com.c.Clock"))
        assertNull("3×2 is in range at 80×80", r.tiles(c32).single().range)
        r.setCell(80f, 100f)
        assertNull("cell-size change alone does not warn", r.tiles(c32).single().range)
        val c43 = cfgOf(WidgetPlacement.element("w-a", "home", 0, 0, 4, 3, "com.c", "com.c.Clock"))
        val over = r.tiles(c43).single()
        assertNotNull("4×3 at 80×100 is above the 6×1 maximum", over.range)
        assertFalse(over.range!!.below)
        assertEquals(6, over.range!!.limitW); assertEquals(1, over.range!!.limitH)
        val c31 = cfgOf(WidgetPlacement.element("w-a", "home", 0, 0, 3, 1, "com.c", "com.c.Clock"))
        assertNull("shrinking to 3×1 clears the cue", r.tiles(c31).single().range)
        assertTrue(r.warnings(c31).isEmpty())
    }

    @Test fun aRemovedIdIsNotReusedFromTheCache() {
        installed = listOf(clockProvider())
        val r = runtime(WidgetBindings(tmp.newFolder(), FakeHost()))
        r.refresh(); r.setCell(80f, 80f)
        val a = WidgetPlacement.element("w-a", "home", 0, 0, 3, 2, "com.c", "com.c.Clock")
        val c = cfgOf(a)
        assertNull(r.tiles(c).single().range)
        r.setCell(80f, 100f)
        assertNull("still cached in-range after the cell-size change", r.tiles(c).single().range)
        val empty = cfgOf()
        assertTrue(r.tiles(empty).isEmpty())
        val again = cfgOf(a)
        val t = r.tiles(again).single()
        assertNotNull("re-adding the same id at 3×2 is checked at the current 6×1 maximum, not reused from the cache", t.range)
        assertFalse(t.range!!.below)
        assertEquals(6, t.range!!.limitW); assertEquals(1, t.range!!.limitH)
    }

    @Test fun aPageFilteredTilesCallDoesNotDropAnotherPagesCache() {
        installed = listOf(clockProvider())
        val r = runtime(WidgetBindings(tmp.newFolder(), FakeHost()))
        r.refresh(); r.setCell(80f, 80f)
        val c = cfgOf(
            WidgetPlacement.element("w-a", "home", 0, 0, 3, 2, "com.c", "com.c.Clock"),
            WidgetPlacement.element("w-b", "two", 0, 0, 3, 2, "com.c", "com.c.Clock"),
        )
        assertTrue(r.tiles(c).all { it.range == null })
        r.setCell(80f, 100f)
        assertTrue("both stay unflagged after the cell-size change", r.tiles(c).all { it.range == null })
        assertEquals(listOf("w-a"), r.tiles(c, "home").map { it.id })
        assertNull("a page-filtered read must not evict the other page's cache", r.tiles(c).single { it.id == "w-b" }.range)
        assertTrue(r.warnings(c).isEmpty())
    }

    // #302: apps.json widgets[] sizes are exactly what the picker places on the same grid; nothing before a cell size.
    @Test fun appsJsonWidgetsMatchThePicker() {
        val d = app.resources.displayMetrics.density
        installed = listOf(
            AppWidgetProviderInfo().apply { provider = ComponentName("com.a", "com.a.Big"); minWidth = (170 * d).toInt(); minHeight = (110 * d).toInt()
                resizeMode = AppWidgetProviderInfo.RESIZE_BOTH; minResizeWidth = (80 * d).toInt(); minResizeHeight = (50 * d).toInt() },
            AppWidgetProviderInfo().apply { provider = ComponentName("com.b", "com.b.Bar"); minWidth = (300 * d).toInt(); minHeight = (40 * d).toInt()
                targetCellWidth = 4; targetCellHeight = 1; configure = ComponentName("com.b", "com.b.Cfg") },
        )
        val r = runtime(WidgetBindings(tmp.newFolder(), FakeHost()))
        r.refresh()
        val grid = dev.nasawa.configlauncher.model.Grid(4, 5)
        assertNull(r.appsEntries(grid))
        // #313 review nit 3: no size chip before the cell size is known (apps.json leaves sizes out too).
        assertTrue(r.picks(grid).isNotEmpty())
        assertTrue(r.picks(grid).none { it.sized })
        r.setCell(80f, 100f)
        val entries = r.appsEntries(grid)!!
        val picks = r.picks(grid).associateBy { it.cls }
        assertTrue(picks.values.all { it.sized })
        for (e in entries) {
            val size = e["size"] as kotlinx.serialization.json.JsonObject
            val p = picks[(e["class"] as kotlinx.serialization.json.JsonPrimitive).content]!!
            assertEquals("${p.w}x${p.h}", "${size["w"]}x${size["h"]}")
        }
        val big = entries.first { it["class"].toString().contains("Big") }
        assertEquals("""{"w":3,"h":2}""", big["size"].toString())
        assertEquals("""{"w":1,"h":1}""", big["minSize"].toString())
        assertEquals("\"both\"", big["resize"].toString())
        assertEquals("\"personal\"", big["profile"].toString())
        assertEquals("\"none\"", big["configure"].toString())
        val bar = entries.first { it["class"].toString().contains("Bar") }
        assertEquals("""{"w":4,"h":1}""", bar["size"].toString())
        assertEquals("\"none\"", bar["resize"].toString())
        assertEquals("\"required\"", bar["configure"].toString())
        assertEquals(listOf("package", "class", "label", "profile", "size", "minSize", "maxSize", "resize", "configure"), big.keys.toList())
    }

    /**
     * #454 (Claw's recheck, A51): a picker opened with the keyboard up measured shorter cells, so a 6×2-max widget came
     * out taller than its maximum. The pick is always clamped into the provider's range at tap time, whatever cell
     * size the list was built at.
     */
    @Test fun aPickBuiltAtShrunkCellsIsClampedIntoTheProvidersRange() {
        val d = app.resources.displayMetrics.density
        installed = listOf(AppWidgetProviderInfo().apply {
            provider = ComponentName("com.c", "com.c.Clock"); minWidth = (200 * d).toInt(); minHeight = (90 * d).toInt()
            resizeMode = AppWidgetProviderInfo.RESIZE_BOTH; targetCellWidth = 3; targetCellHeight = 4
            maxResizeWidth = (500 * d).toInt(); maxResizeHeight = (170 * d).toInt()
        })
        val r = runtime(WidgetBindings(tmp.newFolder(), FakeHost()))
        r.refresh(); r.setCell(80f, 100f)                // max 6×1 here
        val grid = dev.nasawa.configlauncher.model.Grid(5, 6)
        val stale = r.picks(grid).single().copy(w = 3, h = 4)   // a pick listed while the cells were shorter
        assertEquals("3x1", r.pickCells(stale).let { "${it.first}x${it.second}" })
        val cfg = (ConfigCodec.decode("""{"schemaVersion":1,"grid":{"columns":5,"rows":6},"pages":[{"id":"home","items":[]}],"elements":[]}""") as ParseResult.Ok).config
        val edit = r.placeFromPick(cfg, "home", stale)!!
        assertEquals("the picker's onPick (placeFromPick) clamps too, not the stale 3×4", 3, (edit.element["w"] as kotlinx.serialization.json.JsonPrimitive).content.toInt())
        assertEquals(1, (edit.element["h"] as kotlinx.serialization.json.JsonPrimitive).content.toInt())
    }

    @Test fun clampToRangeOnlyLowersAndTheMinimumWinsAConflict() {
        fun f(minW: Int?, minH: Int?, maxW: Int?, maxH: Int?) = HostedWidgets.Facts(null, minW, minH, maxW, maxH)
        assertEquals(3 to 1, WidgetPlacement.clampToRange(3, 4, f(1, 1, 6, 1)))
        assertEquals("a size already in range is left alone", 2 to 2, WidgetPlacement.clampToRange(2, 2, f(1, 1, 6, 3)))
        assertEquals("never raised to the minimum here", 1 to 1, WidgetPlacement.clampToRange(1, 1, f(2, 2, 6, 6)))
        assertEquals("min wins over a smaller max (#444)", 3 to 2, WidgetPlacement.clampToRange(5, 5, f(3, 2, 2, 1)))
        assertEquals("no max, no clamp", 9 to 9, WidgetPlacement.clampToRange(9, 9, f(1, 1, null, null)))
    }
    /** #506 (Grace #508 N7): WidgetRuntime.silentBind itself forgets ids that left the file, so a same-id re-add is tried again. */
    @Test fun silentBindForgetsAWidgetThatLeftTheFileSoItsSameIdReAddIsTriedAgain() {
        val b = WidgetBindings(tmp.newFolder(), FakeHost())
        installed = listOf(search)
        val r = runtime(b)
        r.refresh()
        r.flow.resumed = true
        val t = r.target(search)
        r.silentBind(cfg)
        assertFalse("the first silent attempt is remembered", r.flow.silentPending("w-search", t))
        // Removed and gone from the file; the next silent pass sees it missing.
        b.hold("w-search"); b.release("w-search")
        val empty = (ConfigCodec.decode("""{"schemaVersion":1,"pages":[{"id":"home","items":[]}]}""") as ParseResult.Ok).config
        r.silentBind(empty)
        // Re-added with the same id while home stays resumed.
        assertTrue("a same-id re-add is tried like a new id", r.flow.silentPending("w-search", t))
    }
}

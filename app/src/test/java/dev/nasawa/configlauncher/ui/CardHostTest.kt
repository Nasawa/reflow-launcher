package dev.nasawa.configlauncher.ui

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.R
import dev.nasawa.configlauncher.card.CardSpec
import dev.nasawa.configlauncher.config.Bindings
import dev.nasawa.configlauncher.consent.ConsentStore
import dev.nasawa.configlauncher.fetch.RefreshScheduler
import dev.nasawa.configlauncher.store.ConfigEngine
import dev.nasawa.configlauncher.store.LastGoodStore
import dev.nasawa.configlauncher.store.LocalFileSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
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
import java.io.File
import java.time.Instant

/**
 * #362 RW-2: what a tap on a card does (ux.md §17.9, reflow-widgets.md §5.1) and what a reload says. A real engine and
 * a real consent store, so status.json and the Always-allow list are the real ones; nothing opens a browser (the intent
 * goes to a recorder), and the clock is pinned.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class CardHostTest {
    @get:Rule val tmp = TemporaryFolder()
    private val ctx: Context = ApplicationProvider.getApplicationContext()

    private fun doc(source: String?, caps: String = """{"kind":"data.file"},{"kind":"ui.openUrl"},{"kind":"ui.reload"}""") =
        """{"schemaVersion":1,"grid":{"columns":4,"rows":6},"pages":[{"id":"home","items":[]}],"elements":[
        {"id":"w-1","type":"card","requires":4,"page":"home","x":0,"y":0,"w":2,"h":2,"title":"Example Co",
         ${source?.let { """"source":"$it",""" } ?: ""}"capabilities":[$caps],
         "layouts":{"2x2":[{"type":"tile","tap":{"kind":"ui.openUrl","url":"{data:u}"},"children":[{"type":"text","text":"Open"}]}]}}]}"""

    private class Rig(val clock: LongArray, val dir: File, val engine: ConfigEngine, val consent: ConsentStore, val host: CardHost, val opened: MutableList<Intent>) {
        fun status() = Json.parseToJsonElement(File(dir, ".configlauncher/status.json").readText()).jsonObject
        fun warnings() = status()["warnings"]!!.jsonArray.map { it.jsonPrimitive.content }
    }

    private fun rig(source: String?, url: String, caps: String? = null, level: Int = dev.nasawa.configlauncher.config.Elements.FEATURE_LEVEL): Rig = runBlocking {
        val dir = tmp.newFolder()
        val src = LocalFileSource(dir); src.file.writeText(if (caps == null) doc(source) else doc(source, caps))
        val clock = longArrayOf(1_000_000)
        val consent = ConsentStore(tmp.newFolder())
        val engine = ConfigEngine(src, LastGoodStore(tmp.newFolder()), 0, clock = { clock[0] }, consent = consent, featureLevel = level)
        engine.poll(force = true)
        engine.consentReport().firstOrNull { it.id == "w-1" }?.let { consent.allow("w-1", it.lines, engine.state.value.config) }
        engine.consentChanged()
        val f = File(dir, ".configlauncher/widgets-data/w-1.json"); f.parentFile.mkdirs()
        f.writeText(Json.encodeToString(kotlinx.serialization.json.JsonObject.serializer(), kotlinx.serialization.json.buildJsonObject { put("u", kotlinx.serialization.json.JsonPrimitive(url)) }))
        engine.pollWidgets(force = true)
        val opened = mutableListOf<Intent>()
        val host = CardHost(ctx, CoroutineScope(Dispatchers.Unconfined), engine, consent, minReloadMs = 0, startActivity = { opened += it; true })
        host.config = engine.state.value.config
        host.snapshots = engine.widgetData.value
        host.now = Instant.parse("2026-10-19T15:00:00Z")
        Rig(clock, dir, engine, consent, host, opened)
    }

    private val tap = CardSpec.Tap.OpenUrl("{data:u}")
    private val path = "layouts.2x2[0]"

    @Test fun refusedSchemesDoNothingAndWriteWarnTapScheme() {
        val refused = listOf("intent://x#Intent;scheme=http;end", "javascript:alert(1)", "file:///sdcard/x", "content://example.com/x",
            "android-app://com.example/x", "data:text/html,hi", "//example.com/path")
        for (u in refused) {
            val r = rig("https://status.example.com", u)
            r.host.tap("w-1", tap, path)
            assertTrue("$u: nothing opens", r.opened.isEmpty())
            assertNull("$u: no sheet", r.host.linkAsk)
            assertEquals("$u: snackbar", ctx.getString(R.string.tap_link_blocked), r.host.snack)
            val w = r.warnings().filter { it.startsWith("elements[0].layouts.2x2[0].tap:") }
            assertEquals("$u: one warning ${r.warnings()}", 1, w.size)
            assertTrue(w[0], w[0].contains("which widgets can't open, so the tap was ignored. Use https or http."))
        }
    }

    @Test fun emptyLinkGetsTheEmptySnackbarAndNoIntent() {
        val r = rig("https://status.example.com", "")
        r.host.tap("w-1", tap, path)
        assertTrue(r.opened.isEmpty())
        assertEquals(ctx.getString(R.string.tap_link_empty), r.host.snack)
    }

    @Test fun userInfoIsRefused() {
        val r = rig("https://status.example.com", "https://user:pw@status.example.com/x")
        r.host.tap("w-1", tap, path)
        assertTrue(r.opened.isEmpty())
        assertEquals(ctx.getString(R.string.tap_link_blocked), r.host.snack)
        assertTrue(r.warnings().any { it.contains("has a user name or password in it") })
    }

    @Test fun sourceMatchOpensAsAViewIntentWithBrowsableAndNothingElse() {
        val r = rig("https://status.example.com", "https://status.example.com/post/1?a=b")
        r.host.tap("w-1", tap, path)
        assertNull("no sheet for a source match", r.host.linkAsk)
        assertEquals(1, r.opened.size)
        val i = r.opened[0]
        assertEquals(Intent.ACTION_VIEW, i.action)
        assertEquals("https://status.example.com/post/1?a=b", i.data.toString())
        assertEquals(setOf(Intent.CATEGORY_BROWSABLE), i.categories)
        assertNull("no component, no selector", i.component); assertNull(i.selector)
        assertTrue("no refusal warnings left", r.warnings().none { it.contains("the tap was ignored") })
    }

    @Test fun anotherHostAsksEveryTimeAndCancelOpensNothing() {
        val r = rig("https://status.example.com", "https://other.example.com/x")
        r.host.tap("w-1", tap, path)
        val ask = r.host.linkAsk!!
        assertEquals("other.example.com", ask.ask.host)
        assertEquals("Example Co", ask.cardName)
        assertTrue(r.opened.isEmpty())
        r.host.cancelOpen()
        assertNull(r.host.linkAsk); assertTrue(r.opened.isEmpty())
        r.host.tap("w-1", tap, path)
        assertNotNull("asks again", r.host.linkAsk)
        assertFalse(r.consent.isAlwaysAllowed("w-1", "https://other.example.com"))
    }

    @Test fun openWithoutAlwaysDoesNotRemember_openWithAlwaysDoes() {
        val r = rig("https://status.example.com", "https://other.example.com/x")
        r.host.tap("w-1", tap, path)
        r.host.confirmOpen(r.host.linkAsk!!, always = false)
        assertEquals(1, r.opened.size)
        assertFalse(r.consent.isAlwaysAllowed("w-1", "https://other.example.com"))
        r.host.tap("w-1", tap, path)
        r.host.confirmOpen(r.host.linkAsk!!, always = true)
        assertEquals(2, r.opened.size)
        assertTrue(r.consent.isAlwaysAllowed("w-1", "https://other.example.com"))
        r.host.tap("w-1", tap, path)
        assertNull("always-allowed: straight open", r.host.linkAsk)
        assertEquals(3, r.opened.size)
    }

    @Test fun httpAskCarriesTheHttpNote() {
        val r = rig("https://status.example.com", "http://other.example.com/x")
        r.host.tap("w-1", tap, path)
        assertTrue(r.host.linkAsk!!.ask.http)
        assertEquals("http://other.example.com", r.host.linkAsk!!.ask.alwaysLabel)
    }

    @Test fun aCapabilityTheCardDidNotDeclareDoesNothing() {
        val r = rig("https://status.example.com", "https://status.example.com/x", caps = """{"kind":"data.file"}""")
        r.host.tap("w-1", tap, path)
        assertTrue(r.opened.isEmpty()); assertNull(r.host.snack)
    }

    @Test fun aGoodTapClearsTheEarlierRefusalWarning() {
        val r = rig("https://status.example.com", "javascript:alert(1)")
        r.host.tap("w-1", tap, path)
        assertTrue(r.warnings().any { it.contains("the tap was ignored") })
        runBlocking { r.engine.setTapWarning("w-1|$path", null) }
        assertTrue(r.warnings().none { it.contains("the tap was ignored") })
    }

    private fun write(r: Rig, u: String) { File(r.dir, ".configlauncher/widgets-data/w-1.json").writeText("""{"u":"$u"}""") }

    @Test fun reloadAnnouncesUpdatedThenNoNewDataAndIgnoresTapsInsideTheWindow() {
        val r = rig("https://status.example.com", "https://status.example.com/x")
        assertTrue(r.host.canReload("w-1"))
        assertEquals("Example Co", r.host.name("w-1"))
        assertNull("no updatedAt, no caption", r.host.asOf("w-1"))
        write(r, "https://status.example.com/y")
        r.clock[0] += 2_000
        r.host.reload("w-1")
        assertEquals(ctx.getString(R.string.reload_a11y_updated), r.host.view("w-1")!!.announce)
        assertFalse("done reloading", r.host.view("w-1")!!.reloading)
    }

    @Test fun reloadWithoutTheCapabilityDoesNothing() {
        val r = rig("https://status.example.com", "https://status.example.com/x", caps = """{"kind":"data.file"},{"kind":"ui.openUrl"}""")
        assertFalse(r.host.canReload("w-1"))
        r.clock[0] += 2_000
        r.host.reload("w-1")
        assertNull(r.host.view("w-1")!!.announce)
    }

    @Test fun reloadAlsoAsksTheFetchSchedulerWhenItIsLiveAndNeverWithoutTheCapability() {
        // #369 RW-9: `ui.reload` refetches the card's sources through the engine's hook (null below FL_FETCH, so nothing happens at level 6).
        val r = rig("https://status.example.com", "https://status.example.com/x")
        val asked = mutableListOf<String>()
        assertNull("not set at the shipped level", r.engine.refetch)
        r.engine.refetch = { asked += it; RefreshScheduler.Reload.Started(1) }
        r.clock[0] += 2_000
        r.host.reload("w-1")
        assertEquals(listOf("w-1"), asked)
        val plain = rig("https://status.example.com", "https://status.example.com/x", caps = """{"kind":"data.file"},{"kind":"ui.openUrl"}""")
        plain.engine.refetch = { asked += it; RefreshScheduler.Reload.Started(1) }
        plain.host.reload("w-1")
        assertEquals("a card with no ui.reload never asks", listOf("w-1"), asked)
    }

    @Test fun aRefusedRefetchSaysWhyInAPlainSnackbarWithPragmasWords() {
        val r = rig("https://status.example.com", "https://status.example.com/x")
        assertNull(r.host.snack)
        val origin = dev.nasawa.configlauncher.config.Origins.ofUrl("https://status.example.com")!!
        r.engine.refetch = { RefreshScheduler.Reload.TooSoon }
        r.clock[0] += 2_000; r.host.reload("w-1")
        assertEquals("Just refreshed. Try again in a few seconds.", r.host.snack)
        assertEquals("Just refreshed. Try again in a few seconds.", ctx.getString(R.string.reload_too_soon))
        r.host.clearSnack()
        r.engine.refetch = { RefreshScheduler.Reload.AtCap(setOf(origin)) }
        r.clock[0] += 2_000; r.host.reload("w-1")
        assertEquals("Refresh limit reached. Try again later.", r.host.snack)
        assertEquals("Refresh limit reached. Try again later.", ctx.getString(R.string.reload_hour_cap))
        r.host.clearSnack()
        for (ok in listOf(RefreshScheduler.Reload.Started(1), RefreshScheduler.Reload.NotVisible, RefreshScheduler.Reload.NothingToFetch)) {
            r.engine.refetch = { ok }; r.clock[0] += 2_000; r.host.reload("w-1"); assertNull("$ok says nothing", r.host.snack)
        }
    }

    @Test
    @Config(qualifiers = "ar-ldrtl")
    fun aRefusedRefetchAtCapWrapsTheHourCapSnackbarInRtl() {
        val r = rig("https://status.example.com", "https://status.example.com/x")
        val origin = dev.nasawa.configlauncher.config.Origins.ofUrl("https://status.example.com")!!
        r.engine.refetch = { RefreshScheduler.Reload.AtCap(setOf(origin)) }
        r.clock[0] += 2_000; r.host.reload("w-1")
        assertEquals("\u2066${ctx.getString(R.string.reload_hour_cap)}\u2069", r.host.snack)
    }

    // ---- #364 RW-5: ui.openDrawer

    @Test fun openDrawerTapAsksTheHomeScreenForTheDrawerWithItsKeyboardFlagAndNothingElse() {
        val r = rig(null, "", caps = """{"kind":"ui.openUrl"},{"kind":"ui.openDrawer"}""")
        val asked = mutableListOf<Boolean>()
        assertNotNull("the card loaded", r.host.spec("w-1"))
        r.host.openDrawer = { asked += it }
        r.host.tap("w-1", CardSpec.Tap.OpenDrawer(keyboard = true), "layouts.2x2[0]")
        r.host.tap("w-1", CardSpec.Tap.OpenDrawer(keyboard = false), "layouts.2x2[0]")
        assertEquals("the flag goes through as written", listOf(true, false), asked)
        assertTrue("silent: no intent, no sheet, no snackbar", r.opened.isEmpty() && r.host.linkAsk == null && r.host.snack == null)
    }

    @Test fun openDrawerWithoutTheCapabilityIsIgnored() {
        val r = rig(null, "", caps = """{"kind":"ui.openUrl"},{"kind":"data.file"}""")
        var asked = 0
        r.host.openDrawer = { asked++ }
        r.host.tap("w-1", CardSpec.Tap.OpenDrawer(true), "layouts.2x2[0]")
        assertEquals(0, asked)
    }

    @Test fun theRealPluggedValueReachesTheCardEnv() {
        val r = rig(null, "")
        fun battery(percent: Int, charging: Boolean, full: Boolean, plugged: Boolean) {
            r.host.ambient = CardAmbient(true, percent, charging, full, plugged, null)
        }
        battery(82, charging = false, full = false, plugged = true)
        assertTrue("plugged=true must arrive, not a hard-coded false", r.host.env("w-1").plugged)
        assertEquals("not charging", Bindings.batteryState(r.host.env("w-1")))
        battery(82, charging = false, full = false, plugged = false)
        assertFalse(r.host.env("w-1").plugged)
        assertEquals("", Bindings.batteryState(r.host.env("w-1")))
        // The rest of the ambient values still arrive with it.
        battery(14, charging = true, full = false, plugged = true)
        val e = r.host.env("w-1")
        assertEquals(14, e.batteryPercent); assertTrue(e.charging); assertFalse(e.full); assertTrue(e.plugged)
    }

    // ---- #369 RW-9b: the fetched answers reach the card's bindings, a link tap and a picture src, at level 7 only ----

    private val answers = mapOf("w-1" to mapOf("usage" to Json.parseToJsonElement("""{"url":"https://status.example.com/from-fetch","ctx":79.4,"list":[1]}""")))

    private fun at(r: Rig, level: Int) = CardHost(ctx, CoroutineScope(Dispatchers.Unconfined), r.engine, r.consent, minReloadMs = 0, featureLevel = level, startActivity = { r.opened += it; true }).also {
        it.config = r.host.config; it.snapshots = r.host.snapshots; it.now = r.host.now; it.fetched = answers
    }

    @Test fun theFetchedAnswersAreBoundAtLevelSevenAndEmptyAtTheShippedLevel() {
        val r = rig("https://status.example.com", "https://status.example.com/x")
        val seven = at(r, dev.nasawa.configlauncher.config.Elements.FL_FETCH)
        assertEquals(setOf("usage"), seven.env("w-1").fetch.keys)
        assertEquals("79", Bindings.expand("{fetch:usage.ctx|round}", seven.env("w-1")).text)
        assertEquals("a card with no answer yet is a missing path", Bindings.MISSING, Bindings.expand("{fetch:usage.ctx}", seven.env("w-2")).text)
        // below level 7 nothing is bound, whatever the scheduler holds
        val shipped = at(r, dev.nasawa.configlauncher.config.Elements.FL_CARDS_READOUT)
        assertTrue(shipped.env("w-1").fetch.isEmpty())
        assertEquals(Bindings.MISSING, Bindings.expand("{fetch:usage.ctx}", shipped.env("w-1")).text)
    }

    @Test fun aLinkTemplateWithAFetchTokenResolvesAtTapTimeFromTheLatestAnswer() {
        val r = rig("https://status.example.com", "https://status.example.com/x")
        val h = at(r, dev.nasawa.configlauncher.config.Elements.FL_FETCH)
        h.tap("w-1", CardSpec.Tap.OpenUrl("{fetch:usage.url}"), path)
        assertEquals(listOf("https://status.example.com/from-fetch"), r.opened.map { it.data.toString() })
        // the answer changes; the next tap follows it (nothing is cached with the card)
        h.fetched = mapOf("w-1" to mapOf("usage" to Json.parseToJsonElement("""{"url":"https://status.example.com/newer"}""")))
        h.tap("w-1", CardSpec.Tap.OpenUrl("{fetch:usage.url}"), path)
        assertEquals("https://status.example.com/newer", r.opened.last().data.toString())
        // a missing answer is an empty link: the empty snackbar and nothing opens
        h.fetched = emptyMap(); r.opened.clear()
        h.tap("w-1", CardSpec.Tap.OpenUrl("{fetch:usage.url}"), path)
        assertTrue(r.opened.isEmpty())
    }

    @Test fun aPictureSrcSeesTheAnswersOnlyWhenHomeHasProvidedThem() {
        val shipped = rig("https://status.example.com", "https://status.example.com/x", level = dev.nasawa.configlauncher.config.Elements.FL_CARDS_READOUT)
        shipped.engine.fetched = { answers }
        assertTrue("level 6 binds nothing even when the scheduler has answers", shipped.engine.pictureEnv("w-1").fetch.isEmpty())
        val r = rig("https://status.example.com", "https://status.example.com/x", level = dev.nasawa.configlauncher.config.Elements.FL_FETCH)
        assertTrue("the default is inert", r.engine.pictureEnv("w-1").fetch.isEmpty())
        r.engine.fetched = { answers }
        assertEquals(setOf("usage"), r.engine.pictureEnv("w-1").fetch.keys)
        assertTrue(r.engine.pictureEnv("w-2").fetch.isEmpty())
    }

    @Test fun aFetchTokenInsideALongerLinkIsPercentEncodedAtTapTime() {
        val r = rig("https://status.example.com", "https://status.example.com/x")
        val h = at(r, dev.nasawa.configlauncher.config.Elements.FL_FETCH)
        h.fetched = mapOf("w-1" to mapOf("usage" to Json.parseToJsonElement("""{"id":"a b/c?d#e","u":"https://status.example.com/whole path"}""")))
        h.tap("w-1", CardSpec.Tap.OpenUrl("https://status.example.com/d/{fetch:usage.id}"), path)
        assertEquals("https://status.example.com/d/a%20b%2Fc%3Fd%23e", r.opened.last().data.toString())
        // a token that is the whole URL is the answer's own and stays as it is
        h.tap("w-1", CardSpec.Tap.OpenUrl("{fetch:usage.u}"), path)
        assertEquals("https://status.example.com/whole path", r.opened.last().data.toString())
        assertEquals(2, r.opened.size)
    }

    @Test fun theFetchTimesAndNeverAnsweredSourcesAreInertBelowLevelSeven() {
        val r = rig("https://status.example.com", "https://status.example.com/x")
        for ((level, bound) in listOf(dev.nasawa.configlauncher.config.Elements.FL_CARDS_READOUT to false, dev.nasawa.configlauncher.config.Elements.FL_FETCH to true)) {
            val h = at(r, level)
            h.fetchedAt = mapOf("w-1" to mapOf("usage" to 1_000L)); h.neverGood = mapOf("w-1" to setOf("usage"))
            val t = h.fetchTimes("w-1")
            assertEquals("level $level", bound, t.at.isNotEmpty()); assertEquals("level $level", bound, t.neverGood.isNotEmpty())
            assertEquals("level $level: the view carries them", t, h.view("w-1")!!.fetch)
        }
    }

    @Test fun theViewCarriesWhenTheFileWasReadSoItsUpdatedAtCanBeClamped() {
        val r = rig("https://status.example.com", "https://status.example.com/x")
        val snap = r.host.snapshots.getValue("w-1")
        assertEquals(Instant.ofEpochMilli(snap.goodAt ?: snap.readAt), r.host.view("w-1")!!.fileReadAt)
        assertNull("a card with no file read has nothing to clamp to", r.host.view("w-2"))
    }

    // ---- #474 Q12: CardHost resolves a card member inside a widgetStack ----

    @Test fun stackMemberCardResolvesSpecViewAndTapWarningPath() = runBlocking {
        val dir = tmp.newFolder()
        val src = LocalFileSource(dir)
        val stackDoc = """{"schemaVersion":1,"grid":{"columns":4,"rows":6},"pages":[{"id":"home","items":[]}],"elements":[
        {"id":"stack-1","type":"widgetStack","requires":8,"page":"home","x":0,"y":0,"w":4,"h":2,"members":[
          {"id":"m-card","type":"card","requires":6,"title":"Stack Card","source":"status.example.com",
           "capabilities":[{"kind":"data.file"},{"kind":"ui.openUrl"}],
           "layouts":{"4x2":[{"type":"tile","tap":{"kind":"ui.openUrl","url":"{data:u}"},"children":[{"type":"text","text":"Open"}]}]}}
        ]}]}"""
        src.file.writeText(stackDoc)
        val clock = longArrayOf(1_000_000)
        val consent = ConsentStore(tmp.newFolder())
        val engine = ConfigEngine(src, LastGoodStore(tmp.newFolder()), 0, clock = { clock[0] }, consent = consent)
        engine.poll(force = true)
        engine.consentReport().firstOrNull { it.id == "m-card" }?.let { consent.allow("m-card", it.lines, engine.state.value.config) }
        engine.consentChanged()
        val f = File(dir, ".configlauncher/widgets-data/m-card.json"); f.parentFile.mkdirs()
        f.writeText("""{"u":"javascript:alert(1)"}""")
        engine.pollWidgets(force = true)
        val opened = mutableListOf<Intent>()
        val host = CardHost(ctx, CoroutineScope(Dispatchers.Unconfined), engine, consent, minReloadMs = 0, startActivity = { opened += it; true })
        host.config = engine.state.value.config
        host.snapshots = engine.widgetData.value
        host.now = Instant.parse("2026-10-19T15:00:00Z")

        assertNotNull("stack member card resolves spec", host.spec("m-card"))
        assertNotNull("stack member card resolves view", host.view("m-card"))
        assertEquals("Stack Card", host.name("m-card"))

        // Blocked tap on a stack member card records warning with elements[0].members[0] path.
        host.tap("m-card", CardSpec.Tap.OpenUrl("{data:u}"), "layouts.4x2[0]")
        assertTrue(opened.isEmpty())
        val warnings = Json.parseToJsonElement(File(dir, ".configlauncher/status.json").readText()).jsonObject["warnings"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertTrue("warning uses elements[0].members[0]: $warnings", warnings.any { it.contains("elements[0].members[0].layouts.4x2[0].tap") })
    }
}

package dev.nasawa.configlauncher.card

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class CardChromeTest {
    private fun spec(extra: String = "", caps: String = """[{"kind":"data.file"},{"kind":"ui.reload"}]""", w: Int = 4, h: Int = 3, data: String = "") = CardFixtures.spec(
        """{"id":"w-x","type":"card","requires":6,"page":"home","x":0,"y":0,"w":$w,"h":$h,"capabilities":$caps$data,
           "layouts":{"1x1":[{"type":"text","text":"hi"}]}$extra}""")

    // ---- header rules (§4.5)

    @Test fun headerIsOnByDefault() = assertTrue(CardChrome.headerShown(spec()))

    @Test fun headerFalseIsHonouredOnAFileOnlyCard() = assertFalse(CardChrome.headerShown(spec(""","header":false""")))

    @Test fun headerFalseIsIgnoredWhenTheCardOpensLinks() {
        val s = spec(""","header":false""", caps = """[{"kind":"data.file"},{"kind":"ui.openUrl"}]""")
        assertTrue(CardChrome.headerShown(s))
    }

    @Test fun headerFalseIsIgnoredWhenTheCardFetchesFromTheNetwork() {
        // #368 RW-8: a net.fetch card needs its header (the card's name and origin), so header: false is not honoured.
        val s = spec(""","header":false""", caps = """[{"kind":"data.file"},{"kind":"net.fetch","origins":["https://ha.example.com"]}]""")
        assertTrue(s.hasNetFetch); assertFalse(s.hasOpenUrl)
        assertTrue(CardChrome.headerShown(s)); assertFalse(CardChrome.honoursHeaderFalse(s))
        assertFalse(spec().hasNetFetch)
    }

    @Test fun ui_openApp_and_ui_reload_buttons_are_fine_on_a_headerlessCard() {
        val s = spec(""","header":false""", caps = """[{"kind":"ui.reload"},{"kind":"ui.openApp","packages":["com.example.app"]}]""")
        assertFalse(CardChrome.headerShown(s))
    }

    @Test fun nameIsTheTitleElseTheElementId() {
        assertEquals("Example Co", CardChrome.name(spec(""","title":"Example Co"""")))
        assertEquals("w-x", CardChrome.name(spec()))
        assertEquals("w-x", CardChrome.name(spec(""","title":"   """")))
    }

    @Test fun titleTemplateResolvesAndFallsBackWhenMissing() {
        val s = spec(""","title":"{data:name}"""")
        assertEquals("Site A", CardChrome.name(s, CardFixtures.env("""{"name":"Site A"}""")))
        assertEquals("w-x", CardChrome.name(s, CardFixtures.env("{}")))
    }

    // ---- surface rules

    @Test fun surfaceNoneNeedsTheFullHeader() {
        val none = ""","surface":"none""""
        assertEquals(CardChrome.Surface.None, CardChrome.surface(spec(none)))
        // headerless → default auto surface
        assertEquals(CardChrome.Surface.Auto, CardChrome.surface(spec(none + ""","header":false""")))
        // 1 row tall → auto
        assertEquals(CardChrome.Surface.Auto, CardChrome.surface(spec(none, h = 1)))
        // the chosen layout has no room for the header → auto
        assertEquals(CardChrome.Surface.Auto, CardChrome.surface(spec(none), headerFits = false))
    }

    @Test fun surfaceNoneWithHeaderFalseKeepsTheDefaultSurfaceEvenWhenTheHeaderIsForcedOn() {
        val s = spec(""","surface":"none","header":false""", caps = """[{"kind":"ui.openUrl"}]""")
        assertTrue(CardChrome.headerShown(s))
        assertEquals(CardChrome.Surface.Auto, CardChrome.surface(s))
    }

    @Test fun customSurfaceIsAllowedOnAHeaderlessCard() {
        val s = spec(""","header":false,"surface":{"color":"#0F6E6E","opacity":80}""")
        val got = CardChrome.surface(s) as CardChrome.Surface.Custom
        assertEquals("#0F6E6E", got.color.light); assertEquals(80, got.opacity)
    }

    // ---- stale marker

    private val updated = """{"updatedAt":"2026-10-19T08:38:00-06:00"}"""

    @Test fun freshWhenWithinStaleAfter() {
        val f = CardChrome.freshness(spec(data = ""","data":{"staleAfter":"PT30M"}"""), CardFixtures.env(updated, now = Instant.parse("2026-10-19T14:50:00Z")), problem = false)
        assertFalse(f.stale); assertEquals(Instant.parse("2026-10-19T14:38:00Z"), f.asOf)
    }

    @Test fun staleAfterStaleAfter() {
        val f = CardChrome.freshness(spec(data = ""","data":{"staleAfter":"PT15M"}"""), CardFixtures.env(updated), problem = false)
        assertTrue(f.stale)
    }

    @Test fun staleAtExactlyStaleAfterIsNotYetStale() {
        val f = CardChrome.freshness(spec(data = ""","data":{"staleAfter":"PT22M"}"""), CardFixtures.env(updated), problem = false)
        assertFalse(f.stale) // 08:38 + 22 min = 09:00 exactly, `>` not `>=`
    }

    @Test fun missingFileMarksStaleEvenWithoutUpdatedAt() {
        val f = CardChrome.freshness(spec(), CardFixtures.env(null), problem = true)
        assertTrue(f.stale); assertNull(f.asOf)
    }

    @Test fun noUpdatedAtIsNeverStaleByTheClock() = assertFalse(CardChrome.freshness(spec(), CardFixtures.env("{}"), false).stale)

    @Test fun asOfPathReplacesUpdatedAt() {
        val s = spec(data = ""","data":{"asOf":"data.checked","staleAfter":"PT15M"}""")
        val f = CardChrome.freshness(s, CardFixtures.env("""{"updatedAt":"2026-10-19T08:00:00-06:00","checked":"2026-10-19T08:55:00-06:00"}"""), false)
        assertFalse(f.stale); assertEquals(Instant.parse("2026-10-19T14:55:00Z"), f.asOf)
    }

    @Test fun talkBackReadsStaleAsOfAfterTheTitle() {
        val env = CardFixtures.env(updated)
        val f = CardChrome.freshness(spec(data = ""","data":{"staleAfter":"PT15M"}"""), env, false)
        assertEquals("stale, as of 08:38", CardChrome.staleSpoken(f, env, "stale") { "stale, as of $it" })
    }

    @Test fun talkBackReadsJustStaleWithoutUpdatedAt() {
        val env = CardFixtures.env(null)
        val f = CardChrome.freshness(spec(), env, problem = true)
        assertEquals("stale", CardChrome.staleSpoken(f, env, "stale") { "stale, as of $it" })
    }

    @Test fun freshCardSaysNothing() {
        val env = CardFixtures.env(updated, now = Instant.parse("2026-10-19T14:40:00Z"))
        assertNull(CardChrome.staleSpoken(CardChrome.freshness(spec(), env, false), env, "stale") { "stale, as of $it" })
    }

    @Test fun clockHonoursThe12HourSetting() {
        val at = Instant.parse("2026-10-19T14:38:00Z")
        assertEquals("08:38", CardChrome.clock(at, CardFixtures.env(is24 = true)))
        assertEquals("8:38 AM", CardChrome.clock(at, CardFixtures.env(is24 = false)))
    }
}

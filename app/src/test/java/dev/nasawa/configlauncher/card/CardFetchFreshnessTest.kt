package dev.nasawa.configlauncher.card

import dev.nasawa.configlauncher.config.Bindings
import dev.nasawa.configlauncher.config.Elements
import dev.nasawa.configlauncher.widgetdata.WidgetData
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale

/**
 * #369 RW-9b (reflow-widgets.md §5 C4, §7): `as of` and the stale marker for fetched sources, through the same [CardChrome.freshness] the data file uses. Time is a
 * fixed instant and the scheduler's wall-clock times are plain numbers, so nothing reads a real clock.
 */
class CardFetchFreshnessTest {
    private val t0 = Instant.parse("2026-11-28T09:00:00Z")
    private val min = 60_000L

    private fun card(data: String, sources: String = """[{"name":"usage","url":"https://ha.example/usage","every":"PT5M"}]"""): CardSpec.Spec {
        val o = Json.parseToJsonElement("""{"id":"w-1","type":"card","requires":7,"page":"home","x":0,"y":0,"w":2,"h":2,
          "capabilities":[{"kind":"net.fetch","origins":["https://ha.example"]}],"data":{${data}"sources":$sources},"layouts":{"2x2":[{"type":"text","text":"x"}]}}""").jsonObject
        return CardSpec.parse(o)!!
    }

    private fun env(now: Instant, answers: Map<String, String> = emptyMap(), fetchedAt: Map<String, Instant> = emptyMap(), data: String? = null, level: Int = Elements.FL_FETCH) = Bindings.Env(
        now = now, zone = ZoneOffset.UTC, locale = Locale.US, is24Hour = true,
        data = data?.let { Json.parseToJsonElement(it).jsonObject },
        fetch = Bindings.fetchEnv(answers.mapValues { Json.parseToJsonElement(it.value) }, level),
        fetchedAt = Bindings.fetchedAtEnv(fetchedAt.mapValues { it.value.toEpochMilli() }, level),
    )

    private fun fresh(spec: CardSpec.Spec, e: Bindings.Env, problem: Boolean = false) = CardChrome.freshness(spec, e, problem)

    @Test fun asOfComesFromTheAnswerWhenItCarriesThePath() {
        val spec = card(""""asOf":"last_updated","staleAfter":"PT30M",""")
        val answer = """{"state":"on","last_updated":"2026-11-28T08:41:00+00:00"}"""
        val f = fresh(spec, env(t0, mapOf("usage" to answer), mapOf("usage" to t0)))      // fetched just now, but the answer says 08:41
        assertEquals(Instant.parse("2026-11-28T08:41:00Z"), f.asOf)
        assertFalse(f.stale)
        assertEquals("08:41", CardChrome.clock(f.asOf!!, env(t0)))
    }

    @Test fun anUnsetAsOfReadsUpdatedAtFromTheAnswerAndTheFetchTimeIsTheFallback() {
        val spec = card("")
        assertEquals(Instant.parse("2026-11-28T08:30:00Z"), fresh(spec, env(t0, mapOf("usage" to """{"updatedAt":"2026-11-28T08:30:00Z"}"""), mapOf("usage" to t0))).asOf)
        // no timestamp in the answer: the time it finished
        val fetched = Instant.parse("2026-11-28T08:57:00Z")
        assertEquals(fetched, fresh(spec, env(t0, mapOf("usage" to """{"state":"on"}"""), mapOf("usage" to fetched))).asOf)
        // a path that is there but isn't a timestamp, or is missing: the fetch time as well
        val named = card(""""asOf":"last_updated",""")
        assertEquals(fetched, fresh(named, env(t0, mapOf("usage" to """{"last_updated":"yesterday"}"""), mapOf("usage" to fetched))).asOf)
        assertEquals(fetched, fresh(named, env(t0, mapOf("usage" to """{"state":"on"}"""), mapOf("usage" to fetched))).asOf)
        // an array answer can't be read for a path, but it still has a fetch time
        assertEquals(fetched, fresh(named, env(t0, fetchedAt = mapOf("usage" to fetched))).asOf)
    }

    @Test fun beforeTheFirstAnswerThereIsNoAsOfAndNothingIsStale() {
        val f = fresh(card(""), env(t0))
        assertNull(f.asOf); assertFalse(f.stale)
    }

    @Test fun staleAfterIsTwiceTheSmallestEveryUnlessSetAndThirtyMinutesWithNoSource() {
        assertEquals(10 * min, card("").staleAfterMs)                                            // every PT5M
        assertEquals(2 * min, card("", """[{"name":"a","url":"https://ha.example/a","every":"PT1M"},{"name":"b","url":"https://ha.example/b","every":"PT1H"}]""").staleAfterMs)
        assertEquals("every under a minute runs at a minute, so 2 minutes", 2 * min, card("", """[{"name":"a","url":"https://ha.example/a","every":"PT10S"}]""").staleAfterMs)
        assertEquals("no every means the 15 minutes the scheduler uses", 30 * min, card("", """[{"name":"a","url":"https://ha.example/a"}]""").staleAfterMs)
        assertEquals("an explicit staleAfter wins", 7 * min, card(""""staleAfter":"PT7M",""").staleAfterMs)
        assertEquals("a card with no source keeps 30 minutes", WidgetData.DEFAULT_STALE_MS, card("", "[]").staleAfterMs)
    }

    @Test fun aFetchedCardGoesStaleAfterStaleAfterAndNotBefore() {
        val spec = card(""""staleAfter":"PT10M",""")
        val answers = mapOf("usage" to """{"state":"on"}""")
        for ((later, stale) in listOf(0L to false, 9L to false, 10L to false, 11L to true, 90L to true)) {
            val f = fresh(spec, env(t0.plusSeconds(later * 60), answers, mapOf("usage" to t0)))
            assertEquals("$later min after the fetch", stale, f.stale)
            assertEquals(t0, f.asOf)                       // a reload or a tick never moves it; only a new answer does
        }
        // a new answer is a new time, so the card is fresh again
        assertFalse(fresh(spec, env(t0.plusSeconds(11 * 60), answers, mapOf("usage" to t0.plusSeconds(11 * 60)))).stale)
    }

    @Test fun aFailureKeepsTheLastGoodDataWithItsOriginalAsOfSoItCanGoStale() {
        // The scheduler leaves the answer and its time alone on a failure (RefreshSchedulerTest). The chrome then ages that time.
        val spec = card(""""asOf":"last_updated","staleAfter":"PT15M",""")
        val answers = mapOf("usage" to """{"state":"on","last_updated":"2026-11-28T08:50:00Z"}""")
        val fetchedAt = mapOf("usage" to Instant.parse("2026-11-28T08:51:00Z"))
        val early = fresh(spec, env(Instant.parse("2026-11-28T09:00:00Z"), answers, fetchedAt))
        assertFalse(early.stale); assertEquals(Instant.parse("2026-11-28T08:50:00Z"), early.asOf)
        val late = fresh(spec, env(Instant.parse("2026-11-28T09:10:00Z"), answers, fetchedAt))     // every fetch since failed
        assertTrue(late.stale); assertEquals("the original as of, not now", Instant.parse("2026-11-28T08:50:00Z"), late.asOf)
        assertEquals("stale, as of 08:50", CardChrome.staleSpoken(late, env(t0), "stale") { "stale, as of $it" })
    }

    @Test fun withSeveralSourcesTheCardShowsTheOldestAndIsStaleWhenAnyIs() {
        val spec = card(""""staleAfter":"PT10M",""", """[{"name":"a","url":"https://ha.example/a","every":"PT5M"},{"name":"b","url":"https://ha.example/b","every":"PT5M"}]""")
        val a = Instant.parse("2026-11-28T08:59:00Z"); val b = Instant.parse("2026-11-28T08:40:00Z")
        val f = fresh(spec, env(t0, mapOf("a" to """{"v":1}""", "b" to """{"v":2}"""), mapOf("a" to a, "b" to b)))
        assertEquals(b, f.asOf); assertTrue(f.stale)
        // a source that never answered adds nothing
        assertEquals(a, fresh(spec, env(t0, mapOf("a" to """{"v":1}"""), mapOf("a" to a))).asOf)
    }

    @Test fun theFileAndFetchedSourcesCombineThroughTheSameFunction() {
        val spec = card(""""staleAfter":"PT10M",""")
        val fileOnly = fresh(spec, env(t0, data = """{"updatedAt":"2026-11-28T08:55:00Z"}"""))
        assertEquals(Instant.parse("2026-11-28T08:55:00Z"), fileOnly.asOf); assertFalse(fileOnly.stale)
        val both = fresh(spec, env(t0, mapOf("usage" to """{"v":1}"""), mapOf("usage" to Instant.parse("2026-11-28T08:20:00Z")), data = """{"updatedAt":"2026-11-28T08:55:00Z"}"""))
        assertEquals(Instant.parse("2026-11-28T08:20:00Z"), both.asOf); assertTrue(both.stale)
        // a data problem still marks the card stale, as before
        assertTrue(fresh(spec, env(t0), problem = true).stale)
    }

    @Test fun belowLevelSevenNoFetchedTimeIsBound() {
        val spec = card("")
        val e = env(t0, mapOf("usage" to """{"v":1}"""), mapOf("usage" to Instant.parse("2026-11-28T08:00:00Z")), level = Elements.FL_CARDS_READOUT)
        assertTrue(e.fetchedAt.isEmpty() && e.fetch.isEmpty())
        val f = fresh(spec, e); assertNull(f.asOf); assertFalse(f.stale)
    }
}

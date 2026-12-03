package dev.nasawa.configlauncher.card

import dev.nasawa.configlauncher.config.Bindings
import dev.nasawa.configlauncher.config.Card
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

    /** What a card is drawn from: the bindings env (answers) and the times the scheduler keeps apart from it. */
    private class Case(val env: Bindings.Env, val times: CardChrome.FetchTimes)

    private fun case(now: Instant, answers: Map<String, String> = emptyMap(), fetchedAt: Map<String, Instant> = emptyMap(), data: String? = null, level: Int = Elements.FL_FETCH, neverGood: Set<String> = emptySet()) = Case(
        Bindings.Env(
            now = now, zone = ZoneOffset.UTC, locale = Locale.US, is24Hour = true,
            data = data?.let { Json.parseToJsonElement(it).jsonObject },
            fetch = Bindings.fetchEnv(answers.mapValues { Json.parseToJsonElement(it.value) }, level),
        ),
        CardChrome.FetchTimes(Bindings.fetchedAtEnv(fetchedAt.mapValues { it.value.toEpochMilli() }, level), neverGood),
    )

    private fun fresh(spec: CardSpec.Spec, c: Case, problem: Boolean = false) = CardChrome.freshness(spec, c.env, problem, c.times)

    @Test fun asOfComesFromTheAnswerWhenItCarriesThePath() {
        val spec = card(""""asOf":"last_updated","staleAfter":"PT30M",""")
        val answer = """{"state":"on","last_updated":"2026-11-28T08:41:00+00:00"}"""
        val f = fresh(spec, case(t0, mapOf("usage" to answer), mapOf("usage" to t0)))      // fetched just now, but the answer says 08:41
        assertEquals(Instant.parse("2026-11-28T08:41:00Z"), f.asOf)
        assertFalse(f.stale)
        assertEquals("08:41", CardChrome.clock(f.asOf!!, case(t0).env))
    }

    @Test fun anUnsetAsOfReadsUpdatedAtFromTheAnswerAndTheFetchTimeIsTheFallback() {
        val spec = card("")
        assertEquals(Instant.parse("2026-11-28T08:30:00Z"), fresh(spec, case(t0, mapOf("usage" to """{"updatedAt":"2026-11-28T08:30:00Z"}"""), mapOf("usage" to t0))).asOf)
        // no timestamp in the answer: the time it finished
        val fetched = Instant.parse("2026-11-28T08:57:00Z")
        assertEquals(fetched, fresh(spec, case(t0, mapOf("usage" to """{"state":"on"}"""), mapOf("usage" to fetched))).asOf)
        // a path that is there but isn't a timestamp, or is missing: the fetch time as well
        val named = card(""""asOf":"last_updated",""")
        assertEquals(fetched, fresh(named, case(t0, mapOf("usage" to """{"last_updated":"yesterday"}"""), mapOf("usage" to fetched))).asOf)
        assertEquals(fetched, fresh(named, case(t0, mapOf("usage" to """{"state":"on"}"""), mapOf("usage" to fetched))).asOf)
        // a time with no readable answer behind it (none can be kept for an array: it is a failed fetch) is still the fetch time
        assertEquals(fetched, fresh(named, case(t0, fetchedAt = mapOf("usage" to fetched))).asOf)
    }

    @Test fun beforeTheFirstAnswerThereIsNoAsOfAndNothingIsStale() {
        val f = fresh(card(""), case(t0))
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
            val f = fresh(spec, case(t0.plusSeconds(later * 60), answers, mapOf("usage" to t0)))
            assertEquals("$later min after the fetch", stale, f.stale)
            assertEquals(t0, f.asOf)                       // a reload or a tick never moves it; only a new answer does
        }
        // a new answer is a new time, so the card is fresh again
        assertFalse(fresh(spec, case(t0.plusSeconds(11 * 60), answers, mapOf("usage" to t0.plusSeconds(11 * 60)))).stale)
    }

    @Test fun aFailureKeepsTheLastGoodDataWithItsOriginalAsOfSoItCanGoStale() {
        // The scheduler leaves the answer and its time alone on a failure (RefreshSchedulerTest). The chrome then ages that time.
        val spec = card(""""asOf":"last_updated","staleAfter":"PT15M",""")
        val answers = mapOf("usage" to """{"state":"on","last_updated":"2026-11-28T08:50:00Z"}""")
        val fetchedAt = mapOf("usage" to Instant.parse("2026-11-28T08:51:00Z"))
        val early = fresh(spec, case(Instant.parse("2026-11-28T09:00:00Z"), answers, fetchedAt))
        assertFalse(early.stale); assertEquals(Instant.parse("2026-11-28T08:50:00Z"), early.asOf)
        val late = fresh(spec, case(Instant.parse("2026-11-28T09:10:00Z"), answers, fetchedAt))     // every fetch since failed
        assertTrue(late.stale); assertEquals("the original as of, not now", Instant.parse("2026-11-28T08:50:00Z"), late.asOf)
        assertEquals("stale, as of 08:50", CardChrome.staleSpoken(late, case(t0).env, "stale") { "stale, as of $it" })
    }

    @Test fun withSeveralSourcesTheCardShowsTheOldestAndIsStaleWhenAnyIs() {
        val spec = card(""""staleAfter":"PT10M",""", """[{"name":"a","url":"https://ha.example/a","every":"PT5M"},{"name":"b","url":"https://ha.example/b","every":"PT5M"}]""")
        val a = Instant.parse("2026-11-28T08:59:00Z"); val b = Instant.parse("2026-11-28T08:40:00Z")
        val f = fresh(spec, case(t0, mapOf("a" to """{"v":1}""", "b" to """{"v":2}"""), mapOf("a" to a, "b" to b)))
        assertEquals(b, f.asOf); assertTrue(f.stale)
        // a source that never answered adds nothing
        assertEquals(a, fresh(spec, case(t0, mapOf("a" to """{"v":1}"""), mapOf("a" to a))).asOf)
    }

    @Test fun theFileAndFetchedSourcesCombineThroughTheSameFunction() {
        val spec = card(""""staleAfter":"PT10M",""")
        val fileOnly = fresh(spec, case(t0, data = """{"updatedAt":"2026-11-28T08:55:00Z"}"""))
        assertEquals(Instant.parse("2026-11-28T08:55:00Z"), fileOnly.asOf); assertFalse(fileOnly.stale)
        val both = fresh(spec, case(t0, mapOf("usage" to """{"v":1}"""), mapOf("usage" to Instant.parse("2026-11-28T08:20:00Z")), data = """{"updatedAt":"2026-11-28T08:55:00Z"}"""))
        assertEquals(Instant.parse("2026-11-28T08:20:00Z"), both.asOf); assertTrue(both.stale)
        // a data problem still marks the card stale, as before
        assertTrue(fresh(spec, case(t0), problem = true).stale)
    }

    @Test fun belowLevelSevenNoFetchedTimeIsBound() {
        val spec = card("")
        val c = case(t0, mapOf("usage" to """{"v":1}"""), mapOf("usage" to Instant.parse("2026-11-28T08:00:00Z")), level = Elements.FL_CARDS_READOUT)
        assertTrue(c.times.at.isEmpty() && c.env.fetch.isEmpty())
        val f = fresh(spec, c); assertNull(f.asOf); assertFalse(f.stale)
    }

    // ---- never-good, the clamp and the range guard (Grace's NO-GO and Archimedes's rulings on #405) ----

    @Test fun aSourceThatNeverHadAGoodAnswerIsStaleAtOnceWithNoAsOfOnceItsFirstAttemptFailed() {
        val spec = card("")
        // before the first attempt finishes: not stale, no as-of
        val before = fresh(spec, case(t0))
        assertFalse(before.stale); assertNull(before.asOf)
        // the first attempt failed: stale, still no as-of
        val failed = fresh(spec, case(t0, neverGood = setOf("usage")))
        assertTrue(failed.stale); assertNull(failed.asOf); assertFalse(failed.problem)
        assertEquals("stale", CardChrome.staleSpoken(failed, case(t0).env, "stale") { "stale, as of $it" })
        // and it is stale however recent anything else is: a fresh data file doesn't cover for it, and the file's time is the only as-of
        val withFile = fresh(spec, case(t0, data = """{"updatedAt":"2026-11-28T08:59:00Z"}""", neverGood = setOf("usage")))
        assertTrue(withFile.stale); assertEquals(Instant.parse("2026-11-28T08:59:00Z"), withFile.asOf)
        // a good answer takes it out (the scheduler clears the mark): fresh with the fetch time
        val answered = fresh(spec, case(t0, mapOf("usage" to """{"v":1}"""), mapOf("usage" to t0)))
        assertFalse(answered.stale); assertEquals(t0, answered.asOf)
    }

    @Test fun anotherSourcesGoodAnswerDoesNotCoverForOneThatNeverAnswered() {
        val spec = card("", """[{"name":"a","url":"https://ha.example/a","every":"PT5M"},{"name":"b","url":"https://ha.example/b","every":"PT5M"}]""")
        val f = fresh(spec, case(t0, mapOf("a" to """{"v":1}"""), mapOf("a" to t0), neverGood = setOf("b")))
        assertTrue(f.stale); assertEquals("only a has a time", t0, f.asOf)
    }

    @Test fun anAsOfFromTheAnswerIsNeverLaterThanTheFetchTimeAndAnEarlierOneIsHonoured() {
        val spec = card(""""asOf":"last_updated","staleAfter":"PT30M",""")
        val fetched = Instant.parse("2026-11-28T08:50:00Z")
        // the server's clock is ahead: the card says the fetch time, not a time in the future
        val ahead = fresh(spec, case(t0, mapOf("usage" to """{"last_updated":"2026-11-28T11:00:00Z"}"""), mapOf("usage" to fetched)))
        assertEquals(fetched, ahead.asOf)
        // exactly the fetch time, and earlier: as the answer says
        assertEquals(fetched, fresh(spec, case(t0, mapOf("usage" to """{"last_updated":"2026-11-28T08:50:00Z"}"""), mapOf("usage" to fetched))).asOf)
        assertEquals(Instant.parse("2026-11-28T08:10:00Z"), fresh(spec, case(t0, mapOf("usage" to """{"last_updated":"2026-11-28T08:10:00Z"}"""), mapOf("usage" to fetched))).asOf)
        // the data file's own updatedAt is not clamped to anything
        val file = fresh(card(""), case(t0, data = """{"updatedAt":"2026-11-28T09:30:00Z"}"""))
        assertEquals(Instant.parse("2026-11-28T09:30:00Z"), file.asOf)
    }

    @Test fun anOutOfRangeInstantIsNotATimestampSoTheFetchTimeIsUsed() {
        val spec = card(""""asOf":"last_updated",""")
        val fetched = Instant.parse("2026-11-28T08:50:00Z")
        for (bad in listOf("+999999999-12-31T23:59:59Z", "-999999999-01-01T00:00:00Z", "+10000-01-01T00:00:00Z", "-0001-12-31T23:59:59Z", "+999999999-12-31T23:59:59+18:00")) {
            val f = fresh(spec, case(t0, mapOf("usage" to """{"last_updated":"$bad"}"""), mapOf("usage" to fetched)))
            assertEquals(bad, fetched, f.asOf)
            assertFalse(bad, f.stale || f.problem)
        }
        // the file path too: an updatedAt like that is not a time, so the card has no as-of rather than a year-999999999 one
        assertNull(fresh(card(""), case(t0, data = """{"updatedAt":"+999999999-12-31T23:59:59Z"}""")).asOf)
        // the edges of the range are timestamps
        assertEquals(Instant.parse("9999-12-31T23:59:59Z"), Bindings.parseTime("9999-12-31T23:59:59Z", ZoneOffset.UTC))
        assertEquals(Instant.parse("0000-01-01T00:00:00Z"), Bindings.parseTime("0000-01-01T00:00:00Z", ZoneOffset.UTC))
    }

    @Test fun anOutOfRangeTimestampIsMissingForTheFormattersToo() {
        val e = Bindings.Env(now = t0, zone = ZoneOffset.UTC, locale = Locale.US, is24Hour = true,
            data = Json.parseToJsonElement("""{"t":"+999999999-12-31T23:59:59Z","u":"-999999999-01-01T00:00:00Z"}""").jsonObject)
        for (tok in listOf("{data:t|since}", "{data:u|since}", "{data:t|time}", "{data:u|time}", "{relative:t}", "{relative:u}")) assertEquals(tok, Bindings.MISSING, Bindings.expand(tok, e).text)
    }

    @Test fun anAllSkippedCardHasNoSourcesSoStaleAfterIsThirtyMinutes() {
        // a header with a template value skips the source (§5): it isn't one the scheduler runs, so it adds no `every` to the default
        val skipped = """[{"name":"a","url":"https://ha.example/a","every":"PT1M","headers":{"X-A":"{data:x}"}},{"name":"b","url":"https://ha.example/b","every":"PT1M","headers":{"X-B":"{secret:y}"}}]"""
        assertEquals(WidgetData.DEFAULT_STALE_MS, card("", skipped).staleAfterMs)
        // one that is used counts, and the skipped one doesn't
        val mixed = """[{"name":"a","url":"https://ha.example/a","every":"PT1M","headers":{"X-A":"{data:x}"}},{"name":"b","url":"https://ha.example/b","every":"PT20M"}]"""
        assertEquals(40 * min, card("", mixed).staleAfterMs)
    }

    @Test fun theDefaultStaleAfterNeverOverflowsAndStaysAtMostSixtyDays() {
        val day = 86_400_000L
        assertEquals(60 * day, card("", """[{"name":"a","url":"https://ha.example/a","every":"P30D"}]""").staleAfterMs)
        for (every in listOf("P999999999999D", "PT153722867280912931M", "P106751991168D", "PT9223372036854776S")) {
            val ms = card("", """[{"name":"a","url":"https://ha.example/a","every":"$every"}]""").staleAfterMs
            assertTrue("$every gave $ms", ms in 2 * min..60 * day)
        }
    }

    @Test fun theDefaultStaleAfterRestsOnTheParsersThirtyDayCapNotACopyOfIt() {
        // RW-10 nit (e): the scheduler's `every` is already capped by Card.durationMs, so the default reads it as is (only the one-minute floor is applied here).
        assertEquals(30L * 86_400_000, Card.MAX_DURATION_MS)
        assertEquals(Card.MAX_DURATION_MS, Card.durationMs("P30D")); assertEquals(Card.MAX_DURATION_MS, Card.durationMs("PT720H"))
        for (over in listOf("P31D", "PT721H", "P30DT1S", "P99999999999999999999D")) assertNull(over, Card.durationMs(over))
        // An `every` past the cap isn't read at all: it falls back to the 15 minutes the scheduler runs, so 30 minutes (and never an overflow).
        for (over in listOf("P31D", "PT721H", "P30DT1S", "P99999999999999999999D")) {
            assertEquals(over, 30 * min, card("", """[{"name":"a","url":"https://ha.example/a","every":"$over"}]""").staleAfterMs)
        }
        assertEquals(2 * min, card("", """[{"name":"a","url":"https://ha.example/a","every":"PT1S"}]""").staleAfterMs)
    }

    // ---- the data file's updatedAt is clamped to its read time, like asOf is to the fetch time ----

    @Test fun theDataFilesUpdatedAtIsNeverLaterThanWhenItWasReadAndAnEarlierOneIsHonoured() {
        val spec = card("")
        val read = Instant.parse("2026-11-28T08:50:00Z")
        fun asOf(updatedAt: String, readAt: Instant? = read) = CardChrome.freshness(spec, case(t0, data = """{"updatedAt":"$updatedAt"}""").env, false, CardChrome.FetchTimes.None, readAt)
        // a clock set ahead: the card says when the file was read
        assertEquals(read, asOf("2026-11-28T11:00:00Z").asOf)
        assertEquals(read, asOf("2026-11-28T08:50:00Z").asOf)                  // exactly the read time
        assertEquals(Instant.parse("2026-11-28T08:10:00Z"), asOf("2026-11-28T08:10:00Z").asOf)       // an earlier one is honoured as is
        assertEquals("a future updatedAt doesn't make the card fresh for longer than the read time", read, asOf("2099-01-01T00:00:00Z").asOf)
        // no read time to clamp to (a caller that has none): as written
        assertEquals(Instant.parse("2026-11-28T11:00:00Z"), asOf("2026-11-28T11:00:00Z", null).asOf)
        // staleness follows the clamped time: read 20 minutes ago, a future updatedAt, the default 30 minutes with no source... still fresh; 31 minutes on, stale
        val later = CardChrome.freshness(spec, case(t0.plusSeconds(31 * 60), data = """{"updatedAt":"2099-01-01T00:00:00Z"}""").env, false, CardChrome.FetchTimes.None, t0)
        assertTrue(later.stale); assertEquals(t0, later.asOf)
        // a fetched source's own time and the file's combine as before: the oldest of the clamped ones
        val both = CardChrome.freshness(spec, case(t0, mapOf("usage" to """{"v":1}"""), mapOf("usage" to Instant.parse("2026-11-28T08:55:00Z")), data = """{"updatedAt":"2099-01-01T00:00:00Z"}""").env,
            false, CardChrome.FetchTimes(mapOf("usage" to Instant.parse("2026-11-28T08:55:00Z"))), read)
        assertEquals(read, both.asOf)
    }
}

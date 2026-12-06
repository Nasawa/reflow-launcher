package dev.nasawa.configlauncher.fetch

import dev.nasawa.configlauncher.fetch.RefreshScheduler.Gates
import dev.nasawa.configlauncher.fetch.RefreshScheduler.Reload
import dev.nasawa.configlauncher.fetch.RefreshScheduler.Source
import dev.nasawa.configlauncher.fetch.SourceFetcher.Failure
import dev.nasawa.configlauncher.fetch.SourceFetcher.Outcome
import dev.nasawa.configlauncher.fetch.SourceFetcher.SourceRequest
import dev.nasawa.configlauncher.fetch.SourceFetcher.Waiting
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.*
import org.junit.Test

/**
 * #369 RW-9 (reflow-widgets.md §7): the refresh rules, with a fake clock, a manual timer and a manual starter. There is no real clock, thread or
 * socket here: a test moves time with [World.advance] and ends each fetch itself with [World.Call.done], so every limit is checked at an exact time.
 */
class RefreshSchedulerTest {
    private val min = 60_000L
    private val hour = 3_600_000L

    private class World(level: Int = 7, rnd: Double = 0.5) {
        var now = 1_000_000L
        var r = rnd
        class Pending(val at: Long, val task: Runnable) { var cancelled = false }
        class Call(val at: Long, val req: SourceRequest, val done: (Outcome) -> Unit)
        val timers = mutableListOf<Pending>()
        val calls = mutableListOf<Call>()
        val sched = RefreshScheduler(
            { req, done -> calls += Call(now, req, done) },
            { delay, task -> val p = Pending(now + delay, task); timers += p; { p.cancelled = true } },
            { now }, random = { r }, featureLevel = level,
        )
        val live get() = timers.filter { !it.cancelled }
        fun advance(ms: Long) {
            val target = now + ms
            while (true) {
                val p = live.filter { it.at <= target }.minByOrNull { it.at } ?: break
                timers.remove(p); now = maxOf(now, p.at); p.task.run()
            }
            now = target
        }
        fun open(page: String? = "home") = sched.setGates(OPEN.copy(page = page))
        /** Ends call [i] with data whose body is [body]. */
        fun ok(i: Int, body: String = """{"v":1}""") = calls[i].done(Outcome.Data(JsonObject(mapOf("v" to JsonPrimitive(body))), body.toByteArray(), "https://x"))
        fun fail(i: Int) = calls[i].done(Outcome.Failed(Failure.Unreachable, "elements[0].data.sources[0]: down"))
        fun at(origin: String) = calls.filter { Source("", "", 0, "", it.req).origin == origin }
        /** Ends every call that starts, at once, with data, while time moves by [ms]; returns the start times. */
        fun run(ms: Long, answer: (Call) -> Outcome = { Outcome.Data(JsonObject(emptyMap()), it.at.toString().toByteArray(), "x") }): List<Long> {
            val end = now + ms; var seen = 0
            while (true) {
                while (seen < calls.size) { val c = calls[seen++]; c.done(answer(c)) }
                val next = live.minOfOrNull { it.at } ?: break
                if (next > end) break
                advance(next - now)
            }
            now = end
            return calls.map { it.at }
        }
    }

    companion object {
        val OPEN = Gates(started = true, screenOn = true, keyguardUp = false, covered = false, online = true, dataSaver = false, page = "home")
        fun source(name: String = "usage", id: String = "w1", origin: String = "https://ha.example", every: Long = 15 * 60_000L, page: String = "home", n: Int = 0, i: Int = 0,
                   headers: Map<String, String> = emptyMap(), auth: List<dev.nasawa.configlauncher.secrets.AuthPlacement.Auth> = emptyList(),
                   approved: Set<String>? = null, secrets: ByteArray = ByteArray(0), path: String? = null) =
            Source(name, page, every, path ?: "elements[$n].data.sources[$i]",
                SourceRequest(n, id, id, i, "$origin/$name", headers, auth, approved ?: setOf(origin), secrets))
    }

    // ---- inert and closed ----

    @Test fun belowLevelSevenEveryCallDoesNothing() {
        val w = World(level = 6)
        w.sched.setSources(listOf(source())); w.open(); w.advance(hour)
        assertTrue(w.calls.isEmpty() && w.timers.isEmpty())
        assertEquals(Reload.NothingToFetch, w.sched.reload("w1")); w.sched.unblock()
        assertTrue(w.calls.isEmpty() && w.timers.isEmpty() && w.sched.warnings.value.isEmpty())
    }

    @Test fun nothingFetchesAndNoTimerIsSetUntilEveryGateIsOpen() {
        val gates = mapOf<String, (Gates) -> Gates>(
            "not started" to { it.copy(started = false) }, "screen off" to { it.copy(screenOn = false) }, "keyguard up" to { it.copy(keyguardUp = true) },
            "drawer or sheet" to { it.copy(covered = true) }, "offline" to { it.copy(online = false) }, "data saver" to { it.copy(dataSaver = true) }, "no page settled" to { it.copy(page = null) },
            "another page" to { it.copy(page = "other") },
        )
        for ((why, g) in gates) {
            val w = World()
            w.sched.setSources(listOf(source())); w.sched.setGates(g(OPEN))
            w.advance(3 * hour)
            assertTrue("$why: ${w.calls.size} calls", w.calls.isEmpty()); assertTrue("$why: a timer is set", w.live.isEmpty())
            assertEquals("$why", Reload.NotVisible, w.sched.reload("w1")); assertTrue(w.calls.isEmpty())
        }
        val w = World(); w.sched.setSources(listOf(source())); w.advance(hour)
        assertTrue("the default gates are all closed", w.calls.isEmpty() && w.live.isEmpty())
    }

    // ---- glance, ticker, jitter, floor ----

    @Test fun openingTheGatesFetchesEachDueSourceOnceAndTheTickerIsAtEvery() {
        val w = World()
        w.sched.setSources(listOf(source("a"), source("b", origin = "https://other.example")))
        w.open()
        assertEquals(listOf("https://ha.example/a", "https://other.example/b"), w.calls.map { it.req.url })
        w.ok(0); w.ok(1)
        w.advance(15 * min - 1); assertEquals(2, w.calls.size)
        w.advance(1); assertEquals("both are due at every", 4, w.calls.size)
        assertEquals(15 * min, w.calls[2].at - w.calls[0].at)
    }

    @Test fun theTimerCountsFromWhenTheLastFetchEnded() {
        val w = World(); w.sched.setSources(listOf(source())); w.open()
        w.advance(20_000); w.ok(0)
        w.advance(15 * min - 1); assertEquals(1, w.calls.size)
        w.advance(1); assertEquals(2, w.calls.size)
    }

    @Test fun jitterIsPlusOrMinusTenPercent() {
        for ((rnd, factor) in listOf(0.0 to 0.9, 0.5 to 1.0, 1.0 to 1.1)) {
            val w = World(rnd = rnd); w.sched.setSources(listOf(source(every = 10 * min))); w.open(); w.ok(0)
            w.advance((10 * min * factor).toLong() - 1); assertEquals("$rnd", 1, w.calls.size)
            w.advance(1); assertEquals("$rnd", 2, w.calls.size)
        }
    }

    @Test fun anEveryUnderOneMinuteRunsAtOneMinuteAndTheSchedulerAddsNoWarning() {
        // The load-time sentence (`warn_fetch_every_clamped`) is the validator's; the scheduler just uses the clamped value.
        val w = World(); w.sched.setSources(listOf(source(every = 5_000, n = 2, i = 1))); w.open(); w.ok(0)
        assertTrue(w.sched.warnings.value.isEmpty())
        w.advance(min - 1); assertEquals(1, w.calls.size); w.advance(1); assertEquals(2, w.calls.size)
        w.ok(1); assertTrue(w.sched.warnings.value.isEmpty())
        val z = World(); z.sched.setSources(listOf(source(every = 0))); z.open(); z.ok(0)
        z.advance(min - 1); assertEquals(1, z.calls.size); z.advance(1); assertEquals(2, z.calls.size)
    }

    @Test fun theSixtySecondFloorAppliesAfterTheJitterSoPT1MIsBetween60And66Seconds() {
        // Before the fix PT1M could come back after 54 s (60 s less 10%). The floor is on the final interval.
        for ((rnd, wantMs) in listOf(0.0 to 60_000L, 0.25 to 60_000L, 0.5 to 60_000L, 0.75 to 63_000L, 1.0 to 66_000L)) {
            val w = World(rnd = rnd); w.sched.setSources(listOf(source(every = min))); w.open(); w.ok(0)
            val ended = w.now
            w.advance(wantMs - 1); assertEquals("rnd $rnd: nothing before ${wantMs / 1000} s", 1, w.calls.size)
            w.advance(1); assertEquals("rnd $rnd: due at ${wantMs / 1000} s", 2, w.calls.size)
            assertEquals(wantMs, w.calls[1].at - ended)
            assertTrue("rnd $rnd", (w.calls[1].at - ended) in 60_000L..66_000L)
        }
        // An every under a minute is raised to a minute first, so it has the same floor; a long every is still jittered by 10% either way.
        val z = World(rnd = 0.0); z.sched.setSources(listOf(source(every = 30_000))); z.open(); z.ok(0)
        z.advance(min - 1); assertEquals(1, z.calls.size); z.advance(1); assertEquals(2, z.calls.size)
        val l = World(rnd = 0.0); l.sched.setSources(listOf(source(every = 10 * min))); l.open(); l.ok(0)
        l.advance(9 * min - 1); assertEquals(1, l.calls.size); l.advance(1); assertEquals(2, l.calls.size)
    }

    @Test fun theFloorAlsoHoldsForTheFirstBackoffStepAndAfterAFailure() {
        val w = World(rnd = 0.0); w.sched.setSources(listOf(source(every = min))); w.open(); w.fail(0)
        // x2 of a minute, jittered down 10%, is 108 s: well over the floor, and never under it.
        w.advance(108_000 - 1); assertEquals(1, w.calls.size); w.advance(1); assertEquals(2, w.calls.size)
        val c = World(rnd = 0.0); c.sched.setSources(listOf(source(every = min))); c.open(); c.advance(0)
        c.calls[0].done(Outcome.Cancelled)
        c.advance(min - 1); assertEquals("a cancelled run is retried after the floor, not 54 s", 1, c.calls.size); c.advance(1); assertEquals(2, c.calls.size)
    }

    // ---- paused on stop, glance after hidden time ----

    @Test fun closingAGateStopsWhatIsInFlightSetsNoTimerAndDropsTheLateAnswer() {
        val w = World(); w.sched.setSources(listOf(source())); w.open()
        w.sched.setGates(OPEN.copy(started = false))
        assertTrue(w.live.isEmpty())
        w.ok(0, """{"late":1}""")
        assertTrue("an answer for a stopped fetch is dropped", w.sched.snapshots.value.isEmpty())
        w.advance(2 * hour); assertEquals(1, w.calls.size)
    }

    @Test fun aGlanceAfterHiddenTimeRunsOneFetchPerDueSourceNotOnePerMissedTick() {
        val w = World(); w.sched.setSources(listOf(source(every = min))); w.open(); w.ok(0)
        w.sched.setGates(OPEN.copy(started = false)); w.advance(3 * hour); assertEquals(1, w.calls.size)
        w.open(); assertEquals(2, w.calls.size); w.ok(1)
        w.advance(min - 1); assertEquals(2, w.calls.size); w.advance(1); assertEquals(3, w.calls.size)
    }

    @Test fun aGlanceBeforeASourceIsDueFetchesNothingAndWaitsForItsTime() {
        val w = World(); w.sched.setSources(listOf(source())); w.open(); w.ok(0)
        w.sched.setGates(OPEN.copy(screenOn = false)); w.advance(5 * min)
        w.open(); assertEquals(1, w.calls.size)
        w.advance(10 * min - 1); assertEquals(1, w.calls.size); w.advance(1); assertEquals(2, w.calls.size)
    }

    @Test fun anOffPageCardFetchesWhenItsPageSettles() {
        val w = World(); w.sched.setSources(listOf(source("a", id = "w1", page = "home"), source("b", id = "w2", page = "two", n = 1)))
        w.open("home"); assertEquals(listOf("https://ha.example/a"), w.calls.map { it.req.url })
        w.advance(hour); assertEquals("the other page never fetches while it isn't the settled one", 1, w.calls.size)
        w.sched.setGates(OPEN.copy(page = null)); assertEquals(1, w.calls.size)       // mid-scroll: nothing settled
        w.open("two"); assertEquals("https://ha.example/b", w.calls.last().req.url); assertEquals(2, w.calls.size)
    }

    @Test fun aFetchForACardThatIsNoLongerOnTheSettledPageIsDropped() {
        val w = World(); w.sched.setSources(listOf(source("a", id = "w1", page = "home"), source("b", id = "w2", page = "two", n = 1, origin = "https://other.example")))
        w.open("home"); w.open("two")
        w.ok(0); assertTrue(w.sched.snapshots.value.isEmpty())
        w.ok(1); assertEquals(setOf("w2"), w.sched.snapshots.value.keys)
    }

    // ---- limits ----

    @Test fun twoInFlightPerOriginAndTheThirdWaitsForOneToEnd() {
        val w = World(); w.sched.setSources(listOf(source("a"), source("b"), source("c")))
        w.open(); assertEquals(1, w.calls.size)           // the 5 s gap: one start now
        w.advance(5_000); assertEquals(2, w.calls.size)
        w.advance(60_000); assertEquals("two are in flight on this origin; the third waits", 2, w.calls.size)
        w.ok(0); assertEquals(3, w.calls.size)
        assertEquals(setOf("a", "b", "c"), w.calls.map { it.req.url.substringAfterLast('/') }.toSet())
    }

    @Test fun theFourConnectionPoolIsGlobalAcrossOrigins() {
        val w = World(); w.sched.setSources((1..6).map { source("s$it", id = "w$it", origin = "https://o$it.example", n = it) })
        w.open(); assertEquals(4, w.calls.size)
        w.advance(10 * min); assertEquals(4, w.calls.size)
        w.ok(2); assertEquals(5, w.calls.size)
        w.ok(0); assertEquals(6, w.calls.size)
    }

    @Test fun aFiveSecondGapBetweenStartsToOneOriginButNotBetweenOrigins() {
        val w = World(); w.sched.setSources(listOf(source("a"), source("b"), source("c", origin = "https://other.example", id = "w2", n = 1)))
        w.open(); assertEquals(listOf("https://ha.example/a", "https://other.example/c"), w.calls.map { it.req.url })
        w.advance(4_999); assertEquals(2, w.calls.size); w.advance(1); assertEquals(3, w.calls.size)
        assertEquals(5_000L, w.calls[2].at - w.calls[0].at)
    }

    @Test fun theSixtyFirstFetchInAnHourIsRefusedAndTheWaitIsAWarning() {
        val w = World()
        w.sched.setSources((1..4).map { source("s$it", id = "w$it", every = min, n = it) })     // 4 sources a minute is far over 60 an hour
        w.open()
        val starts = w.run(2 * hour)
        for (t in starts) assertTrue("more than 60 starts in an hour ending at $t", starts.count { it <= t && it > t - hour } <= 60)
        assertEquals("the hour is used up", 60, starts.count { it < starts.first() + hour })
        assertTrue("it carries on once the hour moves", starts.size > 100)
        // The exact sentence is pinned in FetchWarningsCopyTest; here the scheduler must produce it for the capped source, with that source's own path.
        assertTrue(w.sched.warnings.value.toString(), w.sched.warnings.value.any { it.startsWith("elements[") && it.contains("""was asked for data 60 times in the last hour, so fetching from it pauses until the oldest of those is an hour old.""") })
    }

    @Test fun theHourlyBudgetIsPerOrigin() {
        val w = World()
        w.sched.setSources((1..3).map { source("a$it", id = "a$it", every = min, n = it) } + listOf(source("b", id = "b", origin = "https://other.example", every = min, n = 9)))
        w.open(); w.run(hour - 1)
        val other = w.calls.filter { it.req.url.startsWith("https://other") }
        assertEquals("the other origin still fetches every minute", 60, other.size)
        assertTrue(w.calls.count { it.req.url.startsWith("https://ha") } <= 60)
    }

    // ---- backoff ----

    private fun gaps(w: World, n: Int): List<Long> {
        val out = mutableListOf<Long>()
        repeat(n) { i -> val at = w.calls[i].at; w.fail(i); w.advance(2 * hour); out += w.calls[i + 1].at - at }
        return out
    }

    @Test fun eachFailureDoublesTheIntervalThenHoldsAtEightTimes() {
        val w = World(); w.sched.setSources(listOf(source(every = 5 * min))); w.open()
        val got = mutableListOf<Long>()
        for (i in 0 until 6) {
            val at = w.calls.size - 1
            w.fail(at); val start = w.now
            var waited = 0L
            while (w.calls.size == at + 1) { w.advance(min); waited += min }
            got += waited
            assertTrue(w.now >= start)
        }
        assertEquals(listOf(10L, 20L, 40L, 40L, 40L, 40L), got.map { it / min })
    }

    @Test fun backoffIsCappedAtOneHourAndNeverBelowTheSourcesOwnInterval() {
        val w = World(); w.sched.setSources(listOf(source(every = 30 * min))); w.open()
        val got = mutableListOf<Long>()
        repeat(4) {
            val at = w.calls.size - 1; w.fail(at)
            var waited = 0L; while (w.calls.size == at + 1) { w.advance(min); waited += min }
            got += waited / min
        }
        assertEquals(listOf(60L, 60L, 60L, 60L), got)
        val s = World(); s.sched.setSources(listOf(source(every = 2 * hour))); s.open(); s.fail(0)
        s.advance(2 * hour - 1); assertEquals("an interval over an hour is never shortened", 1, s.calls.size)
    }

    @Test fun aSuccessOrAManualRefreshResetsTheLadder() {
        val w = World(); w.sched.setSources(listOf(source(every = 5 * min))); w.open()
        w.fail(0); w.advance(10 * min); w.fail(1); w.advance(20 * min)
        assertEquals(3, w.calls.size); w.ok(2)
        w.advance(5 * min); assertEquals("a success: back to every", 4, w.calls.size); w.fail(3)
        w.advance(10 * min); assertEquals(5, w.calls.size); w.fail(4)
        assertEquals(Reload.Started(1), w.sched.reload("w1")); assertEquals("the manual refresh starts at once", 6, w.calls.size); w.fail(5)
        w.advance(10 * min - 1); assertEquals("and the ladder restarted at x2", 6, w.calls.size); w.advance(1); assertEquals(7, w.calls.size)
    }

    @Test fun offlineMeansNoAttemptsAndNoGrowth() {
        val w = World(); w.sched.setSources(listOf(source(every = 5 * min))); w.open(); w.fail(0)
        w.sched.setGates(OPEN.copy(online = false)); w.advance(6 * hour); assertEquals(1, w.calls.size)
        w.open(); assertEquals("back online: the one due fetch", 2, w.calls.size)
        w.fail(1); w.advance(20 * min - 1); assertEquals("only real failures climbed the ladder (now x4)", 2, w.calls.size)
        w.advance(1); assertEquals(3, w.calls.size)
    }

    @Test fun aWaitRefundsTheStartOfTheRunThatWaitedNotTheOriginsNewest() {
        // Grace's repro: a starts at 0, b at 5000, a answers Wait at 6000. c (same origin, due all along) must not start until b's start is 5 s old.
        val w = World(); w.sched.setSources(listOf(source("a"), source("b"), source("c")))
        w.open(); assertEquals(1, w.calls.size)
        w.advance(5_000); assertEquals("b starts after the 5 s gap", 2, w.calls.size)
        w.advance(1_000)
        w.calls[0].done(Outcome.Wait(Waiting.SecretMissing, "w: needs a secret"))
        assertEquals("a's slot is free, but b started at 5000 so c waits for 10000", 2, w.calls.size)
        w.advance(3_999); assertEquals(2, w.calls.size)
        w.advance(1); assertEquals("c starts at b + 5 s", 3, w.calls.size)
        assertEquals(listOf(0L, 5_000L, 10_000L).map { it + 1_000_000L }, w.calls.map { it.at })
        assertEquals("c", w.calls[2].req.url.substringAfterLast('/'))
    }

    @Test fun aWaitRefundsOneStartFromTheHourlyCountAndOnlyItsOwn() {
        // Two sources on one origin: a starts (0), b starts (5000), a waits (6000). 1 start counted for the hour, b's.
        val w = World(); w.sched.setSources(listOf(source("a", every = min), source("b", every = min)))
        w.open(); w.advance(5_000)
        w.calls[0].done(Outcome.Wait(Waiting.SecretMissing, "w: needs a secret"))
        // b answers; a is waiting and never fetches again. Over the next hour b starts at most once a minute, a hour-long run never exceeds 60, and a's refund didn't free a second slot.
        w.ok(1)
        val starts = w.run(hour).filter { it > w.calls[1].at }
        assertTrue("b alone: about one a minute", starts.size in 55..60)
        assertTrue(w.calls.none { it.req.url.endsWith("/a") && it !== w.calls[0] })
    }

    @Test fun aWaitFromTheNewerRunFreesTheGapAndTheNewestHourlySlotNotTheOldestOnes() {
        // a starts at 0, b at 5000, and it is b (the NEWER run) that answers Wait at 6000. Its start goes, a's stays, so the gap is measured from a (0), and c may start at once.
        val w = World(); w.sched.setSources(listOf(source("a"), source("b"), source("c")))
        w.open(); w.advance(5_000); assertEquals(2, w.calls.size)
        w.advance(1_000)
        w.calls[1].done(Outcome.Wait(Waiting.SecretMissing, "w: needs a secret"))
        assertEquals("a's start is 6 s old, so c starts now; removing the OLDEST start would have held it until 10000", 3, w.calls.size)
        assertEquals(1_006_000L, w.calls[2].at)
        assertEquals("c", w.calls[2].req.url.substringAfterLast('/'))
    }

    @Test fun aWaitOnTheNewestHourlyStartLeavesTheOldestStartCountingUntilItsOwnHourIsUp() {
        // Three sources on one origin; the origin's 60th start answers Wait. Its start is refunded (59 count) and the FIRST start still expires an hour after it began.
        // Refunding the oldest instead would leave the newest and the 5 s start counting, one slot short an hour on.
        val w = World(); w.sched.setSources(listOf(source("a", every = 10 * hour), source("b", id = "w2", n = 1, every = 10 * hour), source("c", id = "w3", n = 2, every = 10 * hour)))
        val t0 = w.now
        w.open(); w.advance(5_000); w.ok(0); w.advance(5_000); assertEquals(3, w.calls.size); w.ok(1); w.ok(2)       // two in flight per origin at most, so a answers before c starts
        var n = 3
        while (n < 59) { w.advance(10_000); assertEquals(Reload.Started(1), w.sched.reload("w1")); w.ok(w.calls.size - 1); n++ }
        assertEquals(59, w.calls.size)
        w.advance(10_000); assertEquals(Reload.Started(1), w.sched.reload("w2")); assertEquals(60, w.calls.size)
        w.calls[59].done(Outcome.Wait(Waiting.SecretMissing, "w: needs a secret"))                 // the newest start is refunded: 59 counted
        w.advance(t0 + hour - w.now)                                                              // the very moment the first start (t0) is an hour old
        assertEquals("two slots now: 59 minus the expired first", Reload.Started(1), w.sched.reload("w1"))
        w.ok(w.calls.size - 1)
        assertEquals("and the second", Reload.Started(1), w.sched.reload("w3"))
    }

    @Test fun aCancelledOrInertFetchStaysOffTheHourlyCountAndTheGap() {
        // Gap: a starts at 0 and is cancelled at 1000; c (same origin) starts at once, not at 5000.
        val g = World(); g.sched.setSources(listOf(source("a"), source("c")))
        g.open(); assertEquals(1, g.calls.size)
        g.advance(1_000); g.calls[0].done(Outcome.Cancelled)
        assertEquals("the cancelled start doesn't hold the 5 s gap", 2, g.calls.size); assertEquals(1_001_000L, g.calls[1].at)
        val i = World(); i.sched.setSources(listOf(source("a"), source("c")))
        i.open(); i.advance(1_000); i.calls[0].done(Outcome.Inert)
        assertEquals("nor does an inert one", 2, i.calls.size); assertEquals(1_001_000L, i.calls[1].at)
        // Count: far more than 60 manual refreshes inside an hour, every one cancelled or inert, are never refused as AtCap.
        val w = World(); w.sched.setSources(listOf(source("a", every = 10 * hour))); w.open()
        w.calls[0].done(Outcome.Cancelled)
        repeat(100) { k ->
            w.advance(10_000)
            assertEquals("refresh ${k + 1} inside the hour", Reload.Started(1), w.sched.reload("w1"))
            w.calls.last().done(if (k % 2 == 0) Outcome.Cancelled else Outcome.Inert)
        }
        assertTrue("about 17 minutes of fake time, well inside one hour", w.now - 1_000_000L < hour)
        assertEquals(101, w.calls.size)
    }

    // ---- waiting sources ----

    @Test fun aRejectedOrWaitingSourceDoesNotFetchOrClimbTheLadderUntilUnblocked() {
        val w = World(); w.sched.setSources(listOf(source(every = min))); w.open()
        w.calls[0].done(Outcome.Rejected(listOf("a", "b"), listOf("w: a rejected", "w: b rejected")))
        assertEquals(listOf("w: a rejected", "w: b rejected"), w.sched.warnings.value)
        w.advance(3 * hour); assertEquals(1, w.calls.size); assertTrue(w.live.isEmpty())
        assertEquals(Reload.NothingToFetch, w.sched.reload("w1")); assertEquals(1, w.calls.size)
        w.sched.unblock(); assertEquals(2, w.calls.size)
        w.calls[1].done(Outcome.Wait(Waiting.NeedsOk, "w: waiting for your OK"))
        assertEquals(listOf("w: waiting for your OK"), w.sched.warnings.value)
        w.advance(hour); assertEquals(2, w.calls.size)
        w.sched.unblock(); w.ok(2); assertEquals(3, w.calls.size); assertTrue(w.sched.warnings.value.isEmpty())
        w.advance(min - 1); assertEquals("no backoff was added by waiting", 3, w.calls.size); w.advance(1); assertEquals(4, w.calls.size)
    }

    @Test fun aWaitIsNotCountedTowardTheHourlyBudgetOrTheGap() {
        val w = World(); w.sched.setSources(listOf(source(every = min)))
        w.open(); w.calls[0].done(Outcome.Wait(Waiting.SecretMissing, "w: needs a secret"))
        repeat(80) { w.sched.unblock(); w.calls.last().done(Outcome.Wait(Waiting.SecretMissing, "w: needs a secret")) }
        assertEquals(81, w.calls.size); assertEquals("every look was at the same moment", 1, w.calls.map { it.at }.toSet().size)
        assertTrue("no 5 s gap or hourly cap was used up by looking", w.sched.warnings.value.none { it.contains("asked for data 60 times") })
        w.sched.unblock(); assertEquals(82, w.calls.size); w.ok(81); assertTrue(w.sched.warnings.value.isEmpty())
    }

    // ---- manual refresh ----

    @Test fun manualRefreshRefetchesEverySourceOfTheCardNowAndIsLimitedToOnePerTenSeconds() {
        val w = World(); w.sched.setSources(listOf(source("a"), source("b"), source("c", id = "w2", n = 1)))
        w.open(); w.advance(5_000); w.ok(0); w.ok(1); w.advance(5_000); w.ok(2)
        val before = w.calls.size
        assertEquals(Reload.Started(2), w.sched.reload("w1"))
        assertEquals("both sources of w1 start at once, inside the 5 s gap, and w2 doesn't", before + 2, w.calls.size)
        assertEquals(setOf("a", "b"), w.calls.drop(before).map { it.req.url.substringAfterLast('/') }.toSet())
        w.ok(before); w.ok(before + 1)
        w.advance(9_999); assertEquals(Reload.TooSoon, w.sched.reload("w1")); assertEquals(before + 2, w.calls.size)
        assertEquals("another widget is not limited by it", Reload.Started(1), w.sched.reload("w2"))
        w.advance(1); assertEquals(Reload.Started(2), w.sched.reload("w1"))
    }

    @Test fun aManualRefreshStartsWithinASecondAndTheAnswerIsPublishedAtOnce() {
        val w = World(); w.sched.setSources(listOf(source("a"))); w.open(); w.ok(0, """{"v":1}"""); w.advance(2 * min)
        val t = w.now
        assertEquals(Reload.Started(1), w.sched.reload("w1"))
        assertTrue(w.calls.last().at - t < 1_000)
        w.ok(1, """{"v":2}""")
        assertEquals("""{"v":2}""", (w.sched.snapshots.value.getValue("w1").getValue("a") as JsonObject).getValue("v").let { (it as JsonPrimitive).content })
    }

    @Test fun tooSoonWinsOverAtCap() {
        val o = dev.nasawa.configlauncher.config.Origins.ofUrl("https://ha.example")!!
        val w = World(); w.sched.setSources((1..4).map { source("s$it", id = "w$it", every = min, n = it) } + listOf(source("x", id = "wx", n = 9, origin = "https://ha.example", every = 10 * hour)))
        w.open(); while (w.calls.size < 59) w.run(1_000)
        assertEquals(59, w.calls.size)
        assertEquals("the 60th start of the hour is this manual refresh", Reload.Started(1), w.sched.reload("wx"))
        assertEquals(60, w.calls.size); w.ok(59)
        // The origin is now at the cap, and the widget refreshed a moment ago: TooSoon is the answer, not AtCap.
        w.advance(2_000); assertEquals(Reload.TooSoon, w.sched.reload("wx"))
        w.advance(7_999); assertEquals(Reload.TooSoon, w.sched.reload("wx"))
        w.advance(1); assertEquals("ten seconds later the cap is the reason", Reload.AtCap(setOf(o)), w.sched.reload("wx"))
        assertEquals("nothing started", 60, w.calls.size)
    }

    @Test fun aManualRefreshCountsTowardTheSixtyAndIsRefusedAtTheCap() {
        val w = World(); w.sched.setSources((1..4).map { source("s$it", id = "w$it", every = min, n = it) } + listOf(source("x", id = "wx", n = 9, origin = "https://ha.example", every = 10 * hour)))
        w.open(); w.run(hour - 1)
        val cap = w.calls.count { w.now - it.at < hour }
        assertEquals(60, cap)
        val before = w.calls.size
        assertEquals(Reload.AtCap(setOf(dev.nasawa.configlauncher.config.Origins.ofUrl("https://ha.example")!!)), w.sched.reload("wx")); assertEquals("no request", before, w.calls.size)
        assertEquals("a refused refresh isn't counted against the widget's 10 s", Reload.AtCap(setOf(dev.nasawa.configlauncher.config.Origins.ofUrl("https://ha.example")!!)), w.sched.reload("wx"))
    }

    @Test fun aManualRefreshSkipsTheFiveSecondGapButNotTheTwoInFlightLimit() {
        val w = World(); w.sched.setSources(listOf(source("a", id = "w1"), source("b", id = "w1", n = 0, i = 1), source("c", id = "w2", n = 1)))
        w.open(); w.advance(5_000); w.ok(0); w.advance(5_000)
        w.ok(1); w.ok(2); assertEquals("a, b and c have each fetched once", 3, w.calls.size)
        // Both sources of w1 start now, one right after the other: no 5 s gap for a manual refresh.
        assertEquals(Reload.Started(2), w.sched.reload("w1")); assertEquals(5, w.calls.size)
        assertEquals(setOf(w.now), w.calls.drop(3).map { it.at }.toSet())
        // Two are in flight on the origin: a refresh of w2 is accepted but held, and starts the moment a slot is free, with no 5 s wait.
        assertEquals(Reload.Started(1), w.sched.reload("w2")); assertEquals("held: two in flight on the origin", 5, w.calls.size)
        w.ok(3); assertEquals(6, w.calls.size); assertEquals("https://ha.example/c", w.calls.last().req.url); assertEquals(w.now, w.calls.last().at)
    }

    @Test fun aManualRefreshWaitsForTheFourConnectionPool() {
        val w = World(); w.sched.setSources((1..5).map { source("s$it", id = "w$it", origin = "https://o$it.example", n = it) })
        w.open(); assertEquals(4, w.calls.size)
        assertEquals(Reload.Started(1), w.sched.reload("w5")); assertEquals("the pool of 4 is full", 4, w.calls.size)
        w.ok(0); assertEquals(5, w.calls.size); assertEquals("https://o5.example/s5", w.calls.last().req.url)
    }

    @Test fun theSixtiethFetchOfTheHourMayBeManualAndTheNextOneIsRefusedWithNoRequest() {
        val w = World(); w.sched.setSources(listOf(source("a", every = 10 * hour), source("b", id = "w2", every = 10 * hour, n = 1)))
        w.open(); w.ok(0); w.advance(5_000); w.ok(1)                       // 2 starts so far
        var n = 2
        while (n < 59) { w.advance(10_000); assertEquals(Reload.Started(1), w.sched.reload("w1")); w.ok(w.calls.size - 1); n++ }
        assertEquals(59, w.calls.size)
        w.advance(10_000); assertEquals("the 60th is allowed", Reload.Started(1), w.sched.reload("w2")); assertEquals(60, w.calls.size); w.ok(59)
        w.advance(10_000); val origin = dev.nasawa.configlauncher.config.Origins.ofUrl("https://ha.example")!!
        assertEquals("the 61st is refused", Reload.AtCap(setOf(origin)), w.sched.reload("w1")); assertEquals("and sends nothing", 60, w.calls.size)
        assertEquals(Reload.AtCap(setOf(origin)), w.sched.reload("w2")); assertEquals(60, w.calls.size)
    }

    @Test fun aManualRefreshDoesNotStartASourceThatIsAlreadyInFlight() {
        val w = World(); w.sched.setSources(listOf(source("a"))); w.open()
        assertEquals(Reload.NothingToFetch, w.sched.reload("w1")); assertEquals(1, w.calls.size)
    }

    // ---- answers: redraw only on change, warnings ----

    @Test fun anIdenticalAnswerDoesNotChangeTheSnapshots() {
        val w = World(); w.sched.setSources(listOf(source(every = min))); w.open(); w.ok(0, """{"v":1}""")
        val first = w.sched.snapshots.value
        w.advance(min); w.ok(1, """{"v":1}""")
        assertSame("same body, no new value to recompose", first, w.sched.snapshots.value)
        w.advance(min); w.ok(2, """{"v":2}""")
        assertNotSame(first, w.sched.snapshots.value)
    }

    @Test fun aFailureKeepsTheLastGoodSnapshotAndItsWarningClearsOnSuccess() {
        val w = World(); w.sched.setSources(listOf(source(every = min))); w.open(); w.ok(0)
        val good = w.sched.snapshots.value
        w.advance(min); w.fail(1)
        assertSame(good, w.sched.snapshots.value); assertEquals(listOf("elements[0].data.sources[0]: down"), w.sched.warnings.value)
        w.advance(2 * min); w.ok(2); assertTrue(w.sched.warnings.value.isEmpty())
    }

    @Test fun aFailureUsesTheKeptTailWhenASnapshotIsInMemoryAndTheNoLastGoodTailAfterARestart() {
        val path = "elements[0].data.sources[0]"; val origin = "https://ha.example"
        // SourceFetcher emits the kept-tail sentence; the scheduler swaps it from the in-memory snapshot.
        val fromFetcher = FetchWarnings.tlsFailed(path, origin)
        fun failTls(w: World, i: Int) = w.calls[i].done(Outcome.Failed(Failure.Tls, fromFetcher))

        val withSnap = World(); withSnap.sched.setSources(listOf(source(every = min))); withSnap.open(); withSnap.ok(0)
        withSnap.advance(min); failTls(withSnap, 1)
        assertEquals(listOf(FetchWarnings.tlsFailed(path, origin, hasLastGood = true)), withSnap.sched.warnings.value)

        val afterRestart = World(); afterRestart.sched.setSources(listOf(source())); afterRestart.open()
        failTls(afterRestart, 0)
        assertEquals(listOf(FetchWarnings.tlsFailed(path, origin, hasLastGood = false)), afterRestart.sched.warnings.value)
        assertTrue("a new scheduler has no snapshot from the earlier one", afterRestart.sched.snapshots.value.isEmpty())
    }

    // ---- #369 RW-9b: when each answer finished (the `as of` fallback), and nothing kept across a restart ----

    private fun times(w: World) = w.sched.fetchedAt.value["w1"].orEmpty()

    @Test fun everyGoodAnswerRecordsWhenItFinishedAnIdenticalBodyTooAndAFailureKeepsTheOldTime() {
        val w = World(); w.sched.setSources(listOf(source(every = min))); w.open()
        assertTrue("nothing before the first answer", w.sched.fetchedAt.value.isEmpty())
        w.advance(5_000); w.ok(0, """{"v":1}""")
        assertEquals(mapOf("usage" to 1_005_000L), times(w))
        val snaps = w.sched.snapshots.value
        w.advance(min); w.ok(1, """{"v":1}""")                      // the same body: no new snapshot, but the source is fresh again
        assertSame(snaps, w.sched.snapshots.value)
        assertEquals("the time moved though the body did not", w.now, times(w).getValue("usage"))
        val good = times(w).getValue("usage")
        w.advance(min); w.fail(2)
        assertEquals("a failure leaves the last good time alone", good, times(w).getValue("usage"))
        w.advance(10 * min); w.ok(3, """{"v":2}""")
        assertEquals(w.now, times(w).getValue("usage"))
    }

    @Test fun theTimeIsPerSourceAndGoesWithARemovedSource() {
        val w = World(); w.sched.setSources(listOf(source("a"), source("b", origin = "https://other.example"))); w.open()
        w.ok(0); w.advance(1_000); w.ok(1)
        assertEquals(setOf("a", "b"), times(w).keys)
        assertTrue(times(w).getValue("b") > times(w).getValue("a"))
        w.sched.setSources(listOf(source("a")))
        assertEquals(setOf("a"), times(w).keys)
        w.sched.setSources(emptyList())
        assertTrue(w.sched.fetchedAt.value.isEmpty())
    }

    @Test fun belowLevelSevenNoTimeIsRecorded() {
        val w = World(level = 6); w.sched.setSources(listOf(source())); w.open()
        assertTrue(w.calls.isEmpty()); assertTrue(w.sched.fetchedAt.value.isEmpty())
    }

    @Test fun afterARestartTheCacheIsEmptyAndTheFirstGlanceFetchesAtOnce() {
        // The last good answers live in memory only (authenticated data never goes to disk). A new process is a new scheduler: nothing to show, so it fetches the moment home is open.
        val before = World(); before.sched.setSources(listOf(source("a"), source("b", origin = "https://other.example"))); before.open(); before.ok(0); before.ok(1)
        assertFalse(before.sched.snapshots.value.isEmpty())
        val after = World().also { it.now = before.now + 3 * hour }
        after.sched.setSources(listOf(source("a"), source("b", origin = "https://other.example")))
        assertTrue("empty cache", after.sched.snapshots.value.isEmpty() && after.sched.fetchedAt.value.isEmpty())
        assertTrue("no timer and no fetch before home is open", after.calls.isEmpty() && after.live.isEmpty())
        val glance = after.now
        after.open()
        assertEquals("one fetch per source at once, with no wait for a tick or jitter", listOf(glance, glance), after.calls.map { it.at })
        after.ok(0); after.ok(1)
        assertEquals(setOf("usage".let { "a" }, "b"), after.sched.snapshots.value.getValue("w1").keys)
    }

    @Test fun theSchedulerWritesNothingToDisk() {
        val src = java.io.File(System.getProperty("repoRoot")!!, "app/src/main/java/dev/nasawa/configlauncher/fetch/RefreshScheduler.kt").readLines().map { it.substringBefore("//") }
            .filterNot { it.trimStart().startsWith("*") || it.trimStart().startsWith("/**") }.joinToString("\n")
        for (w in listOf("java.io", "java.nio", "File(", "filesDir", "cacheDir", "SharedPreferences", "DataStore", "openFileOutput", "writeText", "writeBytes", "FileOutputStream", "Room", "SQLite")) assertFalse("RefreshScheduler must not use $w", src.contains(w))
    }

    @Test fun aSourceThatWasEditedStartsOverAndOneThatWasNotKeepsItsTimerAndAnswer() {
        val w = World(); w.sched.setSources(listOf(source("a"), source("b", id = "w2", n = 1, origin = "https://other.example"))); w.open(); w.ok(0); w.ok(1)
        w.advance(5 * min)
        w.sched.setSources(listOf(source("a"), source("b", id = "w2", n = 1, origin = "https://other.example")))
        assertEquals("unchanged: no new fetch, still the last answer", 2, w.calls.size); assertEquals(setOf("w1", "w2"), w.sched.snapshots.value.keys)
        w.sched.setSources(listOf(source("a", every = 30 * min)))
        assertEquals("every is not request identity: no early fetch", 2, w.calls.size); assertEquals("a removed source's answer goes", setOf("w1"), w.sched.snapshots.value.keys)
        w.sched.setSources(listOf(source("a", every = 30 * min, origin = "https://third.example")))
        assertEquals("a new url is fetched again at once", 3, w.calls.size)
    }

    @Test fun aRemovedSourcesLateAnswerIsDropped() {
        val w = World(); w.sched.setSources(listOf(source("a"))); w.open()
        w.sched.setSources(emptyList()); w.ok(0)
        assertTrue(w.sched.snapshots.value.isEmpty()); w.advance(hour); assertEquals(1, w.calls.size)
    }

    @Test fun aStarterThatThrowsIsAFailureNotACrash() {
        var n = 0
        val sched = RefreshScheduler({ _, _ -> n++; error("boom") }, { _, _ -> {} }, { 0L }, featureLevel = 7)
        sched.setSources(listOf(source())); sched.setGates(OPEN)
        assertEquals(1, n)
    }

    // ---- #369 RW-9b: a source that has never had a good answer ----

    @Test fun aSourceIsNeverGoodOnlyOnceItsFirstAttemptHasFailedAndAGoodAnswerClearsIt() {
        val w = World(); w.sched.setSources(listOf(source(every = min))); w.open()
        assertTrue("the first attempt is still running: not stale", w.sched.neverGood.value.isEmpty())
        w.fail(0)
        assertEquals(mapOf("w1" to setOf("usage")), w.sched.neverGood.value)
        w.advance(2 * min); w.ok(1)
        assertTrue("a good answer takes it out", w.sched.neverGood.value.isEmpty())
        w.advance(min); w.fail(2)
        assertTrue("a failure after a good answer keeps the last good data, so it is not never-good", w.sched.neverGood.value.isEmpty())
    }

    @Test fun anAttemptThatThrowsOrIsRefusedACredentialCountsButAWaitingSourceMadeNoAttempt() {
        val thrown = RefreshScheduler({ _, _ -> error("boom") }, { _, _ -> {} }, { 0L }, featureLevel = 7)
        thrown.setSources(listOf(source())); thrown.setGates(OPEN)
        assertEquals(mapOf("w1" to setOf("usage")), thrown.neverGood.value)
        val w = World(); w.sched.setSources(listOf(source())); w.open()
        w.calls[0].done(Outcome.Wait(Waiting.SecretMissing, "elements[0].data.sources[0]: needs a secret"))
        assertTrue("waiting for a secret or an OK: nothing was tried", w.sched.neverGood.value.isEmpty())
        w.sched.unblock()
        w.calls[1].done(Outcome.Rejected(listOf("ha"), listOf("elements[0].data.sources[0]: the server refused the secret")))
        assertEquals("a 401 or 403 is an attempt that failed", mapOf("w1" to setOf("usage")), w.sched.neverGood.value)
    }

    @Test fun neverGoodIsPerSourceAndGoesWithARemovedOrReaddressedSource() {
        val w = World(); w.sched.setSources(listOf(source("a"), source("b", origin = "https://other.example"))); w.open()
        w.fail(0); w.ok(1)
        assertEquals(mapOf("w1" to setOf("a")), w.sched.neverGood.value)
        // a new address starts the mark over: the new source has made no attempt yet
        w.sched.setSources(listOf(source("a", origin = "https://third.example"), source("b", origin = "https://other.example")))
        assertTrue(w.sched.neverGood.value.isEmpty())
        w.calls.last().done(Outcome.Failed(Failure.Unreachable, "elements[0].data.sources[0]: down"))
        assertEquals(mapOf("w1" to setOf("a")), w.sched.neverGood.value)
        w.sched.setSources(listOf(source("b", origin = "https://other.example")))
        assertTrue("a removed source takes its mark", w.sched.neverGood.value.isEmpty())
    }

    @Test fun belowLevelSevenNothingIsNeverGood() {
        val w = World(level = 6); w.sched.setSources(listOf(source())); w.open()
        assertTrue(w.sched.neverGood.value.isEmpty())
    }

    // ---- #369 RW-9b ruling 2: the last good answer belongs to the address and credentials it came from ----

    private fun edited(s: Source, url: String = s.request.url, headers: Map<String, String> = s.request.headers,
                       auth: List<dev.nasawa.configlauncher.secrets.AuthPlacement.Auth> = s.request.auth, approved: Set<String> = s.request.approvedOrigins,
                       secrets: ByteArray = s.request.secretFingerprint): Source =
        Source(s.name, s.page, s.everyMs, s.sourcePath, SourceRequest(s.request.elementIndex, s.request.elementId, s.request.widget, s.request.sourceIndex, url, headers, auth, approved, secrets))

    @Test fun aNewUrlHeadersAuthOrApprovedOriginDropsTheLastGoodAnswerAndItsTimeAtOnce() {
        val base = source(every = 15 * min)
        val bearer = listOf(dev.nasawa.configlauncher.secrets.AuthPlacement.Auth("ha", "bearer"))
        val cases = mapOf<String, (Source) -> Source>(
            "a.example to b.example" to { s -> edited(s, url = "https://b.example/usage", approved = setOf("https://b.example")) },
            "the path" to { s -> edited(s, url = "https://ha.example/other") },
            "a header" to { s -> edited(s, headers = mapOf("X-A" to "1")) },
            "auth" to { s -> edited(s, auth = bearer) },
            "approved origins" to { s -> edited(s, approved = setOf("https://ha.example", "https://cdn.example")) },
        )
        for ((name, edit) in cases) {
            val w = World(); w.sched.setSources(listOf(base)); w.open(); w.ok(0)
            assertTrue(name, w.sched.snapshots.value.isNotEmpty() && w.sched.fetchedAt.value.isNotEmpty())
            w.sched.setSources(listOf(edit(base)))
            // nothing has answered under the new address yet: the old site's data is gone already, not when the new fetch ends
            assertTrue("$name: no answer under the new address", w.sched.snapshots.value.isEmpty())
            assertTrue("$name: no time either", w.sched.fetchedAt.value.isEmpty())
            w.advance(5_000)                                  // the origin gap, for the edits that keep the origin
            assertEquals("$name: fetched again", 2, w.calls.size)
            w.ok(1, """{"v":2}""")
            assertEquals(name, 1, w.sched.snapshots.value.getValue("w1").size)
        }
    }

    @Test fun aLateAnswerFromTheOldAddressIsNotPublishedUnderTheNewOne() {
        val base = source(every = 15 * min); val w = World(); w.sched.setSources(listOf(base)); w.open()
        w.sched.setSources(listOf(edited(base, url = "https://b.example/usage", approved = setOf("https://b.example"))))
        w.ok(0, """{"v":"from a"}""")
        assertTrue(w.sched.snapshots.value.isEmpty() && w.sched.fetchedAt.value.isEmpty())
    }

    @Test fun anEditThatKeepsTheIdentityKeepsTheLastGoodAnswerAndItsTime() {
        val base = source(every = 15 * min); val w = World(); w.sched.setSources(listOf(base)); w.open(); w.ok(0)
        val snaps = w.sched.snapshots.value; val at = w.sched.fetchedAt.value
        w.sched.setSources(listOf(Source(base.name, base.page, 30 * min, base.sourcePath, base.request)))     // only `every` changed
        assertSame(snaps, w.sched.snapshots.value); assertSame(at, w.sched.fetchedAt.value)
    }

    @Test fun reEnteringASecretKeepsTheLastGoodAnswerBecauseOnlyTheDeclarationIsCompared() {
        // Last-good identity is the auth DECLARATION (secret ref, how, header or query name). Resolved values are not in that key, so unblock() keeps the last answer.
        val auth = { listOf(dev.nasawa.configlauncher.secrets.AuthPlacement.Auth("ha", "header", "X-Token"), dev.nasawa.configlauncher.secrets.AuthPlacement.Auth("k", "query", "key")) }
        val base = source(every = 15 * min).let { edited(it, auth = auth(), headers = mapOf("Accept" to "application/json")) }
        val w = World(); w.sched.setSources(listOf(base)); w.open(); w.ok(0)
        val snaps = w.sched.snapshots.value; val at = w.sched.fetchedAt.value
        // the user re-enters (or replaces) the secret: home calls unblock(); nothing is dropped and nothing is fetched early
        w.sched.unblock()
        assertSame(snaps, w.sched.snapshots.value); assertSame(at, w.sched.fetchedAt.value); assertEquals(1, w.calls.size)
        // and a file reload that rebuilds the very same declaration, as new objects, keeps it too
        w.sched.setSources(listOf(edited(source(every = 15 * min), auth = auth(), headers = mapOf("Accept" to "application/json"))))
        assertSame(snaps, w.sched.snapshots.value); assertSame(at, w.sched.fetchedAt.value)
        // a different declaration does drop it: another secret ref, another header name, another way
        for ((name, a) in mapOf("secret ref" to listOf(dev.nasawa.configlauncher.secrets.AuthPlacement.Auth("ha2", "header", "X-Token"), auth()[1]),
            "header name" to listOf(dev.nasawa.configlauncher.secrets.AuthPlacement.Auth("ha", "header", "X-Other"), auth()[1]),
            "how" to listOf(dev.nasawa.configlauncher.secrets.AuthPlacement.Auth("ha", "bearer"), auth()[1]))) {
            val x = World(); x.sched.setSources(listOf(base)); x.open(); x.ok(0)
            x.sched.setSources(listOf(edited(source(every = 15 * min), auth = a, headers = mapOf("Accept" to "application/json"))))
            assertTrue(name, x.sched.snapshots.value.isEmpty() && x.sched.fetchedAt.value.isEmpty())
        }
    }

    @Test fun theNeverGoodMarkAndAnOldAnswerBothResetWhenTheIdentityChanges() {
        val base = source(every = 15 * min); val w = World(); w.sched.setSources(listOf(base)); w.open(); w.fail(0)
        assertFalse(w.sched.neverGood.value.isEmpty())
        w.sched.setSources(listOf(edited(base, url = "https://b.example/usage", approved = setOf("https://b.example"))))
        assertTrue(w.sched.neverGood.value.isEmpty())
    }

    // ---- the 60 s floor is keyed on request identity, not Source.sameAs as a whole ----

    /** Past the 5 s origin gap, still well under the 60 s floor and the source's `every`. */
    private fun floorWorld(s: Source = source()): World {
        val w = World(); w.sched.setSources(listOf(s)); w.open(); w.ok(0); w.advance(10_000); return w
    }

    @Test fun aMovedElementKeepsTheFloor() {
        val w = floorWorld(source(n = 0))
        w.sched.setSources(listOf(source(n = 5)))
        assertEquals("elementIndex is not request identity: no early fetch", 1, w.calls.size)
    }

    @Test fun aReshuffledLayoutKeepsTheFloor() {
        val a = source("a", id = "w1", n = 0)
        val b = source("b", id = "w2", n = 1, origin = "https://other.example")
        val w = World(); w.sched.setSources(listOf(a, b)); w.open(); w.ok(0); w.ok(1); w.advance(10_000)
        w.sched.setSources(listOf(
            source("b", id = "w2", n = 0, origin = "https://other.example"),
            source("a", id = "w1", n = 1),
        ))
        assertEquals("a reshuffled layout does not refetch early", 2, w.calls.size)
    }

    @Test fun aSourcePathChangeWithTheSameRequestKeepsTheFloor() {
        val w = floorWorld(source())
        w.sched.setSources(listOf(source(path = "elements[9].data.sources[0]")))
        assertEquals("sourcePath is not request identity: no early fetch", 1, w.calls.size)
    }

    @Test fun pageWidgetSourceIndexAndEveryAreNotRequestIdentity() {
        val w = floorWorld(source(i = 0, every = 15 * min, path = "fixed"))
        w.sched.setSources(listOf(source(i = 2, every = 30 * min, path = "fixed")))
        assertEquals("sourceIndex and every are not request identity", 1, w.calls.size)
        val s = source(i = 2, every = 30 * min, path = "fixed")
        val renamed = Source(s.name, s.page, s.everyMs, s.sourcePath,
            SourceRequest(s.request.elementIndex, s.request.elementId, "New title", s.request.sourceIndex, s.request.url, s.request.headers, s.request.auth, s.request.approvedOrigins, s.request.secretFingerprint))
        w.sched.setSources(listOf(renamed))
        assertEquals("widget title is not request identity", 1, w.calls.size)
        w.sched.setSources(listOf(Source(renamed.name, "desk", renamed.everyMs, renamed.sourcePath, renamed.request)))
        assertEquals("an off-page source is not fetched now", 1, w.calls.size)
        w.open("desk")
        assertEquals("page is not request identity: settling the new page does not fetch early", 1, w.calls.size)
    }

    @Test fun aNewUrlHeaderAuthOriginOrSecretResetsTheFloor() {
        val auth = listOf(dev.nasawa.configlauncher.secrets.AuthPlacement.Auth("ha", "bearer"))
        val base = source(headers = mapOf("X-A" to "1"), auth = auth, secrets = byteArrayOf(1, 2, 3))
        val cases = mapOf(
            "url" to source(origin = "https://b.example", headers = mapOf("X-A" to "1"), auth = auth, secrets = byteArrayOf(1, 2, 3)),
            "header" to source(headers = mapOf("X-A" to "2"), auth = auth, secrets = byteArrayOf(1, 2, 3)),
            "auth" to source(headers = mapOf("X-A" to "1"), auth = listOf(dev.nasawa.configlauncher.secrets.AuthPlacement.Auth("other", "bearer")), secrets = byteArrayOf(1, 2, 3)),
            "origin" to source(headers = mapOf("X-A" to "1"), auth = auth, approved = setOf("https://ha.example", "https://cdn.example"), secrets = byteArrayOf(1, 2, 3)),
            "secret" to source(headers = mapOf("X-A" to "1"), auth = auth, secrets = byteArrayOf(4, 5, 6)),
        )
        for ((name, next) in cases) {
            val w = floorWorld(base)
            val snaps = w.sched.snapshots.value
            w.sched.setSources(listOf(next))
            assertEquals("$name: a request-identity change fetches again at once", 2, w.calls.size)
            if (name == "secret") {
                assertSame("a new secret value keeps the last good answer until the new fetch ends", snaps, w.sched.snapshots.value)
                w.ok(1)
                assertSame("an identical body after a secret change must not republish", snaps, w.sched.snapshots.value)
            } else assertTrue("$name: a declaration change drops the last good answer", w.sched.snapshots.value.isEmpty())
        }
    }

    @Test fun theSameSecretFingerprintAsANewArrayKeepsTheFloor() {
        val w = floorWorld(source(secrets = byteArrayOf(1, 2, 3)))
        w.sched.setSources(listOf(source(secrets = byteArrayOf(1, 2, 3))))
        assertEquals("fingerprint is compared by content, not by reference", 1, w.calls.size)
    }

    @Test fun sourceRequestToStringDoesNotIncludeTheSecretFingerprint() {
        val a = SourceRequest(0, "w1", "w1", 0, "https://ha.example/x", emptyMap(), emptyList(), setOf("https://ha.example"), byteArrayOf(1, 2, 3))
        val b = SourceRequest(0, "w1", "w1", 0, "https://ha.example/x", emptyMap(), emptyList(), setOf("https://ha.example"), byteArrayOf(9, 9, 9))
        assertEquals("SourceRequest(w1[0])", a.toString())
        assertEquals("two fingerprints must not appear in toString", a.toString(), b.toString())
        assertFalse(a.toString().contains("1") && a.toString().contains("2") && a.toString().contains("3"))
    }

    @Test fun cuttingEveryTakesEffectAtLastFetchPlusTheNewEvery() {
        val w = World(); w.sched.setSources(listOf(source(every = 15 * min))); w.open(); w.ok(0)
        w.advance(5 * min)
        w.sched.setSources(listOf(source(every = min)))
        assertEquals("already past last fetch + 1 min and the 60 s floor: fetch now", 2, w.calls.size)

        val z = World(); z.sched.setSources(listOf(source(every = 15 * min))); z.open(); z.ok(0)
        z.advance(10_000)
        z.sched.setSources(listOf(source(every = min)))
        assertEquals("still inside the new interval: no fetch yet", 1, z.calls.size)
        z.advance(min - 10_000 - 1); assertEquals(1, z.calls.size)
        z.advance(1); assertEquals("due at last fetch + the new every", 2, z.calls.size)
    }

    @Test fun aLongerEveryTakesEffectFromTheLastFetchStraightAway() {
        val w = World(); w.sched.setSources(listOf(source(every = min))); w.open(); w.ok(0)
        w.advance(10_000)
        w.sched.setSources(listOf(source(every = 15 * min)))
        assertEquals("a longer every does not fetch early", 1, w.calls.size)
        w.advance(15 * min - 10_000 - 1); assertEquals(1, w.calls.size)
        w.advance(1); assertEquals("due at last fetch + the new every", 2, w.calls.size)
    }

    @Test fun anEveryChangeIsNeverDueInsideTheSixtySecondFloor() {
        val w = World(); w.sched.setSources(listOf(source(every = 15 * min))); w.open(); w.ok(0)
        w.advance(5_000)
        w.sched.setSources(listOf(source(every = 5_000)))
        assertEquals("5 s every is raised to the 60 s floor", 1, w.calls.size)
        w.advance(min - 5_000 - 1); assertEquals(1, w.calls.size)
        w.advance(1); assertEquals("due at last fetch + 60 s", 2, w.calls.size)
    }

    @Test fun headerOrderIsNotRequestIdentity() {
        val a = linkedMapOf("X-A" to "1", "X-B" to "2")
        val b = linkedMapOf("X-B" to "2", "X-A" to "1")
        val w = floorWorld(source(headers = a))
        val snaps = w.sched.snapshots.value
        w.sched.setSources(listOf(source(headers = b)))
        assertEquals("header map order is not significant", 1, w.calls.size)
        assertSame(snaps, w.sched.snapshots.value)
    }

    @Test fun headerNamesAreComparedCaseInsensitively() {
        val w = floorWorld(source(headers = mapOf("X-Api" to "1")))
        val snaps = w.sched.snapshots.value
        w.sched.setSources(listOf(source(headers = mapOf("x-api" to "1"))))
        assertEquals("X-Api and x-api are the same identity: no early fetch", 1, w.calls.size)
        assertSame("and the last good answer is kept", snaps, w.sched.snapshots.value)
        w.sched.setSources(listOf(source(headers = mapOf("x-api" to "2"))))
        assertEquals("a different value is a new identity", 2, w.calls.size)
        assertTrue(w.sched.snapshots.value.isEmpty())
    }

    @Test fun twoCardsWithTheSameRequestKeepIndependentFloors() {
        val a = source("usage", id = "w1", n = 0)
        val b = source("usage", id = "w2", n = 1)
        assertEquals(a.request.url, b.request.url)
        val w = World(); w.sched.setSources(listOf(a, b)); w.open()
        assertEquals("the 5 s per-origin gap holds the second card", 1, w.calls.size)
        w.ok(0); w.advance(5_000)
        assertEquals(2, w.calls.size); w.ok(1)
        w.advance(10_000)
        w.sched.setSources(listOf(a))
        assertEquals("removing one card does not refetch the other", 2, w.calls.size)
        assertTrue(w.sched.snapshots.value.containsKey("w1"))
        assertFalse(w.sched.snapshots.value.containsKey("w2"))
        w.sched.setSources(listOf(a, b))
        assertEquals("re-adding the removed card starts a new state and fetches", 3, w.calls.size)
        w.advance(5 * min)
        assertEquals("the remaining card keeps its timer", 3, w.calls.size)
    }

    // ---- no background execution ----

    @Test fun noMainSourceFileSchedulesAnAlarmJobWorkServiceOrWakeLock() {
        // The whole main source set, ConfigLauncherApp.kt and the manifest included. The one allowed use is reading the next alarm for `{nextAlarm}` (AmbientSources.kt:
        // `AlarmManager.getNextAlarmClock` and its changed broadcast); nothing schedules or sets one.
        val root = java.io.File(System.getProperty("repoRoot")!!, "app/src/main")
        val files = root.walkTopDown().filter { it.isFile && (it.extension == "kt" || it.extension == "java") }.toList()
        assertTrue("walked the whole source set, not a few files", files.size > 100 && files.any { it.name == "ConfigLauncherApp.kt" } && files.any { it.name == "RefreshScheduler.kt" } && files.any { it.name == "MainActivity.kt" })
        val words = listOf("AlarmManager", "ALARM_SERVICE", "JobScheduler", "WorkManager", "WorkRequest", "JobService", "startForeground", "ForegroundService", ": Service(", "extends Service", "startService",
            "bindService", "PendingIntent", "WakeLock", "setExact", "setAlarmClock", "setInexactRepeating", "setRepeating", "setWindow(", "SCHEDULE_EXACT_ALARM", "USE_EXACT_ALARM")
        val readOnlyAlarm = listOf("import android.app.AlarmManager", "AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED", "getSystemService(AlarmManager::class.java)?.nextAlarmClock")
        val hits = mutableListOf<String>()
        for (f in files) {
            var inBlock = false
            val scan = CodeScan()
            f.readLines().forEachIndexed { i, raw ->
                var line = raw
                if (inBlock) { if ("*/" in line) { inBlock = false; line = line.substringAfter("*/") } else line = "" }
                while ("/*" in line) { val rest = line.substringAfter("/*"); if ("*/" in rest) line = line.substringBefore("/*") + rest.substringAfter("*/") else { line = line.substringBefore("/*"); inBlock = true } }
                line = scan.code(line)
                for (w in words) if (line.contains(w)) {
                    val allowed = w == "AlarmManager" && f.name == "AmbientSources.kt" && readOnlyAlarm.any { line.contains(it) }
                    if (!allowed) hits += "${f.relativeTo(root)}:${i + 1}: $w"
                }
            }
        }
        assertEquals(emptyList<String>(), hits)
        val manifest = java.io.File(root, "AndroidManifest.xml").readText()
        for (w in listOf("<service", "WAKE_LOCK", "SCHEDULE_EXACT_ALARM", "USE_EXACT_ALARM", "RECEIVE_BOOT_COMPLETED", "FOREGROUND_SERVICE")) assertFalse("manifest has $w", manifest.contains(w))
        assertEquals("the one receiver is the existing debug reload broadcast", 1, "<receiver".toRegex().findAll(manifest).count()); assertTrue(manifest.contains(".ReloadReceiver"))
    }

    @Test fun theSchedulerCodeHasNoAlarmJobWorkManagerOrServiceAndNoRealClockOrThread() {
        val root = java.io.File(System.getProperty("repoRoot")!!, "app/src/main/java/dev/nasawa/configlauncher/fetch")
        val files = listOf("RefreshScheduler.kt", "SourcePlan.kt", "RefreshGates.kt").map { java.io.File(root, it) } + java.io.File(root, "../ui/AndroidRefreshPlatform.kt")
        assertTrue(files.all { it.isFile })
        val hits = mutableListOf<String>()
        for (f in files) CodeScan().let { scan -> f.readLines().forEachIndexed { i, raw ->
            val line = scan.code(raw).let { if (it.trimStart().startsWith("*") || it.trimStart().startsWith("/**")) "" else it }
            for (w in listOf("AlarmManager", "JobScheduler", "WorkManager", "JobService", "startForeground", ": Service(", "startService", "bindService", "extends Service", "PendingIntent", "WakeLock", "setExact", "setAlarmClock")) if (line.contains(w)) hits += "${f.name}:${i + 1}: $w"
        } }
        assertEquals(emptyList<String>(), hits)
        val manifest = java.io.File(System.getProperty("repoRoot")!!, "app/src/main/AndroidManifest.xml").readText()
        assertFalse(manifest.contains("<service")); assertFalse(manifest.contains("WAKE_LOCK")); assertFalse(manifest.contains("SCHEDULE_EXACT_ALARM")); assertFalse(manifest.contains("RECEIVE_BOOT_COMPLETED"))
    }
}

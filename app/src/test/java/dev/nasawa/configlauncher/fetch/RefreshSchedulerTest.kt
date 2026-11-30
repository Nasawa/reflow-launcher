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
        fun source(name: String = "usage", id: String = "w1", origin: String = "https://ha.example", every: Long = 15 * 60_000L, page: String = "home", n: Int = 0, i: Int = 0) =
            Source(name, page, every, "elements[$n].data.sources[$i]", SourceRequest(n, id, id, i, "$origin/$name", emptyMap(), emptyList(), setOf(origin)))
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

    @Test fun aSourceThatWasEditedStartsOverAndOneThatWasNotKeepsItsTimerAndAnswer() {
        val w = World(); w.sched.setSources(listOf(source("a"), source("b", id = "w2", n = 1, origin = "https://other.example"))); w.open(); w.ok(0); w.ok(1)
        w.advance(5 * min)
        w.sched.setSources(listOf(source("a"), source("b", id = "w2", n = 1, origin = "https://other.example")))
        assertEquals("unchanged: no new fetch, still the last answer", 2, w.calls.size); assertEquals(setOf("w1", "w2"), w.sched.snapshots.value.keys)
        w.sched.setSources(listOf(source("a", every = 30 * min)))
        assertEquals("an edited source is fetched again at once", 3, w.calls.size); assertEquals("a removed source's answer goes", setOf("w1"), w.sched.snapshots.value.keys)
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
            f.readLines().forEachIndexed { i, raw ->
                var line = raw
                if (inBlock) { if ("*/" in line) { inBlock = false; line = line.substringAfter("*/") } else line = "" }
                while ("/*" in line) { val rest = line.substringAfter("/*"); if ("*/" in rest) line = line.substringBefore("/*") + rest.substringAfter("*/") else { line = line.substringBefore("/*"); inBlock = true } }
                line = line.substringBefore("//")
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
        for (f in files) f.readLines().forEachIndexed { i, raw ->
            val line = raw.substringBefore("//").let { if (it.trimStart().startsWith("*") || it.trimStart().startsWith("/**")) "" else it }
            for (w in listOf("AlarmManager", "JobScheduler", "WorkManager", "JobService", "startForeground", ": Service(", "startService", "bindService", "extends Service", "PendingIntent", "WakeLock", "setExact", "setAlarmClock")) if (line.contains(w)) hits += "${f.name}:${i + 1}: $w"
        }
        assertEquals(emptyList<String>(), hits)
        val manifest = java.io.File(System.getProperty("repoRoot")!!, "app/src/main/AndroidManifest.xml").readText()
        assertFalse(manifest.contains("<service")); assertFalse(manifest.contains("WAKE_LOCK")); assertFalse(manifest.contains("SCHEDULE_EXACT_ALARM")); assertFalse(manifest.contains("RECEIVE_BOOT_COMPLETED"))
    }
}

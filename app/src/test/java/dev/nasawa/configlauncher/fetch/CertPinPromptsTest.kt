package dev.nasawa.configlauncher.fetch

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** #371 TOFU M4 (§6, §8.7): FIFO queue, exact shown fingerprint pinning, Don't trust, detail reopen, and post-Allow follow-on. */
class CertPinPromptsTest {
    @get:Rule val tmp = TemporaryFolder()

    private val fp1 = "A1".repeat(32)
    private val fp2 = "B2".repeat(32)
    private val fp3 = "C3".repeat(32)
    private val o1 = "https://ha.example.com:8123"
    private val o2 = "https://status.example.com:443"

    private var unblocks = 0
    private val pins by lazy { CertPins(tmp.newFolder(), clock = { 1000L }) }
    private val waits = CertWaits()
    private val actions by lazy { CertPinActions(pins, waits) { unblocks++ } }
    /** A contacted attempt that starts now (after any earlier `expectAfterAllow`) finishes for [origin]. */
    private fun finishedAfterAllow(origin: String) {
        val a = waits.beginFetchAttempt()
        waits.endFetchAttempt(a, emptySet(), true)
        prompts.onFetchFinished(origin, a, true)
    }

    private val prompts by lazy {
        CertPinPrompts(pins, waits, actions).also { p ->
            waits.onRecorded = p::onWaitRecorded
            waits.onCleared = p::onOriginCleared
        }
    }

    @Test fun severalWaitingOriginsQueueFifoAndAdvanceOnDontTrustAndTrust() {
        waits.record(o1, fp1, CertWaits.Why.NeedsPin)
        waits.record(o2, fp2, CertWaits.Why.NeedsPin)
        prompts.askFromWait(o1)
        prompts.askFromWait(o2)
        // Duplicate ask for o1 (even with a different fingerprint) does not add a second entry.
        prompts.askFromWait(o1)
        prompts.ask(CertPinPrompts.Prompt(o1, fp3, CertPinPrompts.Mode.FirstPin))

        assertEquals(CertPinPrompts.Prompt(o1, fp1, CertPinPrompts.Mode.FirstPin), prompts.current.value)

        // Don't trust records nothing, keeps o1 waiting, and advances to o2.
        prompts.dontTrust()
        assertNull(pins.pin(o1))
        assertNotNull("o1 stays waiting so detail can reopen it", waits.seen(o1))
        assertEquals(0, unblocks)
        assertEquals(CertPinPrompts.Prompt(o2, fp2, CertPinPrompts.Mode.FirstPin), prompts.current.value)

        // Trust pins o2, clears o2 wait, unblocks, and empties the queue.
        prompts.trust()
        assertEquals(fp2, pins.pin(o2))
        assertNull(waits.seen(o2))
        assertEquals(1, unblocks)
        assertNull(prompts.current.value)
    }

    @Test fun trustPinsExactlyTheFingerprintTheSheetDisplayedEvenIfServerRotatedMeanwhile() {
        waits.record(o1, fp1, CertWaits.Why.NeedsPin)
        prompts.askFromWait(o1)
        // Server rotates after the sheet opened:
        waits.record(o1, fp2, CertWaits.Why.NeedsPin)
        prompts.trust()
        assertEquals("must pin the displayed fp1, never fp2", fp1, pins.pin(o1))
    }

    @Test fun askFromWaitBuildsRePinWithPreviouslyTrustedFingerprint() {
        pins.trust(o1, fp1)
        waits.record(o1, fp2, CertWaits.Why.CertChanged)
        prompts.askFromWait(o1)
        assertEquals(CertPinPrompts.Prompt(o1, fp2, CertPinPrompts.Mode.RePin, previousFingerprint = fp1), prompts.current.value)

        prompts.trust()
        assertEquals(fp2, pins.pin(o1))
        assertNull(waits.seen(o1))
        assertEquals(1, unblocks)
    }

    @Test fun backgroundRefreshNeverOpensSheetButAllowFollowOnDoesForHttpsNeedsPinOnly() {
        // Touch lazy prompts so hooks are installed.
        assertNull(prompts.current.value)

        // Background NeedsPin without Allow never opens the sheet.
        waits.record(o1, fp1, CertWaits.Why.NeedsPin)
        assertNull(prompts.current.value)
        waits.clear(o1)

        // Allow on o1 + o2 + http origin: only https origins are expected.
        prompts.expectAfterAllow(listOf(
            "net.fetch $o1",
            "net.fetch $o2",
            "net.fetch http://ha.lan:8123",
        ))
        assertNull(prompts.current.value)

        // o2 succeeds (clears expectation), o1 hits NeedsPin (opens sheet!).
        waits.clear(o2)
        waits.record(o1, fp1, CertWaits.Why.NeedsPin)
        assertEquals(CertPinPrompts.Prompt(o1, fp1, CertPinPrompts.Mode.FirstPin), prompts.current.value)
        prompts.dontTrust()
        assertNull(prompts.current.value)

        // A later NeedsPin on o1 or o2 (background refresh) does NOT reopen automatically.
        waits.record(o1, fp1, CertWaits.Why.NeedsPin)
        waits.record(o2, fp2, CertWaits.Why.NeedsPin)
        assertNull(prompts.current.value)

        // CertChanged never auto-opens even after expectAfterAllow.
        pins.trust(o1, fp1)
        prompts.expectAfterAllow(listOf("net.fetch $o1"))
        waits.record(o1, fp3, CertWaits.Why.CertChanged)
        assertNull(prompts.current.value)
    }
    // ---- Grace's M4 follow-ups (#544 review) ----

    @Test fun aFailedImmediatePostAllowFetchEndsTheExpectationSoALaterBackgroundNeedsPinDoesNotOpenTheSheet() {
        assertNull(prompts.current.value)
        prompts.expectAfterAllow(listOf("net.fetch $o1"))
        // The fetch right after Allow fails for another reason (server down / timeout / ordinary TLS error): no NeedsPin recorded.
        finishedAfterAllow(o1)
        // A later background refresh finds a self-signed certificate: the sheet must not open unprompted (§6).
        waits.record(o1, fp1, CertWaits.Why.NeedsPin)
        assertNull("no sheet from a background refresh after the post-Allow attempt failed", prompts.current.value)
    }

    @Test fun aPostAllowNeedsPinStillOpensWhenTheFinishedFetchIsTheOneThatRecordedIt() {
        assertNull(prompts.current.value)
        prompts.expectAfterAllow(listOf("net.fetch $o1"))
        // NeedsPin is recorded during the attempt; the attempt then finishes.
        waits.record(o1, fp1, CertWaits.Why.NeedsPin)
        finishedAfterAllow(o1)
        assertEquals(CertPinPrompts.Prompt(o1, fp1, CertPinPrompts.Mode.FirstPin), prompts.current.value)
        prompts.dontTrust()
        // The expectation is spent: a later background NeedsPin doesn't reopen it.
        waits.record(o1, fp2, CertWaits.Why.NeedsPin)
        assertNull(prompts.current.value)
    }

    @Test fun aFinishedFetchForAnotherOriginKeepsThisOriginsExpectation() {
        assertNull(prompts.current.value)
        prompts.expectAfterAllow(listOf("net.fetch $o1", "net.fetch $o2"))
        finishedAfterAllow(o2)
        waits.record(o1, fp1, CertWaits.Why.NeedsPin)
        assertEquals(CertPinPrompts.Prompt(o1, fp1, CertPinPrompts.Mode.FirstPin), prompts.current.value)
    }

    @Test fun anHttpOriginRecordedAfterAllowNeverOpensTheFirstPinSheet() {
        assertNull(prompts.current.value)
        val http = "http://ha.lan:8123"
        prompts.expectAfterAllow(listOf("net.fetch $o1", "net.fetch $http"))
        // Something records a wait keyed by the http origin: it must not be treated as expected after Allow.
        waits.record(http, fp2, CertWaits.Why.NeedsPin)
        assertNull("http origins are never pinned, so no sheet", prompts.current.value)
        waits.record(o1, fp1, CertWaits.Why.NeedsPin)
        assertEquals(CertPinPrompts.Prompt(o1, fp1, CertPinPrompts.Mode.FirstPin), prompts.current.value)
    }

    // ---- Grace's #546 review: onFetchFinished edge cases ----

    @Test fun anAttemptThatStartedBeforeAllowDoesNotEndTheExpectation() {
        assertNull(prompts.current.value)
        // Another card is already fetching o1 when the person taps Allow.
        val earlier = waits.beginFetchAttempt()
        waits.noteFetchOrigin(earlier, o1)
        prompts.expectAfterAllow(listOf("net.fetch $o1"))
        // That earlier attempt finishes after Allow without a NeedsPin: the expectation stays.
        waits.endFetchAttempt(earlier, setOf(o1), true)
        prompts.onFetchFinished(o1, earlier, true)
        // The fetch that follows Allow finds the self-signed certificate: the follow-on sheet still opens.
        waits.record(o1, fp1, CertWaits.Why.NeedsPin)
        assertEquals(CertPinPrompts.Prompt(o1, fp1, CertPinPrompts.Mode.FirstPin), prompts.current.value)
    }

    @Test fun aSiblingEarlyReturnAfterAllowDoesNotEndTheExpectationWhileTheOtherSourceIsStillConnecting() {
        assertNull(prompts.current.value)
        prompts.expectAfterAllow(listOf("net.fetch $o1"))
        val connecting = waits.beginFetchAttempt()
        waits.noteFetchOrigin(connecting, o1)
        // A sibling source on the same origin returns early (e.g. SecretMissing) without contacting it.
        val early = waits.beginFetchAttempt()
        waits.noteFetchOrigin(early, o1)
        waits.endFetchAttempt(early, setOf(o1), false)
        prompts.onFetchFinished(o1, early, false)
        waits.record(o1, fp1, CertWaits.Why.NeedsPin)
        assertEquals("the follow-on sheet opens for the connecting source", CertPinPrompts.Prompt(o1, fp1, CertPinPrompts.Mode.FirstPin), prompts.current.value)
    }

    @Test fun aConcurrentPostAllowAttemptFinishingFirstLeavesTheExpectationForTheOneStillRunning() {
        assertNull(prompts.current.value)
        prompts.expectAfterAllow(listOf("net.fetch $o1"))
        val first = waits.beginFetchAttempt(); waits.noteFetchOrigin(first, o1)
        val second = waits.beginFetchAttempt(); waits.noteFetchOrigin(second, o1)
        // The first finishes with another failure while the second is still connecting.
        waits.endFetchAttempt(first, setOf(o1), true)
        prompts.onFetchFinished(o1, first, true)
        waits.record(o1, fp1, CertWaits.Why.NeedsPin)
        assertEquals(CertPinPrompts.Prompt(o1, fp1, CertPinPrompts.Mode.FirstPin), prompts.current.value)
        prompts.dontTrust()
        // Once the last post-Allow attempt finishes without NeedsPin, the expectation is over.
        waits.endFetchAttempt(second, setOf(o1), true)
        prompts.onFetchFinished(o1, second, true)
        waits.record(o1, fp2, CertWaits.Why.NeedsPin)
        assertNull(prompts.current.value)
    }

    @Test fun aRedirectHopThatFailsAfterAllowEndsTheHopOriginsExpectation() {
        waits.onFetchFinished = prompts::onFetchFinished
        val hop = o2
        prompts.expectAfterAllow(listOf("net.fetch $hop"))
        // The source on o1 is redirected to the approved hop o2, which fails there for another reason (not NeedsPin).
        val a = waits.beginFetchAttempt(); waits.noteFetchOrigin(a, o1); waits.noteFetchOrigin(a, hop)
        waits.endFetchAttempt(a, setOf(o1, hop), true)
        // A later background refresh finds a self-signed certificate on the hop: no unprompted sheet (§6).
        waits.record(hop, fp2, CertWaits.Why.NeedsPin)
        assertNull(prompts.current.value)
    }

    @Test fun aSiblingEarlyReturnAfterAllowDoesNotEndTheExpectationBeforeThePostAllowFetchStarts() {
        assertNull(prompts.current.value)
        prompts.expectAfterAllow(listOf("net.fetch $o1"))
        // A sibling source on the same origin returns early (e.g. SecretMissing) before the fetch that follows Allow starts.
        val early = waits.beginFetchAttempt()
        waits.noteFetchOrigin(early, o1)
        waits.endFetchAttempt(early, setOf(o1), false)
        prompts.onFetchFinished(o1, early, false)
        waits.record(o1, fp1, CertWaits.Why.NeedsPin)
        assertEquals("the follow-on sheet still opens", CertPinPrompts.Prompt(o1, fp1, CertPinPrompts.Mode.FirstPin), prompts.current.value)
    }
}

package dev.nasawa.configlauncher.fetch

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Grace #554 N1: the post-Allow first-pin expectation ends after a timeout on the injected clock, and when the user leaves the app. */
class CertPinPromptsExpiryTest {
    @get:Rule val tmp = TemporaryFolder()

    private val fp1 = "A1".repeat(32)
    private val o1 = "https://ha.example.com:8123"
    private var now = 1_000_000L
    private val pins by lazy { CertPins(tmp.newFolder(), clock = { 1000L }) }
    private val waits = CertWaits()
    private val prompts by lazy {
        CertPinPrompts(pins, waits, CertPinActions(pins, waits) {}) { now }.also { p ->
            waits.onRecorded = p::onWaitRecorded
            waits.onCleared = p::onOriginCleared
        }
    }

    private fun uncontactedAttempt() {
        val a = waits.beginFetchAttempt()
        prompts.onFetchFinished(o1, a, false)
    }

    @Test fun needsPinRightAfterAllowOpensTheSheet() {
        prompts.expectAfterAllow(listOf("net.fetch $o1"))
        now += 5_000
        waits.record(o1, fp1, CertWaits.Why.NeedsPin)
        assertEquals(CertPinPrompts.Prompt(o1, fp1, CertPinPrompts.Mode.FirstPin), prompts.current.value)
    }

    @Test fun needsPinAfterTheTimeoutOpensNoSheet() {
        prompts.expectAfterAllow(listOf("net.fetch $o1"))
        now += CertPinPrompts.ALLOW_EXPECT_MS + 1
        waits.record(o1, fp1, CertWaits.Why.NeedsPin)
        assertNull("the expectation expired", prompts.current.value)
    }

    @Test fun manyUncontactedAttemptsDoNotKeepTheExpectationPastTheTimeout() {
        prompts.expectAfterAllow(listOf("net.fetch $o1"))
        repeat(50) { now += 2_000; uncontactedAttempt() }
        waits.record(o1, fp1, CertWaits.Why.NeedsPin)
        assertNull("50 uncontacted attempts over 100 s: expired", prompts.current.value)
    }

    @Test fun uncontactedAttemptsWithinTheTimeoutKeepTheExpectation() {
        prompts.expectAfterAllow(listOf("net.fetch $o1"))
        repeat(5) { now += 2_000; uncontactedAttempt() }
        waits.record(o1, fp1, CertWaits.Why.NeedsPin)
        assertNotNull("slice 6: cancelled attempts inside the window keep the expectation", prompts.current.value)
    }

    @Test fun leavingTheAppEndsTheExpectation() {
        prompts.expectAfterAllow(listOf("net.fetch $o1"))
        prompts.onLeftApp()
        now += 1_000
        waits.record(o1, fp1, CertWaits.Why.NeedsPin)
        assertNull("no follow-on after leaving the app", prompts.current.value)
    }

    @Test fun allowAgainAfterLeavingStartsANewExpectation() {
        prompts.expectAfterAllow(listOf("net.fetch $o1"))
        prompts.onLeftApp()
        prompts.expectAfterAllow(listOf("net.fetch $o1"))
        waits.record(o1, fp1, CertWaits.Why.NeedsPin)
        assertNotNull(prompts.current.value)
    }
}

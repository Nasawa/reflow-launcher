package dev.nasawa.configlauncher.fetch

import dev.nasawa.configlauncher.config.Origins
import dev.nasawa.configlauncher.fetch.RefreshScheduler.Gates
import dev.nasawa.configlauncher.fetch.RefreshScheduler.Reload
import dev.nasawa.configlauncher.fetch.SourceFetcher.SourceRequest
import dev.nasawa.configlauncher.secrets.SecretStore
import dev.nasawa.configlauncher.secrets.TestCipher
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * #371 TOFU M3 (§5, §9 T14–T15): the real [SourceFetcher] under [RefreshScheduler]. A source waiting for a certificate pauses with
 * no backoff and no timer, and retries cleanly once it is trusted or forgotten. Fake clock, manual timer; the fetcher runs inline.
 */
class CertWaitSchedulerTest {
    @get:Rule val tmp = TemporaryFolder()
    private val servers = mutableListOf<TestServer>()
    @After fun close() { servers.forEach { it.close() } }

    private val min = 60_000L
    private val hour = 3_600_000L
    private val dns = FakeDns().apply { set("ha.example.com", "10.0.0.9") }
    private val consent get() = File(tmp.root, "consent")
    private val pins by lazy { CertPins(consent) { 1_797_000_000_000L } }
    private val waits = CertWaits()
    private val fetcher by lazy {
        SourceFetcher(FetchClients { FetchClient(7, dns, RoutedConnector(), null, 10_000, { 0L }, pins, null) },
            SecretStore(File(tmp.root, "secrets"), TestCipher()), HttpSecretAcks(consent), 7, waits)
    }
    private var unblocks = 0
    private val actions by lazy { CertPinActions(pins, waits) { unblocks++; sched.unblock() } }
    private lateinit var sched: RefreshScheduler

    private var now = 1_000_000L
    private class Pending(val at: Long, val task: Runnable) { var cancelled = false }
    private val timers = mutableListOf<Pending>()
    private val live get() = timers.filter { !it.cancelled }
    private val starts = mutableListOf<Pair<Long, String>>()

    private fun advance(ms: Long) {
        val target = now + ms
        while (true) {
            val p = live.filter { it.at <= target }.minByOrNull { it.at } ?: break
            timers.remove(p); now = maxOf(now, p.at); p.task.run()
        }
        now = target
    }

    private fun tls(ks: File) = TestServer(TestTls.server(ks)) { TestServer.json() }.also { servers += it }
    private fun plain() = TestServer(null) { TestServer.json() }.also { servers += it }
    private fun o(u: String) = Origins.ofUrl(u)!!

    private fun source(name: String, url: String, i: Int, every: Long = min) =
        RefreshScheduler.Source(name, "home", every, "elements[0].data.sources[$i]", SourceRequest(0, "w1", "w1", i, url, emptyMap(), emptyList(), setOf(o(url))))

    private fun start(vararg sources: RefreshScheduler.Source) {
        sched = RefreshScheduler(
            { req, done -> starts += now to req.url; done(fetcher.fetch(req)) },
            { d, t -> val p = Pending(now + d, t); timers += p; { p.cancelled = true } },
            { now }, random = { 0.5 }, featureLevel = 7,
        )
        sched.setSources(sources.toList())
        sched.setGates(Gates(started = true, screenOn = true, keyguardUp = false, online = true, page = "home"))
    }

    private fun fp(ks: File) = CertFingerprint.of(TestTls.leaf(ks))
    private fun snap(name: String) = sched.snapshots.value["w1"]?.get(name)?.toString()

    @Test fun aSourceWaitingForAFirstTrustPausesWithoutBackoffAndRetriesAfterTrust() {
        val s = tls(TestTls.good); val u = "https://ha.example.com:${s.port}/usage"
        start(source("usage", u, 0))
        assertEquals(1, starts.size)
        assertEquals(listOf(FetchWarnings.certNeedsPin("elements[0].data.sources[0]", o(u))), sched.warnings.value)
        assertTrue(s.requests.isEmpty())
        assertTrue("no timer while waiting", live.isEmpty())
        advance(3 * hour); assertEquals("paused: no retry, no backoff ladder", 1, starts.size)
        assertEquals(Reload.NothingToFetch, sched.reload("w1")); assertEquals(1, starts.size)

        assertTrue(actions.trust(o(u), waits.seen(o(u))!!.fingerprint))
        assertEquals(1, unblocks)
        assertEquals("retried at once after trust", 2, starts.size)
        assertEquals(1, s.requests.size)
        assertTrue(sched.warnings.value.isEmpty())
        assertEquals("""{"ok":true}""", snap("usage"))
        advance(min - 1); assertEquals("the normal interval, no backoff added by waiting", 2, starts.size)
        advance(1); assertEquals(3, starts.size)
    }

    @Test fun forgettingThePinMakesTheNextFetchWaitAgainAndTrustingAgainResumesIt() {
        val s = tls(TestTls.good); val u = "https://ha.example.com:${s.port}/usage"
        pins.trust(o(u), fp(TestTls.good))
        start(source("usage", u, 0))
        assertEquals(1, s.requests.size); assertTrue(sched.warnings.value.isEmpty())

        assertTrue(actions.forget(o(u)))
        assertEquals("a source that isn't waiting isn't fetched early by forget", 1, starts.size)
        advance(min); assertEquals("its next scheduled fetch finds no pin", 2, starts.size)
        assertEquals(listOf(FetchWarnings.certNeedsPin("elements[0].data.sources[0]", o(u))), sched.warnings.value)
        assertEquals("last good data kept", """{"ok":true}""", snap("usage"))
        assertEquals(1, s.requests.size)
        advance(3 * hour); assertEquals(2, starts.size); assertTrue(live.isEmpty())

        assertTrue(actions.trust(o(u), fp(TestTls.good)))
        assertEquals(3, starts.size); assertEquals(2, s.requests.size)
        assertTrue(sched.warnings.value.isEmpty())
    }

    @Test fun aChangedCertificatePausesTheSourceUntilTheNewOneIsTrusted() {
        val s = tls(TestTls.good); val u = "https://ha.example.com:${s.port}/usage"
        pins.trust(o(u), fp(TestTls.other))
        start(source("usage", u, 0))
        assertEquals(1, starts.size)
        assertEquals(listOf(FetchWarnings.certChanged("elements[0].data.sources[0]", o(u))), sched.warnings.value)
        assertEquals(CertWaits.Why.CertChanged, waits.seen(o(u))!!.why)
        advance(3 * hour); assertEquals(1, starts.size); assertTrue(live.isEmpty())

        // Forgetting the old pin moves it from CertChanged to NeedsPin, still waiting.
        assertTrue(actions.forget(o(u)))
        assertEquals(2, starts.size)
        assertEquals(listOf(FetchWarnings.certNeedsPin("elements[0].data.sources[0]", o(u))), sched.warnings.value)
        assertEquals(CertWaits.Why.NeedsPin, waits.seen(o(u))!!.why)
        advance(hour); assertEquals(2, starts.size)

        assertTrue(actions.trust(o(u), waits.seen(o(u))!!.fingerprint))
        assertEquals(3, starts.size); assertEquals(1, s.requests.size)
        assertTrue(sched.warnings.value.isEmpty())
    }

    @Test fun trustingTheNewCertificateDirectlyClearsCertChanged() {
        val s = tls(TestTls.good); val u = "https://ha.example.com:${s.port}/usage"
        pins.trust(o(u), fp(TestTls.other))
        start(source("usage", u, 0))
        assertEquals(Waiting0(), sched.warnings.value)
        assertTrue(actions.trust(o(u), fp(TestTls.good)))
        assertEquals(2, starts.size); assertEquals(1, s.requests.size)
        assertTrue(sched.warnings.value.isEmpty())
        assertEquals(fp(TestTls.good), pins.pin(o(u)))
    }

    private fun Waiting0() = listOf(FetchWarnings.certChanged("elements[0].data.sources[0]", o("https://ha.example.com:${servers[0].port}/usage")))

    @Test fun aManualReloadSkipsAWaitingCertificateSourceWhileOtherSourcesOfTheWidgetKeepFetching() {
        val s = tls(TestTls.good); val p = plain()
        val u = "https://ha.example.com:${s.port}/usage"; val v = "http://ha.example.com:${p.port}/other"
        start(source("usage", u, 0), source("other", v, 1))
        assertEquals(2, starts.size)
        assertEquals(1, p.requests.size); assertTrue(s.requests.isEmpty())
        assertEquals(listOf(FetchWarnings.certNeedsPin("elements[0].data.sources[0]", o(u))), sched.warnings.value)
        advance(min); assertEquals("the plain source keeps its schedule", 2, p.requests.size)
        advance(11_000)
        assertEquals(Reload.Started(1), sched.reload("w1"))
        assertEquals("a waiting certificate source is not retried by a manual reload", 1, starts.count { it.second == u })
        assertEquals(3, p.requests.size)
        assertTrue(actions.trust(o(u), fp(TestTls.good)))
        assertEquals(2, starts.count { it.second == u }); assertEquals(1, s.requests.size)
    }

    @Test fun aForgedSelfSignedCertificateFailsInsteadOfWaiting() {
        val s = tls(TestTls.embedded("forged-self")); val u = "https://ha.example.com:${s.port}/usage"
        start(source("usage", u, 0))
        assertEquals(listOf(FetchWarnings.tlsFailed("elements[0].data.sources[0]", o(u), hasLastGood = false)), sched.warnings.value)
        assertNull(waits.seen(o(u)))
        assertTrue(s.requests.isEmpty())
    }

    // ---- Grace's M3 follow-up #2: multiple sources waiting on the same origin ----

    @Test fun multipleSourcesWaitingOnTheSameOriginAllPauseAndUnblockTogether() {
        val s = tls(TestTls.good)
        val u1 = "https://ha.example.com:${s.port}/one"
        val u2 = "https://ha.example.com:${s.port}/two"
        start(source("one", u1, 0), source("two", u2, 1))
        advance(10_000) // allow second source on the same origin past ORIGIN_GAP_MS
        assertEquals(2, starts.size)
        assertTrue("neither source writes request bytes before pin", s.requests.isEmpty())
        assertEquals(
            listOf(
                FetchWarnings.certNeedsPin("elements[0].data.sources[0]", o(u1)),
                FetchWarnings.certNeedsPin("elements[0].data.sources[1]", o(u2)),
            ),
            sched.warnings.value,
        )
        // Both sources pause without backoff.
        advance(2 * hour)
        assertEquals(2, starts.size)
        assertTrue(s.requests.isEmpty())

        // Trusting the single origin unblocks both sources cleanly.
        assertTrue(actions.trust(o(u1), fp(TestTls.good)))
        advance(10_000) // allow second source on the same origin past ORIGIN_GAP_MS
        assertEquals(4, starts.size)
        assertEquals(2, s.requests.size)
        assertTrue(sched.warnings.value.isEmpty())
        assertEquals("""{"ok":true}""", snap("one"))
        assertEquals("""{"ok":true}""", snap("two"))

        // Forgetting the pin removes it; at their next scheduled fetch both return to NeedsPin while keeping last-good data.
        assertTrue(actions.forget(o(u1)))
        advance(min + 10_000)
        assertEquals(6, starts.size)
        assertEquals(2, s.requests.size)
        assertEquals(2, sched.warnings.value.size)
        assertEquals("""{"ok":true}""", snap("one"))
        assertEquals("""{"ok":true}""", snap("two"))
    }
}

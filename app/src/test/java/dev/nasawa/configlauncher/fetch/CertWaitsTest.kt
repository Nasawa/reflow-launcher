package dev.nasawa.configlauncher.fetch

import dev.nasawa.configlauncher.config.Origins
import dev.nasawa.configlauncher.fetch.SourceFetcher.Outcome
import dev.nasawa.configlauncher.fetch.SourceFetcher.SourceRequest
import dev.nasawa.configlauncher.fetch.SourceFetcher.Waiting
import dev.nasawa.configlauncher.secrets.SecretStore
import dev.nasawa.configlauncher.secrets.TestCipher
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** #371 TOFU M3 (docs/design/tofu-https.md §5, §8.2, §9 T14–T16) and Grace's M2 should-fix (signature verification). */
class CertWaitsTest {
    @get:Rule val tmp = TemporaryFolder()
    private val servers = mutableListOf<TestServer>()
    @After fun close() { servers.forEach { it.close() } }

    private val dns = FakeDns().apply { set("ha.example.com", "192.0.2.10") }
    private val secrets by lazy { SecretStore(File(tmp.root, "secrets"), TestCipher()) }
    private val consent get() = File(tmp.root, "consent")
    private val acks by lazy { HttpSecretAcks(consent) }
    private val pins by lazy { CertPins(consent) { 1_797_000_000_000L } }
    private val waits = CertWaits()

    private fun server(ks: File): TestServer = TestServer(TestTls.server(ks)) { TestServer.json() }.also { servers += it }
    private fun o(url: String) = Origins.ofUrl(url)!!
    private fun fp(ks: File) = CertFingerprint.of(TestTls.leaf(ks))
    private fun fetcher(pins: CertPins? = this.pins) =
        SourceFetcher(FetchClients { FetchClient(7, dns, RoutedConnector(), null, 10_000, { 0L }, pins, null) }, secrets, acks, 7, waits)
    private fun req(url: String, approved: Set<String> = setOf(o(url))) = SourceRequest(3, "e3", "agent", 0, url, emptyMap(), emptyList(), approved)
    private val src = "elements[3].data.sources[0]"

    private fun needsPinText(origin: String) =
        "$src: \"$origin\" uses a certificate Android doesn't trust, so fetching from it is paused until you trust the certificate on this phone. Open the widget's permissions to check its fingerprint."
    private fun changedText(origin: String) =
        "$src: the certificate for $origin changed. Fetching from it is paused until someone approves the new certificate on this phone; the last good data is shown as stale."

    // ---- T15 ----

    @Test fun t15_needsPinIsAWaitWithTheFirstTrustWarningAndTheFingerprintIsKeptInMemory() {
        val s = server(TestTls.good); val u = "https://ha.example.com:${s.port}/api"
        assertEquals(Outcome.Wait(Waiting.NeedsPin, needsPinText(o(u))), fetcher().fetch(req(u)))
        assertEquals(CertWaits.Seen(o(u), fp(TestTls.good), CertWaits.Why.NeedsPin), waits.seen(o(u)))
        assertTrue(s.requests.isEmpty())
        assertNull("nothing is pinned by waiting", pins.pin(o(u)))
    }

    @Test fun t15_certChangedIsAWaitWithTheChangedCertificateWarning() {
        val s = server(TestTls.good); val u = "https://ha.example.com:${s.port}/api"
        pins.trust(o(u), fp(TestTls.other))
        assertEquals(Outcome.Wait(Waiting.CertChanged, changedText(o(u))), fetcher().fetch(req(u)))
        assertEquals(CertWaits.Seen(o(u), fp(TestTls.good), CertWaits.Why.CertChanged), waits.seen(o(u)))
        assertTrue(s.requests.isEmpty())
    }

    @Test fun theWarningCopyIsExact() {
        assertEquals(
            "elements[0].data.sources[1]: \"https://ha.example.com:8123\" uses a certificate Android doesn't trust, so fetching from it is paused until you trust the certificate on this phone. Open the widget's permissions to check its fingerprint.",
            FetchWarnings.certNeedsPin("elements[0].data.sources[1]", "https://ha.example.com:8123"),
        )
        assertEquals(
            "elements[0].data.sources[1]: \"https://ha.example.com\" uses a certificate Android doesn't trust, so fetching from it is paused until you trust the certificate on this phone. Open the widget's permissions to check its fingerprint.",
            FetchWarnings.certNeedsPin("elements[0].data.sources[1]", "https://ha.example.com:443"),
        )
    }

    @Test fun anOrdinaryTlsFailureIsStillAFailure() {
        val s = server(TestTls.expired); val u = "https://ha.example.com:${s.port}/api"
        val r = fetcher().fetch(req(u))
        assertTrue(r.toString(), r is Outcome.Failed)
        assertNull(waits.seen(o(u)))
    }

    // ---- T14 ----

    @Test fun t14_trustThenForgetStoresThenRemovesThePinAndUnblocksEachTime() {
        val s = server(TestTls.good); val u = "https://ha.example.com:${s.port}/api"
        var unblocks = 0
        val actions = CertPinActions(pins, waits) { unblocks++ }
        val f = fetcher()
        assertTrue(f.fetch(req(u)) is Outcome.Wait)

        assertTrue(actions.trust(o(u), waits.seen(o(u))!!.fingerprint))
        assertEquals(fp(TestTls.good), pins.pin(o(u))); assertEquals(1, unblocks)
        assertNull("the captured fingerprint is dropped once trusted", waits.seen(o(u)))
        assertTrue(f.fetch(req(u)) is Outcome.Data)

        assertTrue(actions.forget(o(u)))
        assertNull(pins.pin(o(u))); assertEquals(2, unblocks)
        assertEquals(Outcome.Wait(Waiting.NeedsPin, needsPinText(o(u))), f.fetch(req(u)))
        assertFalse(actions.forget(o(u))); assertEquals("nothing removed: no unblock", 2, unblocks)
    }

    @Test fun trustRefusesABadFingerprintAndDoesNotUnblock() {
        var unblocks = 0
        val actions = CertPinActions(pins, waits) { unblocks++ }
        assertFalse(actions.trust("https://ha.example.com:8123", "nope"))
        assertFalse(actions.trust("http://ha.example.com:8123", fp(TestTls.good)))
        assertEquals(0, unblocks)
    }

    @Test fun rePinAfterCertChangedTrustsTheNewCertificate() {
        val s = server(TestTls.good); val u = "https://ha.example.com:${s.port}/api"
        var unblocks = 0
        val actions = CertPinActions(pins, waits) { unblocks++ }
        pins.trust(o(u), fp(TestTls.other))
        val f = fetcher()
        assertTrue(f.fetch(req(u)) is Outcome.Wait)
        assertTrue(actions.trust(o(u), waits.seen(o(u))!!.fingerprint))
        assertEquals(1, unblocks)
        assertTrue(f.fetch(req(u)) is Outcome.Data)
    }

    // ---- T16 ----

    @Test fun t16_fingerprintsAreNotInTheWarningSentences() {
        val s = server(TestTls.good); val u = "https://ha.example.com:${s.port}/api"
        val w1 = (fetcher().fetch(req(u)) as Outcome.Wait).warning
        pins.trust(o(u), fp(TestTls.other))
        val w2 = (fetcher().fetch(req(u)) as Outcome.Wait).warning
        for (w in listOf(w1, w2)) {
            assertFalse(w, w.contains(fp(TestTls.good))); assertFalse(w, w.contains(fp(TestTls.other)))
            assertFalse(w, w.contains(CertFingerprint.display(fp(TestTls.good))!!))
        }
        assertFalse(File(consent, CertPins.FILE).readText().isEmpty())
    }

    // ---- Grace's M2 should-fix: signatures ----

    @Test fun aForgedSelfSignedCertificateIsAnOrdinaryTlsFailureNotNeedsPin() {
        val ks = TestTls.embedded("forged-self")
        assertFalse(PinnedTrust.signaturesVerify(arrayOf(TestTls.leaf(ks))))
        val s = server(ks); val u = "https://ha.example.com:${s.port}/api"
        assertEquals(Outcome.Failed(SourceFetcher.Failure.Tls, FetchWarnings.tlsFailed(src, o(u))), fetcher().fetch(req(u)))
        pins.trust(o(u), fp(ks))                                           // even pinned to its own fingerprint
        val r = fetcher().fetch(req(u))
        assertTrue(r.toString(), r is Outcome.Failed && r.why == SourceFetcher.Failure.Tls)
        assertTrue(s.requests.isEmpty())
        assertNull(waits.seen(o(u)))
    }

    @Test fun aForgedLeafSignedByAnUnknownCaIsAnOrdinaryTlsFailure() {
        for (name in listOf("forged-ca")) {
            val ks = TestTls.embedded(name)
            assertFalse(name, PinnedTrust.signaturesVerify(TestTls.chain(ks).toTypedArray()))
            val s = server(ks); val u = "https://ha.example.com:${s.port}/api"
            val r = fetcher().fetch(req(u))
            assertTrue("$name: $r", r is Outcome.Failed && r.why == SourceFetcher.Failure.Tls)
            assertTrue(s.requests.isEmpty())
        }
    }

    /**
     * A forged leaf presented without its issuer's certificate: the issuer's key is not available, so the
     * signature cannot be checked and the leaf reaches the pin decision. A pin on the genuine leaf never matches it.
     */
    @Test fun aForgedLeafPresentedAloneReachesThePinDecisionButNeverMatchesAPinOnTheGenuineOne() {
        val ks = TestTls.embedded("forged-ca-alone")
        assertEquals(1, TestTls.chain(ks).size)
        val s = server(ks); val u = "https://ha.example.com:${s.port}/api"
        assertEquals(Outcome.Wait(Waiting.NeedsPin, needsPinText(o(u))), fetcher().fetch(req(u)))
        pins.trust(o(u), fp(TestTls.embedded("ca-chain")))
        val r2 = fetcher().fetch(req(u))
        assertEquals(Outcome.Wait(Waiting.CertChanged, changedText(o(u))), r2)
        assertTrue(s.requests.isEmpty())
    }

    @Test fun aGenuineChainFromAnUnknownCaStillNeedsAPin() {
        val ks = TestTls.embedded("ca-chain")
        assertTrue(PinnedTrust.signaturesVerify(TestTls.chain(ks).toTypedArray()))
        assertEquals(2, TestTls.chain(ks).size)
        val s = server(ks); val u = "https://ha.example.com:${s.port}/api"
        assertEquals(Outcome.Wait(Waiting.NeedsPin, needsPinText(o(u))), fetcher().fetch(req(u)))
        pins.trust(o(u), fp(ks))
        assertTrue(fetcher().fetch(req(u)) is Outcome.Data)
    }

    @Test fun aGenuineSelfSignedCertificateVerifies() {
        assertTrue(PinnedTrust.signaturesVerify(arrayOf(TestTls.leaf())))
        assertFalse(PinnedTrust.signaturesVerify(emptyArray()))
    }

    // ---- Grace's M3 follow-up #1: pruning stale captured CertWaits on config reload / source removal ----

    @Test fun retainPrunesStaleOriginsAndOnlyBumpsVersionWhenRemoving() {
        val fpA = "A".repeat(64)
        val fpB = "B".repeat(64)
        waits.record("https://ha.example.com:8123", fpA, CertWaits.Why.NeedsPin)
        waits.record("https://status.example.com:443", fpB, CertWaits.Why.CertChanged)
        val vBefore = waits.version.value

        // Retaining both keeps both and does not bump version.
        waits.retain(setOf("https://ha.example.com:8123", "https://status.example.com:443"))
        assertEquals(vBefore, waits.version.value)
        assertEquals(2, waits.all().size)

        // Removing status.example.com from active sources prunes it and bumps version.
        waits.retain(setOf("https://ha.example.com:8123"))
        assertEquals(vBefore + 1, waits.version.value)
        assertNotNull(waits.seen("https://ha.example.com:8123"))
        assertNull(waits.seen("https://status.example.com:443"))

        // Empty active set prunes the rest.
        waits.retain(emptySet())
        assertEquals(vBefore + 2, waits.version.value)
        assertTrue(waits.all().isEmpty())
    }
    // ---- M4 follow-up: every finished fetch attempt reports its origin ----

    @Test fun everyFinishedFetchReportsItsOriginWhateverTheOutcome() {
        val seen = mutableListOf<String>()
        waits.onFetchFinished = { o, _, _ -> seen += o }
        val f = fetcher()
        val s = server(TestTls.good); val u = "https://ha.example.com:${s.port}/api"
        assertEquals(Outcome.Wait(Waiting.NeedsPin, needsPinText(o(u))), f.fetch(req(u)))
        assertEquals(listOf(o(u)), seen)
        // Unapproved origin: refused before any connection, still a finished attempt.
        val other = "https://status.example.com:443/api"
        f.fetch(req(other, approved = emptySet()))
        assertEquals(listOf(o(u), o(other)), seen)
        pins.trust(o(u), fp(TestTls.good))
        assertTrue(f.fetch(req(u)) is Outcome.Data)
        assertEquals(3, seen.size)
        s.close()
        val down = "https://ha.example.com:${s.port}/api"
        assertTrue("closed server is unreachable", f.fetch(req(down)) is Outcome.Failed)
        assertEquals(listOf(o(u), o(other), o(u), o(down)), seen)
    }

    // ---- Grace's #546 review: redirect hops are reported too ----

    @Test fun aFinishedFetchAlsoReportsTheRedirectHopOriginItEndedOn() {
        dns.set("ha.lan", "192.168.1.5"); dns.set("status.example.com", "192.0.2.11")
        val seen = mutableListOf<Pair<String, Boolean>>()
        waits.onFetchFinished = { o, _, contacted -> seen += o to contacted }
        val target = server(TestTls.good)
        val plain = TestServer(null) { TestServer.redirect("https://status.example.com:${target.port}/x") }.also { servers += it }
        val u = "http://ha.lan:${plain.port}/api"
        val hop = "https://status.example.com:${target.port}/x"
        val f = fetcher()
        val first = f.fetch(req(u, approved = setOf(o(u), o(hop))))
        assertTrue("$first", first is Outcome.Wait)
        assertEquals("the self-signed hop waits under its own origin", o(hop), waits.all().single().origin)
        assertEquals(listOf(o(u) to true, o(hop) to true), seen)

        // The hop is down: the attempt fails there for another reason, and still reports the hop origin.
        seen.clear()
        target.close()
        assertTrue(f.fetch(req(u, approved = setOf(o(u), o(hop)))) is Outcome.Failed)
        assertTrue("hop reported: ${seen}", o(hop) to true in seen)
    }

    @Test fun anEarlyReturnReportsTheOriginAsNotContacted() {
        val seen = mutableListOf<Pair<String, Boolean>>()
        waits.onFetchFinished = { o, _, contacted -> seen += o to contacted }
        val other = "https://status.example.com:443/api"
        fetcher().fetch(req(other, approved = emptySet()))
        assertEquals(listOf(o(other) to false), seen)
    }
}

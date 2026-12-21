package dev.nasawa.configlauncher.fetch

import dev.nasawa.configlauncher.config.Origins
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import javax.net.ssl.X509TrustManager

/** #371 TOFU M2 (docs/design/tofu-https.md §3, §7 M2, §9 T1–T13): the trust decision on TestNet / TestTls. No real DNS. */
class PinnedTrustFetchTest {
    @get:Rule val tmp = TemporaryFolder()
    private val servers = mutableListOf<TestServer>()
    @After fun close() { servers.forEach { it.close() } }

    private val pinsDir get() = File(tmp.root, "consent")
    private fun pins() = CertPins(pinsDir) { 1_797_000_000_000L }
    private fun fp(ks: File) = CertFingerprint.of(TestTls.leaf(ks))

    private fun server(ks: File, h: (SeenRequest) -> ByteArray? = { TestServer.json() }): TestServer =
        TestServer(TestTls.server(ks), h).also { servers += it }

    private fun o(url: String) = Origins.ofUrl(url)!!
    private fun approve(vararg urls: String) = urls.map(::o).toSet()
    private val plain: (String, Boolean) -> Prepared? = { u, _ -> Prepared(u, emptyMap()) }

    /** A client with the pin check on. [trusted] stands for the system trust store (null: the real one, which knows no test certificate). */
    private fun client(dns: Dns, pins: CertPins?, trusted: File? = null, connector: Connector = RoutedConnector()) =
        FetchClient(7, dns, connector, null, 10_000, { 0L }, pins, trusted?.let { ks -> { TestTls.trustManager(ks) } })

    private fun dns(vararg names: String) = FakeDns().apply { names.forEach { set(it, "192.0.2.10") } }

    // ---- T1–T3: system trust ----

    @Test fun t1_aTrustedCertificateWithNoPinIsOkAndTheHostnameIsChecked() {
        val s = server(TestTls.good); val u = "https://ha.example.com:${s.port}/api"
        assertTrue(client(dns("ha.example.com"), pins(), trusted = TestTls.good).fetch(u, approve(u), plain) is Reply.Ok)
        assertEquals(1, s.requests.size)
    }

    @Test fun t2_aTrustedCertificateIsOkEvenWhenAPinExistsAndThePinIsUnchanged() {
        val s = server(TestTls.good); val u = "https://ha.example.com:${s.port}/api"
        val p = pins(); p.trust(o(u), fp(TestTls.other))                 // any value: a kept pin from before an upgrade (§3.4)
        val before = File(pinsDir, CertPins.FILE).readText()
        assertTrue(client(dns("ha.example.com"), p, trusted = TestTls.good).fetch(u, approve(u), plain) is Reply.Ok)
        assertEquals(fp(TestTls.other), pins().pin(o(u))); assertEquals(before, File(pinsDir, CertPins.FILE).readText())
    }

    @Test fun t3_aTrustedCertificateForAnotherNameIsATlsFailure() {
        val s = server(TestTls.good); val u = "https://other.example.com:${s.port}/"
        assertEquals(Reply.TlsFailed(o(u)), client(dns("other.example.com"), pins(), trusted = TestTls.good).fetch(u, approve(u), plain))
        assertTrue(s.requests.isEmpty())
        // Also with a pin for that origin: system trust never skips the hostname check.
        pins().trust(o(u), fp(TestTls.good))
        assertEquals(Reply.TlsFailed(o(u)), client(dns("other.example.com"), pins(), trusted = TestTls.good).fetch(u, approve(u), plain))
        assertTrue(s.requests.isEmpty())
    }

    // ---- T4–T7: self-signed ----

    @Test fun t4_selfSignedWithNoPinNeedsAPinAndTheServerReceivesNoRequestBytes() {
        val s = server(TestTls.good); val u = "https://ha.example.com:${s.port}/api"
        assertEquals(Reply.NeedsPin(o(u), fp(TestTls.good)), client(dns("ha.example.com"), pins()).fetch(u, approve(u), plain))
        assertTrue(s.requests.isEmpty())
        assertFalse(File(pinsDir, CertPins.FILE).exists())               // nothing is stored by the fetch
    }

    @Test fun t5_selfSignedWithAPinEqualToItsLeafIsOk() {
        val s = server(TestTls.good); val u = "https://ha.example.com:${s.port}/api"
        pins().trust(o(u), fp(TestTls.good))
        assertTrue(client(dns("ha.example.com"), pins()).fetch(u, approve(u), plain) is Reply.Ok)
        assertEquals(1, s.requests.size)
    }

    @Test fun t6_aPinnedSelfSignedLeafWhoseNameDoesNotMatchTheHostIsOk() {
        val s = server(TestTls.wrongName); val u = "https://ha.example.com:${s.port}/api"
        // Unpinned, the same certificate needs a pin (the name isn't checked before the pin decision).
        assertEquals(Reply.NeedsPin(o(u), fp(TestTls.wrongName)), client(dns("ha.example.com"), pins()).fetch(u, approve(u), plain))
        pins().trust(o(u), fp(TestTls.wrongName))
        assertTrue(client(dns("ha.example.com"), pins()).fetch(u, approve(u), plain) is Reply.Ok)
        assertEquals(1, s.requests.size)
    }

    @Test fun t7_selfSignedWithADifferentPinIsCertChangedAndTheServerReceivesNoRequestBytes() {
        val s = server(TestTls.good); val u = "https://ha.example.com:${s.port}/api"
        pins().trust(o(u), fp(TestTls.other))
        assertEquals(Reply.CertChanged(o(u), fp(TestTls.good)), client(dns("ha.example.com"), pins()).fetch(u, approve(u), plain))
        assertTrue(s.requests.isEmpty())
        assertEquals(fp(TestTls.other), pins().pin(o(u)))                 // the old pin stays until the person re-pins
    }

    // ---- T8–T10: dates ----

    @Test fun t8_anExpiredSelfSignedCertificateWithNoPinIsATlsFailureAndNoPinIsOffered() {
        val s = server(TestTls.expired); val u = "https://ha.example.com:${s.port}/api"
        assertEquals(Reply.TlsFailed(o(u)), client(dns("ha.example.com"), pins()).fetch(u, approve(u), plain))
        assertTrue(s.requests.isEmpty())
    }

    @Test fun t9_anExpiredSelfSignedCertificateIsATlsFailureEvenWhenItsLeafIsPinned() {
        val s = server(TestTls.expired); val u = "https://ha.example.com:${s.port}/api"
        pins().trust(o(u), fp(TestTls.expired))
        assertEquals(Reply.TlsFailed(o(u)), client(dns("ha.example.com"), pins()).fetch(u, approve(u), plain))
        assertTrue(s.requests.isEmpty())
    }

    @Test fun t10_aNotYetValidSelfSignedCertificateIsATlsFailureAndNoPinIsOffered() {
        val s = server(TestTls.future); val u = "https://ha.example.com:${s.port}/api"
        assertEquals(Reply.TlsFailed(o(u)), client(dns("ha.example.com"), pins()).fetch(u, approve(u), plain))
        pins().trust(o(u), fp(TestTls.other))
        assertEquals(Reply.TlsFailed(o(u)), client(dns("ha.example.com"), pins()).fetch(u, approve(u), plain))
        assertTrue(s.requests.isEmpty())
    }

    // ---- T11: scope ----

    @Test fun t11_aPinAppliesOnlyToItsOwnPortAndNeverToHttp() {
        val s = server(TestTls.good); val u = "https://ha.example.com:${s.port}/api"
        pins().trust("https://ha.example.com:${s.port + 1}", fp(TestTls.good))      // same host, another port
        assertEquals(Reply.NeedsPin(o(u), fp(TestTls.good)), client(dns("ha.example.com"), pins()).fetch(u, approve(u), plain))
        assertTrue(s.requests.isEmpty())
        // The default https port is a different origin from this server's port too.
        pins().trust("https://ha.example.com", fp(TestTls.good))
        assertEquals(Reply.NeedsPin(o(u), fp(TestTls.good)), client(dns("ha.example.com"), pins()).fetch(u, approve(u), plain))
        // http never consults a pin: plain http to the LAN is fetched as before.
        val h = TestServer(null) { TestServer.json() }.also { servers += it }
        val hu = "http://ha.lan:${h.port}/api"
        val hd = FakeDns().apply { set("ha.lan", "10.0.0.9") }
        assertTrue(client(hd, pins()).fetch(hu, approve(hu), plain) is Reply.Ok)
    }

    // ---- T12: redirects ----

    @Test fun t12_eachRedirectHopIsDecidedByItsOwnOriginsPin() {
        val second = server(TestTls.other)
        val first = server(TestTls.good) { TestServer.redirect("https://status.example.com:${second.port}/x") }
        val conn = RoutedConnector { _, p -> if (p == second.port) second.port else first.port }
        val u = "https://ha.example.com:${first.port}/a"
        val target = "https://status.example.com:${second.port}/x"
        val d = dns("ha.example.com", "status.example.com")
        pins().trust(o(u), fp(TestTls.good))                              // first hop pinned and matching

        // The second hop is self-signed and unpinned: NeedsPin for the second hop's origin, and it received nothing.
        assertEquals(Reply.NeedsPin(o(target), fp(TestTls.other)), client(d, pins(), connector = conn).fetch(u, approve(u, target), plain))
        assertEquals(1, first.requests.size); assertTrue(second.requests.isEmpty())

        // The first hop's pin does not carry over, even when it happens to equal the second hop's leaf.
        pins().trust(o(u), fp(TestTls.good)); pins().forget(o(target))
        val firstSame = pins(); firstSame.trust(o(u), fp(TestTls.other))
        assertEquals(Reply.CertChanged(o(u), fp(TestTls.good)), client(d, pins(), connector = conn).fetch(u, approve(u, target), plain))
        pins().trust(o(u), fp(TestTls.good))

        // Pinned by its own origin: OK.
        pins().trust(o(target), fp(TestTls.other))
        assertTrue(client(d, pins(), connector = conn).fetch(u, approve(u, target), plain) is Reply.Ok)
        assertEquals(1, second.requests.size)

        // Pinned by its own origin to something else: CertChanged for the second hop's origin.
        pins().trust(o(target), fp(TestTls.good))
        assertEquals(Reply.CertChanged(o(target), fp(TestTls.other)), client(d, pins(), connector = conn).fetch(u, approve(u, target), plain))
        assertEquals(1, second.requests.size)
    }

    @Test fun t12b_aHostnameSkipOnThePinnedFirstHopIsNotReusedByTheSecondHop() {
        // First hop: pinned self-signed leaf with a non-matching name (skip allowed). Second hop: trusted by the system, wrong name.
        val second = server(TestTls.good)
        val first = server(TestTls.wrongName) { TestServer.redirect("https://other.example.com:${second.port}/x") }
        val conn = RoutedConnector { _, p -> if (p == second.port) second.port else first.port }
        val u = "https://ha.example.com:${first.port}/a"
        val target = "https://other.example.com:${second.port}/x"
        pins().trust(o(u), fp(TestTls.wrongName))
        val c = client(dns("ha.example.com", "other.example.com"), pins(), trusted = TestTls.good, connector = conn)
        assertEquals(Reply.TlsFailed(o(target)), c.fetch(u, approve(u, target), plain))
        assertTrue(second.requests.isEmpty())
    }

    // ---- T13: fail closed ----

    @Test fun t13_aBrokenPinFileOrBadEntryNeverAccepts() {
        val s = server(TestTls.good); val u = "https://ha.example.com:${s.port}/api"
        val f = File(pinsDir, CertPins.FILE)
        val good = fp(TestTls.good)
        pinsDir.mkdirs()
        val cases = listOf(
            "{not json",
            """{"version":1,"pins":[{"origin":"${o(u)}","sha256":"$good","trustedAt":1}]} trailing""",
            """{"version":2,"pins":[{"origin":"${o(u)}","sha256":"$good","trustedAt":1}]}""",
            """{"version":1,"pins":[{"origin":"https://ha.example.com","sha256":"$good","trustedAt":1}]}""",
            """{"version":1,"pins":[{"origin":"HTTPS://HA.EXAMPLE.COM:${s.port}","sha256":"$good","trustedAt":1}]}""",
            """{"version":1,"pins":[{"origin":"http://ha.example.com:${s.port}","sha256":"$good","trustedAt":1}]}""",
            """{"version":1,"pins":[{"origin":"${o(u)}","sha256":"${good.lowercase()}","trustedAt":1}]}""",
            """{"version":1,"pins":[{"origin":"${o(u)}","sha256":"${good.dropLast(2)}","trustedAt":1}]}""",
            """{"version":1,"pins":[{"origin":"${o(u)}","sha256":"$good","trustedAt":1},{"origin":"${o(u)}","sha256":"$good","trustedAt":1}]}""",
        )
        for (t in cases) {
            f.writeText(t)
            assertEquals("fails closed: $t", Reply.NeedsPin(o(u), good), client(dns("ha.example.com"), pins()).fetch(u, approve(u), plain))
        }
        assertTrue(s.requests.isEmpty())
        // Control: the same entry written canonically is accepted.
        f.writeText("""{"version":1,"pins":[{"origin":"${o(u)}","sha256":"$good","trustedAt":1}]}""")
        assertTrue(client(dns("ha.example.com"), pins()).fetch(u, approve(u), plain) is Reply.Ok)
    }

    // ---- other failures stay ordinary TLS failures ----

    @Test fun aLeafNamingATrustedIssuerWhoseSignatureDoesNotVerifyIsNotOfferedForPinning() {
        // The "system" store holds another certificate with the same subject, so the leaf names a trusted issuer but its signature
        // does not verify. The JVM reports a signature check failure; Conscrypt (after any Robolectric test) reports "Trust anchor
        // for certification path not found". Either way it is an ordinary TLS failure, never NeedsPin or a pin match.
        val s = server(TestTls.good); val u = "https://ha.example.com:${s.port}/api"
        assertEquals(Reply.TlsFailed(o(u)), client(dns("ha.example.com"), pins(), trusted = TestTls.other).fetch(u, approve(u), plain))
        pins().trust(o(u), fp(TestTls.good))
        assertEquals(Reply.TlsFailed(o(u)), client(dns("ha.example.com"), pins(), trusted = TestTls.other).fetch(u, approve(u), plain))
        assertTrue(s.requests.isEmpty())
    }

    @Test fun withoutAPinStoreTheOldBehaviourIsUnchanged() {
        val s = server(TestTls.good); val u = "https://ha.example.com:${s.port}/api"
        assertEquals(Reply.TlsFailed(o(u)), FetchClient(7, dns("ha.example.com"), RoutedConnector()).fetch(u, approve(u), plain))
        assertTrue(s.requests.isEmpty())
    }

    @Test fun theSystemTrustManagerIsThePlatformDefault() {
        val tm: X509TrustManager = PinnedTrust.systemTrust()
        assertTrue(tm.acceptedIssuers.isNotEmpty())
    }
}

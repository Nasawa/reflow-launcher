package dev.nasawa.configlauncher.fetch

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.X509TrustManager

/**
 * #371 Grace's M2 test gap (N06): the known-issuer check, seen directly on the JVM (SunJSSE). SunJSSE reports a bad signature as a
 * signature failure, so the test hands [PinnedTrust] a "system" manager that reports it the way Conscrypt does: "Trust anchor for
 * certification path not found". [PinnedTrust] is called directly, so the check runs on whatever provider the JVM uses.
 */
class KnownIssuerCheckTest {
    @get:Rule val tmp = TemporaryFolder()
    private fun pins() = CertPins(File(tmp.root, "consent")) { 1_797_000_000_000L }
    private val origin = "https://ha.example.com:8123"

    /** Fails every chain with [message] and lists [anchors] as its accepted issuers. */
    private class Refusing(val message: String, val anchors: Array<X509Certificate>) : X509TrustManager {
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = throw CertificateException(message)
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = throw CertificateException(message)
        override fun getAcceptedIssuers(): Array<X509Certificate> = anchors
    }

    private fun decide(chain: Array<X509Certificate>, system: X509TrustManager, pins: CertPins = pins()): Pair<Throwable?, PinnedTrust.Result?> {
        // The clock is one hour after the leaf's own notBefore: TestTls.leaf() is made by keytool at test time, so a fixed
        // calendar date would fall before it once that date has passed (it did on 2026-12-23).
        val t = PinnedTrust(origin, pins, system) { java.util.Date(chain[0].notBefore.time + 3_600_000L) }
        val e = try { t.checkServerTrusted(chain, "ECDHE_ECDSA"); null } catch (x: CertificateException) { x }
        return e to t.result
    }

    @Test fun aConscryptStyleUnknownIssuerReportForALeafNamingATrustedIssuerIsAnOrdinaryFailure() {
        val leaf = TestTls.leaf()                                                   // self-signed, good signature
        val system = Refusing("Trust anchor for certification path not found", arrayOf(leaf))   // same subject as the leaf's issuer
        val (e, result) = decide(arrayOf(leaf), system)
        assertNotNull("rejected", e)
        assertNull("never NeedsPin", result)
        val p = pins(); p.trust(origin, CertFingerprint.of(leaf))
        val (e2, result2) = decide(arrayOf(leaf), system, p)
        assertNotNull("rejected even when pinned", e2)
        assertNull("never a pin match", result2)
    }

    @Test fun theSameReportForALeafNamingNoTrustedIssuerGoesOnToThePinDecision() {
        val leaf = TestTls.leaf()
        val (e, result) = decide(arrayOf(leaf), Refusing("Trust anchor for certification path not found", arrayOf(TestTls.leaf(TestTls.wrongName))))
        assertNotNull(e)
        assertEquals(PinnedTrust.Result.NeedsPin(origin, CertFingerprint.of(leaf)), result)
        val (_, r2) = decide(arrayOf(leaf), Refusing("unable to find valid certification path to requested target", emptyArray()))
        assertEquals(PinnedTrust.Result.NeedsPin(origin, CertFingerprint.of(leaf)), r2)
    }

    @Test fun aChainWhoseIssuerCertificateIsATrustedIssuerIsAnOrdinaryFailureToo() {
        val chain = TestTls.chain(TestTls.embedded("ca-chain")).toTypedArray()        // leaf issued by "Test CA example", CA included
        val (_, result) = decide(chain, Refusing("Trust anchor for certification path not found", arrayOf(chain[1])))
        assertNull(result)
        val (_, r2) = decide(chain, Refusing("Trust anchor for certification path not found", arrayOf(TestTls.leaf(TestTls.wrongName))))
        assertEquals(PinnedTrust.Result.NeedsPin(origin, CertFingerprint.of(chain[0])), r2)
    }

    @Test fun aFailureThatIsNotAnUnknownIssuerStaysAFailureEvenWhenNoIssuerIsTrusted() {
        val leaf = TestTls.leaf()
        val (e, result) = decide(arrayOf(leaf), Refusing("certificate expired", emptyArray()))
        assertNotNull(e)
        assertNull(result)
    }
}

package dev.nasawa.configlauncher.fetch

import java.security.KeyStore
import java.security.cert.CertPathValidatorException
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Date
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * #371 TOFU M2 (docs/design/tofu-https.md §3.1): the trust decision for one https hop, with that hop's canonical [origin].
 * An [X509TrustManager] wrapped by an [SSLContext]; [FetchClient] passes [socketFactory] through its `sslFactory` seam and
 * reads [result] after the handshake. One instance per hop, so concurrent fetches never share a result.
 *
 * For the server chain (leaf = `chain[0]`):
 * 1. The [system] manager decides first. If it accepts, [Result.SystemTrusted]: the hostname check still runs.
 * 2. Only a failure for an unknown issuer / self-signed certificate goes on; any other failure is rethrown (ordinary TLS failure).
 * 3. The leaf's dates must be valid, otherwise the failure is rethrown and no fingerprint is captured.
 * 4. The pin for [origin] is compared with SHA-256 of the whole leaf: equal → [Result.PinnedMatch] (accepted, hostname check
 *    skipped for this connection only); none → [Result.NeedsPin]; different → [Result.CertChanged]. Both reject the handshake.
 * An unreadable pin file pins nothing ([CertPins] fails closed), so the result is [Result.NeedsPin], never an accept.
 */
class PinnedTrust(
    val origin: String,
    private val pins: CertPins,
    private val system: X509TrustManager = systemTrust(),
    private val now: () -> Date = { Date() },
) : X509TrustManager {
    sealed interface Result {
        data object SystemTrusted : Result
        data object PinnedMatch : Result
        data class NeedsPin(val origin: String, val fingerprint: String) : Result
        data class CertChanged(val origin: String, val newFingerprint: String) : Result
    }

    /** What the last server check on this hop decided; null when the handshake failed for another reason. */
    @Volatile var result: Result? = null
        private set

    val socketFactory: SSLSocketFactory by lazy { SSLContext.getInstance("TLS").apply { init(null, arrayOf(this@PinnedTrust), null) }.socketFactory }

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        result = null
        val leaf = chain?.firstOrNull() ?: throw CertificateException("empty chain")
        try {
            system.checkServerTrusted(chain, authType)
            result = Result.SystemTrusted
            return
        } catch (e: CertificateException) {
            if (!unknownIssuerWithKnownIssuerCheck(e, chain, system)) throw e
        }
        try { leaf.checkValidity(now()) } catch (e: CertificateException) { throw e }
        // Grace's M2 should-fix: an unknown-issuer failure does not prove the signatures are good. Each certificate must be signed
        // by the next one in the chain, and the last one by its own key when it is self-signed; otherwise an ordinary TLS failure.
        if (!signaturesVerify(chain)) throw CertificateException("certificate signature does not verify")
        val fp = CertFingerprint.of(leaf)
        val pinned = pins.pin(origin)
        when (pinned) {
            fp -> { result = Result.PinnedMatch }
            null -> { result = Result.NeedsPin(origin, fp); throw CertificateException("certificate not pinned") }
            else -> { result = Result.CertChanged(origin, fp); throw CertificateException("certificate differs from the pin") }
        }
    }

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = system.checkClientTrusted(chain, authType)

    override fun getAcceptedIssuers(): Array<X509Certificate> = system.acceptedIssuers

    companion object {
        /**
         * True when every certificate in [chain] verifies: `chain[i]` against `chain[i+1]`'s key, and the last one against its own
         * key when it is self-signed (issuer == subject). A last certificate issued by a CA that isn't in the chain can't be checked
         * here; it is accepted for the pin decision only if the rest of the chain verifies.
         */
        fun signaturesVerify(chain: Array<out X509Certificate>): Boolean {
            if (chain.isEmpty()) return false
            for (i in chain.indices) {
                val signer = if (i + 1 < chain.size) chain[i + 1] else chain[i].takeIf { it.issuerX500Principal == it.subjectX500Principal } ?: continue
                try { chain[i].verify(signer.publicKey) } catch (_: Exception) { return false }
            }
            return true
        }

        /** The platform's default trust manager: system anchors only (res/xml/network_security_config.xml adds none). */
        fun systemTrust(): X509TrustManager {
            val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            tmf.init(null as KeyStore?)
            return tmf.trustManagers.filterIsInstance<X509TrustManager>().first()
        }

        /**
         * True when [e] is a trust failure because the issuer is unknown or the certificate is self-signed:
         * a [CertPathValidatorException] with reason `TRUST_ANCHOR_NOT_FOUND`, or the platform's
         * "unable to find valid certification path to requested target" / "Trust anchor for certification path not found".
         */
        fun unknownIssuer(e: Throwable): Boolean {
            var t: Throwable? = e
            var depth = 0
            while (t != null && depth++ < 16) {
                if (t is CertPathValidatorException && t.reason?.toString() == "TRUST_ANCHOR_NOT_FOUND") return true
                val m = t.message ?: ""
                if (m.contains("unable to find valid certification path") || m.contains("Trust anchor for certification path not found")) return true
                t = t.cause.takeIf { it !== t }
            }
            return false
        }

        /**
         * As [unknownIssuer], plus a check Conscrypt needs: Conscrypt (Android's provider) reports a leaf whose issuer name is in the
         * trust store but whose signature does not verify as "Trust anchor for certification path not found", the same as an unknown
         * issuer. So when any certificate in [chain] names an issuer that is the subject of an accepted issuer, the failure is not an
         * unknown issuer and stays an ordinary TLS failure (§3.1 step 2).
         */
        private fun unknownIssuerWithKnownIssuerCheck(e: Throwable, chain: Array<out X509Certificate>, system: X509TrustManager): Boolean {
            if (!unknownIssuer(e)) return false
            val anchors = try { system.acceptedIssuers.map { it.subjectX500Principal }.toHashSet() } catch (_: Exception) { return false }
            return chain.none { it.issuerX500Principal in anchors }
        }
    }
}

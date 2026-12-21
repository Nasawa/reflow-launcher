package dev.nasawa.configlauncher.fetch

import java.security.cert.X509Certificate
import java.util.Locale
import javax.net.ssl.SSLSession

/**
 * #371 TOFU M2 (docs/design/tofu-https.md §3.2): the hostname check for a system-trusted chain when the pin check is on.
 * The pinned socket is built without `endpointIdentificationAlgorithm`, so after the handshake [FetchClient] runs this
 * check unless the leaf is the pinned one (D5).
 *
 * Same rules as the platform's HTTPS check (RFC 2818 / 6125): an IP literal must equal an iPAddress SAN; a DNS name is
 * matched against the dNSName SANs (ASCII case-insensitive, a wildcard only as the whole leftmost label and only for one
 * label), or against the most specific CN when the certificate has no dNSName SAN.
 *
 * The platform's own `HttpsURLConnection.getDefaultHostnameVerifier()` is not used: the unit-test `android.jar` stub of it
 * always returns false, so it could not be tested on the JVM. [FetchClient] keeps the platform check on the socket itself
 * whenever the pin check is off.
 */
object HttpsHostCheck {
    private const val DNS = 2
    private const val IP = 7

    fun verify(host: String, session: SSLSession): Boolean {
        val leaf = try { session.peerCertificates.firstOrNull() as? X509Certificate } catch (_: Exception) { null } ?: return false
        return verify(host, leaf)
    }

    fun verify(hostIn: String, leaf: X509Certificate): Boolean {
        val host = hostIn.removePrefix("[").removeSuffix("]").lowercase(Locale.ROOT)
        if (host.isEmpty()) return false
        val sans = ArrayList<Pair<Int, String>>()
        try {
            for (e in leaf.subjectAlternativeNames.orEmpty()) {
                val type = e.getOrNull(0) as? Int ?: continue
                val value = e.getOrNull(1) as? String ?: continue
                sans += type to value
            }
        } catch (_: Exception) { return false }
        val literal = Addresses.literal(host)
        if (literal != null) {
            return sans.filter { it.first == IP }.any { (_, v) -> Addresses.literal(v)?.address?.contentEquals(literal.address) == true }
        }
        val dns = sans.filter { it.first == DNS }.map { it.second }
        if (dns.isNotEmpty()) return dns.any { matches(host, it) }
        val cn = cn(leaf) ?: return false
        return matches(host, cn)
    }

    private fun matches(host: String, patternIn: String): Boolean {
        val pattern = patternIn.lowercase(Locale.ROOT).removeSuffix(".")
        if (pattern.isEmpty() || host.isEmpty()) return false
        if (!pattern.startsWith("*.")) return host == pattern
        if (pattern.indexOf('*', 1) >= 0) return false
        val suffix = pattern.substring(1)                         // ".example.com"
        if (!host.endsWith(suffix)) return false
        val label = host.dropLast(suffix.length)
        return label.isNotEmpty() && '.' !in label
    }

    /** The last CN in the subject, or null. */
    private fun cn(leaf: X509Certificate): String? {
        val rdns = try { leaf.subjectX500Principal.getName("RFC2253") } catch (_: Exception) { return null }
        val parts = ArrayList<String>()
        val cur = StringBuilder()
        var esc = false
        for (ch in rdns) {
            when {
                esc -> { cur.append(ch); esc = false }
                ch == '\\' -> { cur.append(ch); esc = true }
                ch == ',' -> { parts += cur.toString(); cur.clear() }
                else -> cur.append(ch)
            }
        }
        parts += cur.toString()
        return parts.map { it.trim() }.lastOrNull { it.startsWith("CN=", ignoreCase = true) }?.substring(3)?.replace("\\", "")
    }
}

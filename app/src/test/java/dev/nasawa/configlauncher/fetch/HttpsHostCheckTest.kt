package dev.nasawa.configlauncher.fetch

import org.junit.Assert.*
import org.junit.Test

/** #371 TOFU M2 (§3.2): the hostname check used for system-trusted chains while the pin check is on. */
class HttpsHostCheckTest {
    @Test fun aDnsNameMatchesItsSanIgnoringCase() {
        val leaf = TestTls.leaf(TestTls.good)                              // SAN dns:ha.example.com, ip:127.0.0.1
        assertTrue(HttpsHostCheck.verify("ha.example.com", leaf))
        assertTrue(HttpsHostCheck.verify("HA.Example.COM", leaf))
        assertFalse(HttpsHostCheck.verify("other.example.com", leaf))
        assertFalse(HttpsHostCheck.verify("x.ha.example.com", leaf))
        assertFalse(HttpsHostCheck.verify("ha.example.com.example.org", leaf))
        assertFalse(HttpsHostCheck.verify("", leaf))
    }

    @Test fun anIpLiteralMatchesOnlyAnIpSan() {
        val leaf = TestTls.leaf(TestTls.good)
        assertTrue(HttpsHostCheck.verify("127.0.0.1", leaf))
        assertFalse(HttpsHostCheck.verify("192.0.2.10", leaf))
        assertFalse(HttpsHostCheck.verify("[::1]", leaf))
        assertFalse(HttpsHostCheck.verify("127.0.0.2", leaf))
    }

    @Test fun aCertificateWithAnotherNameDoesNotMatch() {
        val leaf = TestTls.leaf(TestTls.wrongName)                         // CN/SAN other.example.com
        assertTrue(HttpsHostCheck.verify("other.example.com", leaf))
        assertFalse(HttpsHostCheck.verify("ha.example.com", leaf))
    }

    // ---- Grace's M2 test gaps: wildcard, CN fallback, trailing dot, IPv6 (N10-N12) ----

    @Test fun aWildcardMatchesExactlyOneLabel() {
        val leaf = TestTls.leaf(TestTls.embedded("wild"))                  // SAN *.example.com
        assertTrue(HttpsHostCheck.verify("ha.example.com", leaf))
        assertTrue(HttpsHostCheck.verify("HA.Example.COM", leaf))
        assertFalse("the wildcard does not match the bare domain", HttpsHostCheck.verify("example.com", leaf))
        assertFalse("the wildcard covers one label only", HttpsHostCheck.verify("a.b.example.com", leaf))
        assertFalse(HttpsHostCheck.verify("ha.example.org", leaf))
    }

    @Test fun withoutADnsSanTheMostSpecificCnIsUsed() {
        val leaf = TestTls.leaf(TestTls.embedded("nosan"))                 // CN ha.example.com, no SAN
        assertNull(leaf.subjectAlternativeNames)
        assertTrue(HttpsHostCheck.verify("ha.example.com", leaf))
        assertTrue(HttpsHostCheck.verify("HA.EXAMPLE.COM", leaf))
        assertFalse(HttpsHostCheck.verify("other.example.com", leaf))
        assertFalse("an IP literal never falls back to the CN", HttpsHostCheck.verify("192.0.2.10", leaf))
    }

    @Test fun aCnIsNotUsedWhenTheCertificateHasADnsSan() {
        val leaf = TestTls.leaf(TestTls.wrongName)                         // SAN other.example.com
        assertFalse(HttpsHostCheck.verify("ha.example.com", leaf))
        val w = TestTls.leaf(TestTls.embedded("wild"))                     // CN wild, SAN *.example.com
        assertFalse(HttpsHostCheck.verify("wild", w))
    }

    @Test fun aTrailingDotOnThePatternIsIgnoredButTheHostIsComparedAsGiven() {
        val leaf = TestTls.leaf(TestTls.good)
        assertTrue(HttpsHostCheck.verify("ha.example.com", leaf))
        assertFalse(HttpsHostCheck.verify("ha.example.com.", leaf))
        val t = TestTls.leaf(TestTls.embedded("trailing"))                 // SAN dns ha.example.com. and IP 2001:db8::10
        assertTrue("a trailing dot on the SAN is ignored", HttpsHostCheck.verify("ha.example.com", t))
        assertFalse(HttpsHostCheck.verify("ha.example.com.", t))
    }

    @Test fun anIpLiteralIsNeverMatchedAgainstADnsSan() {
        val t = TestTls.leaf(TestTls.embedded("trailing"))
        assertTrue(HttpsHostCheck.verify("[2001:db8::10]", t))
        assertFalse("a DNS name is not an address", HttpsHostCheck.verify("192.0.2.10", t))
        assertFalse(HttpsHostCheck.verify("127.0.0.1", TestTls.leaf(TestTls.embedded("wild"))))
    }

    @Test fun anIpv6LiteralMatchesItsIpSanInAnySpelling() {
        val leaf = TestTls.leaf(TestTls.embedded("v6"))                    // SAN IP 2001:db8::10
        assertTrue(HttpsHostCheck.verify("2001:db8::10", leaf))
        assertTrue(HttpsHostCheck.verify("[2001:db8::10]", leaf))
        assertTrue(HttpsHostCheck.verify("2001:0db8:0000:0000:0000:0000:0000:0010", leaf))
        assertTrue(HttpsHostCheck.verify("[2001:DB8::10]", leaf))
        assertFalse(HttpsHostCheck.verify("2001:db8::11", leaf))
        assertFalse(HttpsHostCheck.verify("::1", leaf))
        assertFalse("a DNS name never matches an IP SAN", HttpsHostCheck.verify("other.example", leaf))
    }

    // ---- Grace's M3 follow-up: partial-label & multiple wildcards (kills N10) ----

    private fun certWithDnsSans(vararg dnsNames: String): java.security.cert.X509Certificate {
        val delegate = TestTls.leaf(TestTls.good)
        return object : java.security.cert.X509Certificate() {
            override fun getSubjectAlternativeNames(): MutableCollection<MutableList<*>> =
                dnsNames.map { mutableListOf<Any>(2, it) }.toMutableList()
            override fun getSubjectX500Principal() = delegate.subjectX500Principal
            override fun checkValidity() = delegate.checkValidity()
            override fun checkValidity(date: java.util.Date?) = delegate.checkValidity(date)
            override fun getVersion() = delegate.version
            override fun getSerialNumber() = delegate.serialNumber
            override fun getIssuerDN() = delegate.issuerDN
            override fun getSubjectDN() = delegate.subjectDN
            override fun getNotBefore() = delegate.notBefore
            override fun getNotAfter() = delegate.notAfter
            override fun getTBSCertificate() = delegate.tbsCertificate
            override fun getSignature() = delegate.signature
            override fun getSigAlgName() = delegate.sigAlgName
            override fun getSigAlgOID() = delegate.sigAlgOID
            override fun getSigAlgParams() = delegate.sigAlgParams
            override fun getIssuerUniqueID() = delegate.issuerUniqueID
            override fun getSubjectUniqueID() = delegate.subjectUniqueID
            override fun getKeyUsage() = delegate.keyUsage
            override fun getBasicConstraints() = delegate.basicConstraints
            override fun getEncoded() = delegate.encoded
            override fun verify(key: java.security.PublicKey?) = delegate.verify(key)
            override fun verify(key: java.security.PublicKey?, sigProvider: String?) = delegate.verify(key, sigProvider)
            override fun toString() = delegate.toString()
            override fun getPublicKey() = delegate.publicKey
            override fun hasUnsupportedCriticalExtension() = delegate.hasUnsupportedCriticalExtension()
            override fun getCriticalExtensionOIDs() = delegate.criticalExtensionOIDs
            override fun getNonCriticalExtensionOIDs() = delegate.nonCriticalExtensionOIDs
            override fun getExtensionValue(oid: String?) = delegate.getExtensionValue(oid)
        }
    }

    @Test fun partialLabelAndMultipleWildcardsAreRejected() {
        assertFalse("foo*.example.com must not match foobar.example.com",
            HttpsHostCheck.verify("foobar.example.com", certWithDnsSans("foo*.example.com")))
        assertFalse("a*b.example.com must not match axb.example.com",
            HttpsHostCheck.verify("axb.example.com", certWithDnsSans("a*b.example.com")))
        assertFalse("*a.example.com must not match ba.example.com",
            HttpsHostCheck.verify("ba.example.com", certWithDnsSans("*a.example.com")))
        assertFalse("*.a*.example.com has a second wildcard and must be rejected",
            HttpsHostCheck.verify("ha.a*.example.com", certWithDnsSans("*.a*.example.com")))
        assertFalse("*.*.example.com has multiple wildcards and must be rejected",
            HttpsHostCheck.verify("a.b.example.com", certWithDnsSans("*.*.example.com")))
        assertTrue("standard leftmost wildcard still matches one label",
            HttpsHostCheck.verify("ha.example.com", certWithDnsSans("*.example.com")))
    }
}

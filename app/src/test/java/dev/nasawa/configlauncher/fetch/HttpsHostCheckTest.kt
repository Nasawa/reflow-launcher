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
}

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
}

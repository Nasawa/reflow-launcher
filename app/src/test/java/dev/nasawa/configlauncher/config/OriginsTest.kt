package dev.nasawa.configlauncher.config

import org.junit.Assert.*
import org.junit.Test

/** #366 RW-7: one spelling per origin (reflow-widgets.md §5), the key the secret store will use. */
class OriginsTest {
    @Test fun spellingsOfOneOriginAgree() {
        val want = "https://ha.example:443"
        assertEquals(want, Origins.canonical("https://ha.example"))
        assertEquals(want, Origins.canonical("https://ha.example:443/"))
        assertEquals(want, Origins.canonical("https://HA.EXAMPLE"))
        assertEquals(want, Origins.canonical("HTTPS://Ha.Example:443"))
        assertEquals(want, Origins.ofUrl("https://ha.example/api/states/x?y=1"))
    }

    @Test fun defaultPortsAreExplicitAndOthersKept() {
        assertEquals("http://ha.lan:80", Origins.canonical("http://ha.lan"))
        assertEquals("http://192.168.1.5:8123", Origins.canonical("http://192.168.1.5:8123"))
        assertEquals("http://[fe80::1]:80", Origins.canonical("http://[fe80::1]"))
        assertEquals("http://[fe80::1]:8123", Origins.ofUrl("http://[FE80::1]:8123/x"))
        // An http origin and an https origin of one host are different origins: a secret never crosses them.
        assertNotEquals(Origins.canonical("http://ha.example"), Origins.canonical("https://ha.example"))
    }

    @Test fun idnBecomesPunycode() {
        assertEquals("https://xn--bcher-kva.example:443", Origins.canonical("https://bücher.example"))
        assertEquals(Origins.canonical("https://BÜCHER.example"), Origins.canonical("https://xn--bcher-kva.example"))
    }

    @Test fun anOriginHasNoPathUserinfoQueryOrFragment() {
        for (s in listOf("https://ha.example/api", "https://user@ha.example", "https://user:pw@ha.example", "https://ha.example?x=1",
            "https://ha.example#f", "https://ha.example:0", "https://ha.example:65536", "https://ha.example:", "https://ha.example:x",
            "ftp://ha.example", "ha.example", "https://", "https:///x", "https://ha_example", "https://-a.example", "https://ha.example\\x")) {
            assertNull(s, Origins.canonical(s))
        }
    }

    @Test fun compressedAndExpandedIpv6AreOneOrigin() {
        assertEquals("https://[::1]:443", Origins.canonical("https://[::1]"))
        assertEquals(Origins.canonical("https://[::1]"), Origins.canonical("https://[0:0:0:0:0:0:0:1]"))
        assertEquals(Origins.canonical("https://[2001:db8::1]"), Origins.canonical("https://[2001:0db8:0000:0000:0000:0000:0000:0001]"))
        assertEquals("https://[2001:db8::1]:443", Origins.canonical("https://[2001:0db8:0000:0000:0000:0000:0000:0001]"))
        assertEquals(Origins.canonical("https://[::ffff:192.0.2.1]"), Origins.canonical("https://[0:0:0:0:0:ffff:c000:201]"))
        assertEquals("https://[::ffff:192.0.2.1]:443", Origins.canonical("https://[::ffff:192.0.2.1]"))
        assertEquals(Origins.ofUrl("http://[FE80:0:0:0:0:0:0:1]:8123/x"), Origins.canonical("http://[fe80::1]:8123"))
        assertNull(Origins.canonical("https://[::1%lo]"))
        assertNull(Origins.canonical("https://[gggg::1]"))
        // IPv4-compatible dotted quads (any valid position) must match Python's ipaddress form.
        assertEquals("https://[::c000:201]:443", Origins.canonical("https://[::192.0.2.1]"))
        assertEquals(Origins.canonical("https://[::192.0.2.1]"), Origins.canonical("https://[0:0:0:0:0:0:192.0.2.1]"))
        assertEquals("https://[::1]:443", Origins.canonical("https://[::0.0.0.1]"))
        assertEquals(Origins.canonical("https://[::0.0.0.1]"), Origins.canonical("https://[0:0:0:0:0:0:0.0.0.1]"))
        assertEquals("https://[::ffff:192.0.2.1]:443", Origins.canonical("https://[::ffff:192.0.2.1]"))
        assertEquals(Origins.canonical("https://[::ffff:192.0.2.1]"), Origins.canonical("https://[0:0:0:0:0:ffff:192.0.2.1]"))
        assertEquals("https://[2001:db8::c000:201]:443", Origins.canonical("https://[2001:db8::192.0.2.1]"))
        assertNull(Origins.canonical("https://[::ffff:192.0.2.999]"))
        assertNull(Origins.canonical("https://[::192.0.2.999]"))
        // IPv4 and IPv4-mapped IPv6 are different origins; a secret for one is never offered to the other.
        assertNotEquals(Origins.canonical("https://192.0.2.1"), Origins.canonical("https://[::ffff:192.0.2.1]"))
        assertNotEquals(Origins.canonical("http://192.0.2.1"), Origins.canonical("http://[::ffff:192.0.2.1]"))
    }

    @Test fun aUrlWithUserinfoOrNoHostHasNoOrigin() {
        assertNull(Origins.ofUrl("https://user@ha.example/x"))
        assertNull(Origins.ofUrl("https://ha.example@evil.example/x"))
        assertNull(Origins.ofUrl("javascript:alert(1)"))
        assertNull(Origins.ofUrl("https:ha.example"))
        assertNull(Origins.ofUrl("//ha.example/x"))
    }

    @Test fun aLongDigitRunInADottedQuadIsRefusedNotAnException() {
        assertNull(Origins.ofUrl("http://[::ffff:1.2.3.99999999999]/x"))
        assertNull(Origins.ofUrl("http://[::ffff:1.2.3.04]/x"))
        assertNull(Origins.ofUrl("http://[::ffff:1.2.3.256]/x"))
    }
}

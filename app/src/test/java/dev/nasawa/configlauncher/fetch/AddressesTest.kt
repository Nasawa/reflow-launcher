package dev.nasawa.configlauncher.fetch

import dev.nasawa.configlauncher.fetch.Addresses.Kind
import org.junit.Assert.*
import org.junit.Test

/** #368 RW-8, reflow-widgets.md §6.5: which addresses plain http may connect to, and which are refused for http and https. Addresses are literals; no DNS. */
class AddressesTest {
    private fun kind(s: String) = Addresses.classify(FakeDns.addr(s))

    @Test fun theSpecsLanAddressesPass() {
        for (a in listOf("192.168.1.5", "10.0.0.2", "10.255.255.255", "172.16.0.1", "172.31.255.254", "192.168.0.1", "127.0.0.1", "127.1.2.3",
            "169.254.1.1", "169.254.0.1", "100.64.0.5", "100.64.0.0", "100.127.255.255", "::1", "fe80::1", "febf::1", "fc00::1", "fd12:3456::7", "fdff::1"))
            assertEquals(a, Kind.Lan, kind(a))
    }

    @Test fun publicAddressesAreNotLan() {
        for (a in listOf("8.8.8.8", "93.184.216.34", "1.1.1.1", "172.15.0.1", "172.32.0.1", "100.63.255.255", "100.128.0.1", "192.167.1.1", "192.169.0.1",
            "11.0.0.1", "126.255.255.255", "128.0.0.1", "169.253.1.1", "169.255.1.1", "2001:4860:4860::8888", "2606:4700::1111", "fec0::1", "fbff::1", "fe00::1", "0.0.0.0", "255.255.255.255", "224.0.0.1", "::", "ff02::1"))
            assertEquals(a, Kind.Public, kind(a))
    }

    @Test fun theMetadataAddressesAreAlwaysRefused() {
        assertEquals(Kind.Metadata, kind("169.254.169.254"))
        assertEquals(Kind.Metadata, kind("fd00:ec2::254"))
        assertEquals(Kind.Metadata, kind("FD00:EC2:0:0:0:0:0:254"))
        // The neighbours are an ordinary link-local and unique-local address.
        assertEquals(Kind.Lan, kind("169.254.169.253")); assertEquals(Kind.Lan, kind("169.254.169.255")); assertEquals(Kind.Lan, kind("169.254.170.254"))
        assertEquals(Kind.Lan, kind("fd00:ec2::253")); assertEquals(Kind.Lan, kind("fd00:ec2::255")); assertEquals(Kind.Lan, kind("fd00:ec3::254"))
    }

    @Test fun anIpv4MappedAddressIsClassifiedAsItsEmbeddedIpv4() {
        // The JDK turns ::ffff:a.b.c.d into an IPv4 address, so build the 16 bytes by hand as well.
        fun mapped(v4: String) = ByteArray(10) + byteArrayOf(-1, -1) + FakeDns.addr(v4).address
        assertEquals(Kind.Lan, kind("::ffff:192.168.1.5")); assertEquals(Kind.Lan, Addresses.classify(mapped("192.168.1.5")))
        assertEquals(Kind.Public, kind("::ffff:8.8.8.8")); assertEquals(Kind.Public, Addresses.classify(mapped("8.8.8.8")))
        assertEquals(Kind.Metadata, kind("::ffff:169.254.169.254")); assertEquals(Kind.Metadata, Addresses.classify(mapped("169.254.169.254")))
        assertEquals(Kind.Lan, Addresses.classify(mapped("100.64.0.5"))); assertEquals(Kind.Lan, Addresses.classify(mapped("127.0.0.1")))
    }

    @Test fun aNat64AddressIsClassifiedAsItsEmbeddedIpv4() {
        assertEquals(Kind.Lan, kind("64:ff9b::c0a8:105"))            // 192.168.1.5
        assertEquals(Kind.Public, kind("64:ff9b::808:808"))          // 8.8.8.8
        assertEquals(Kind.Metadata, kind("64:ff9b::a9fe:a9fe"))      // 169.254.169.254
        assertEquals(Kind.Lan, kind("64:ff9b::a00:2"))               // 10.0.0.2
        assertEquals(Kind.Lan, kind("64:ff9b::6440:5"))              // 100.64.0.5
        assertEquals(Kind.Lan, kind("64:ff9b::7f00:1"))              // 127.0.0.1
    }

    @Test fun onlyTheExactMappedAndNat64PrefixesAreUnwrapped() {
        // 64:ff9b:1::/48 (local-use NAT64) and an address with a bit set inside the zero run are ordinary IPv6, here public.
        assertEquals(Kind.Public, kind("64:ff9b:1::c0a8:105"))
        assertEquals(Kind.Public, kind("64:ff9b:0:1::c0a8:105"))
        assertEquals(Kind.Public, kind("::fffe:c0a8:105"))
        assertEquals(Kind.Public, kind("1::ffff:c0a8:105"))
    }

    @Test fun aLiteralHostIsParsedWithoutDnsAndANameIsNot() {
        assertNotNull(Addresses.literal("192.168.1.5")); assertNotNull(Addresses.literal("[fe80::1]")); assertNotNull(Addresses.literal("[64:ff9b::808:808]"))
        assertNull(Addresses.literal("ha.lan")); assertNull(Addresses.literal("example.com")); assertNull(Addresses.literal("deadbeef")); assertNull(Addresses.literal("1.2.3"))
        assertNull(Addresses.literal("999.1.1.1")); assertNull(Addresses.literal("1.2.3.4.5"))
    }

    @Test fun aDottedQuadFollowsTheOriginParsersRules() {
        // Same rules as Origins: ASCII digits, no leading zero, 0..255. Each case kills one mutant of the parser.
        assertEquals("255.255.255.255", Addresses.literal("255.255.255.255")!!.hostAddress); assertEquals("0.0.0.0", Addresses.literal("0.0.0.0")!!.hostAddress)
        for (bad in listOf("256.1.1.1", "1.1.1.256", "300.1.1.1", "1000.1.1.1",       // the bound is 255, not 256
            "0001.1.1.1", "00.1.1.1", "01.1.1.1", "1.1.1.00", "010.0.0.1", "1.2.3.010",      // no leading zero (010 is not 8)
            "99999999999.1.1.1", "1.1.1.99999999999",                                    // a long digit run is null, not a NumberFormatException
            "\uFF11.1.1.1", "\u0661.1.1.1", "1.1.1.\u0661",                                  // fullwidth and Arabic-Indic digits are not ASCII digits
            "127.1", "0x7f.0.0.1", "0x7f.0x0.0x0.0x1", "2130706433", "1.1.1",     // look numeric but aren't dotted-decimal IPv4: no literal, no pre-check
            "1..1.1", ".1.1.1", "1.1.1.", "+1.1.1.1", "-1.1.1.1", " 1.1.1.1"))
            assertNull(bad, Addresses.literal(bad))
    }

    @Test fun onlyTheExactMetadataIpv6AddressIsMetadata() {
        val meta = FakeDns.addr("fd00:ec2::254").address
        assertEquals(Kind.Metadata, Addresses.classify(meta))
        // Changing any single byte makes it an ordinary unique-local address: no byte of the zero run, or either end, is skipped.
        for (i in 0 until 16) {
            val b = meta.copyOf(); b[i] = (b[i].toInt() xor 1).toByte()
            val k = Addresses.classify(b)
            assertNotEquals("byte $i", Kind.Metadata, k)
            assertEquals("byte $i", Kind.Lan, k)       // still fc00::/7 unless it changed the first byte out of it
        }
    }

    @Test fun aWrongSizeIsPublicSoHttpRefusesIt() {
        assertEquals(Kind.Public, Addresses.classify(ByteArray(5)))
    }

    @Test fun loopbackIsThisPhoneItselfAndNothingElseIs() {
        // #535 item 2
        for (a in listOf("127.0.0.1", "127.1.2.3", "127.255.255.255", "::1", "::ffff:127.0.0.1", "::ffff:7f00:1"))
            assertTrue(a, Addresses.isLoopback(FakeDns.addr(a)))
        // Grace #547: a NAT64 address goes out to the NAT64 gateway, so it is not this phone, even with 127.x inside.
        for (a in listOf("192.168.1.5", "10.0.0.2", "169.254.1.1", "126.255.255.255", "128.0.0.1", "fe80::1", "fc00::1", "::", "8.8.8.8", "::ffff:192.168.1.5",
            "64:ff9b::7f00:1", "64:ff9b::7f00:2", "64:ff9b::c0a8:105"))
            assertFalse(a, Addresses.isLoopback(FakeDns.addr(a)))
    }
}

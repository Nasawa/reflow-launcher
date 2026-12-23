package dev.nasawa.configlauncher.fetch

import java.net.InetAddress

/**
 * What an address is for the transport rules (reflow-widgets.md §6.5, #368 RW-8). Pure: no DNS, no clock.
 *
 *  - [Kind.Metadata]: `169.254.169.254` and `fd00:ec2::254`. Refused for http **and** https.
 *  - [Kind.Lan]: RFC 1918 (`10/8`, `172.16/12`, `192.168/16`), link-local (`169.254/16`, `fe80::/10`), loopback (`127/8`, `::1`),
 *    IPv6 unique-local (`fc00::/7`) and CGNAT `100.64/10`. The only addresses plain http may connect to.
 *  - [Kind.Public]: everything else, including the unspecified, multicast and broadcast addresses. http is refused; https is allowed.
 *
 * An IPv4-mapped address (`::ffff:a.b.c.d`) and a NAT64 address in `64:ff9b::/96` are classified as the **embedded IPv4**,
 * on the allow and the deny side alike. So `::ffff:192.168.1.5` and `64:ff9b::c0a8:105` are LAN, `::ffff:8.8.8.8` and
 * `64:ff9b::808:808` are public, and `::ffff:169.254.169.254` and `64:ff9b::a9fe:a9fe` are metadata.
 */
object Addresses {
    enum class Kind { Metadata, Lan, Public }

    fun classify(a: InetAddress): Kind = classify(a.address)

    /** [bytes] is 4 bytes (IPv4) or 16 (IPv6). Anything else is [Kind.Public] (and so refused for http). */
    fun classify(bytes: ByteArray): Kind = when (bytes.size) {
        4 -> v4(bytes)
        16 -> embedded(bytes)?.let(::v4) ?: v6(bytes)
        else -> Kind.Public
    }

    /** The IPv4 inside an IPv4-mapped (`::ffff:0:0/96`) or NAT64 (`64:ff9b::/96`) address, else null. */
    private fun embedded(b: ByteArray): ByteArray? {
        fun zeros(from: Int, to: Int) = (from until to).all { b[it].toInt() == 0 }
        val mapped = zeros(0, 10) && b[10].toInt() and 0xff == 0xff && b[11].toInt() and 0xff == 0xff
        val nat64 = b[0].toInt() == 0x00 && b[1].toInt() == 0x64 && (b[2].toInt() and 0xff) == 0xff && (b[3].toInt() and 0xff) == 0x9b && zeros(4, 12)
        return if (mapped || nat64) b.copyOfRange(12, 16) else null
    }

    private fun v4(b: ByteArray): Kind {
        val a = b[0].toInt() and 0xff; val c = b[1].toInt() and 0xff; val d = b[2].toInt() and 0xff; val e = b[3].toInt() and 0xff
        return when {
            a == 169 && c == 254 && d == 169 && e == 254 -> Kind.Metadata
            a == 10 || a == 127 -> Kind.Lan
            a == 172 && c in 16..31 -> Kind.Lan
            a == 192 && c == 168 -> Kind.Lan
            a == 169 && c == 254 -> Kind.Lan
            a == 100 && c in 64..127 -> Kind.Lan            // CGNAT 100.64/10
            else -> Kind.Public
        }
    }

    private fun v6(b: ByteArray): Kind {
        val first = b[0].toInt() and 0xff; val second = b[1].toInt() and 0xff
        // fd00:ec2::254
        val metadata = first == 0xfd && second == 0x00 && b[2].toInt() == 0x0e && (b[3].toInt() and 0xff) == 0xc2 &&
            (4 until 14).all { b[it].toInt() == 0 } && b[14].toInt() == 0x02 && (b[15].toInt() and 0xff) == 0x54
        return when {
            metadata -> Kind.Metadata
            (4 until 16).all { b[it].toInt() == 0 } && (0 until 4).all { b[it].toInt() == 0 } -> Kind.Public   // ::
            (0 until 15).all { b[it].toInt() == 0 } && b[15].toInt() == 1 -> Kind.Lan                          // ::1
            first == 0xfe && (second and 0xc0) == 0x80 -> Kind.Lan                                           // fe80::/10
            (first and 0xfe) == 0xfc -> Kind.Lan                                                              // fc00::/7
            else -> Kind.Public
        }
    }

    /**
     * #535: loopback (`127/8`, `::1`, and IPv4-mapped `::ffff:127.x`): this phone itself, not a network. A NAT64 address
     * (`64:ff9b::/96`) is not: it goes out over the network to the NAT64 gateway, even when it embeds `127.x`.
     */
    fun isLoopback(a: InetAddress): Boolean {
        val b = a.address
        val mapped = b.size == 16 && (0 until 10).all { b[it].toInt() == 0 } && b[10].toInt() and 0xff == 0xff && b[11].toInt() and 0xff == 0xff
        val v4 = when { b.size == 4 -> b; mapped -> b.copyOfRange(12, 16); else -> null }
        if (v4 != null) return (v4[0].toInt() and 0xff) == 127
        return b.size == 16 && (0 until 15).all { b[it].toInt() == 0 } && b[15].toInt() == 1
    }

    /** A literal address (dotted IPv4, or an IPv6 in brackets or not), parsed without DNS; null for a name (or a malformed number, which is never looked up). */
    fun literal(host: String): InetAddress? {
        val h = host.removePrefix("[").removeSuffix("]")
        val parts = h.split('.')
        if (parts.size == 4 && parts.all { it.isNotEmpty() && it.all { c -> c in '0'..'9' } }) {
            // Same rules as the origin parser: ASCII digits only, no leading zero (`010` is not 8), 0..255. The length check keeps
            // `toInt` from throwing on a long digit run.
            if (parts.any { it.length > 3 || (it.length > 1 && it[0] == '0') }) return null
            val n = parts.map { it.toInt() }
            return if (n.all { it in 0..255 }) InetAddress.getByAddress(ByteArray(4) { n[it].toByte() }) else null
        }
        // A ':' makes the JDK parse it as an IPv6 literal, never as a name to look up.
        if (':' !in h || !h.all { it in "0123456789abcdefABCDEF:." }) return null
        return try { InetAddress.getByName(h) } catch (_: Exception) { null }
    }
}

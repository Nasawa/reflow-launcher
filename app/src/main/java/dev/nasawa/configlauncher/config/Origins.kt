package dev.nasawa.configlauncher.config

import java.net.IDN

/**
 * Origin canonicalization (reflow-widgets.md §5, #366 RW-7): one spelling for `net.fetch` `origins[]`, a source URL's
 * origin and, later, the secret-store key. `scripts/validate.py` mirrors this (`canonical_origin`, `origin_of_url`).
 *
 * Lowercase scheme and host, IDN to punycode, the default port made explicit (`https` 443, `http` 80), no path, no
 * userinfo, no trailing slash. So `https://ha.example`, `https://ha.example:443/` and `https://HA.EXAMPLE` are one
 * origin: `https://ha.example:443`. Only `http` and `https` are origins. A bracketed IPv6 literal keeps its brackets and is written in RFC 5952 compressed form, so ::1 and 0:0:0:0:0:0:0:1 are one origin. No DNS is used.
 */
object Origins {
    private val LABEL = Regex("^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?$")
    private val HEAD = Regex("^([A-Za-z][A-Za-z0-9+.-]*)://([^/?#]*)(.*)$", RegexOption.DOT_MATCHES_ALL)
    private val PORT = Regex("^[0-9]{1,5}$")

    /** An `origins[]` entry: `scheme://host[:port]`, optionally with a lone trailing slash. Null if it is anything else. */
    fun canonical(s: String): String? {
        val m = HEAD.matchEntire(s) ?: return null
        if (m.groupValues[3].isNotEmpty() && m.groupValues[3] != "/") return null
        return build(m.groupValues[1], m.groupValues[2])
    }

    /** The canonical origin of a request `url` (it may have a path and a query), or null when it isn't an http(s) URL with a host. */
    fun ofUrl(url: String): String? {
        val m = HEAD.matchEntire(url) ?: return null
        val rest = m.groupValues[3]
        if (rest.isNotEmpty() && rest[0] != '/' && rest[0] != '?' && rest[0] != '#') return null
        return build(m.groupValues[1], m.groupValues[2])
    }

    private fun build(schemeIn: String, authority: String): String? {
        val scheme = schemeIn.lowercase()
        if (scheme != "http" && scheme != "https") return null
        if ('@' in authority || '\\' in authority || authority.isEmpty()) return null
        val host: String
        val portText: String?
        if (authority.startsWith("[")) {
            val close = authority.indexOf(']')
            if (close < 0) return null
            val raw = authority.substring(0, close + 1).lowercase()
            val tail = authority.substring(close + 1)
            if (tail.isNotEmpty() && !tail.startsWith(":")) return null
            portText = tail.removePrefix(":").takeIf { tail.isNotEmpty() }
            host = canonIpv6(raw) ?: return null
        } else {
            val colon = authority.indexOf(':')
            val rawHost = if (colon < 0) authority else authority.substring(0, colon)
            portText = if (colon < 0) null else authority.substring(colon + 1)
            host = asciiHost(rawHost) ?: return null
        }
        val port = if (portText == null) (if (scheme == "https") 443 else 80) else {
            if (!PORT.matches(portText)) return null
            portText.toInt().takeIf { it in 1..65535 } ?: return null
        }
        return "$scheme://$host:$port"
    }

    private fun asciiHost(raw: String): String? {
        if (raw.isEmpty()) return null
        val ascii = if (raw.all { it.code < 128 }) raw.lowercase() else try { IDN.toASCII(raw, 0).lowercase() } catch (_: IllegalArgumentException) { return null }
        if (ascii.isEmpty() || ascii.length > 253) return null
        return ascii.takeIf { h -> h.split('.').all { LABEL.matches(it) } }
    }
    /** Literal-only IPv6 canonicalization (no DNS): RFC 5952 compressed form, IPv4-mapped kept dotted. */
    private fun canonIpv6(bracketed: String): String? {
        val inner = bracketed.substring(1, bracketed.length - 1)
        if (inner.isEmpty() || '%' in inner) return null
        val groups = expandIpv6(inner) ?: return null
        return "[" + compressIpv6(groups) + "]"
    }

    private fun expandIpv6(s: String): IntArray? {
        var head = s
        var v4: IntArray? = null
        if ('.' in s) {
            val i = s.lastIndexOf(':')
            if (i < 0) return null
            v4 = parseIpv4(s.substring(i + 1)) ?: return null
            // "::192.0.2.1" must leave head "::", not a lone ":". A dotted quad is the last 32 bits.
            head = if (i > 0 && s[i - 1] == ':') s.substring(0, i + 1) else s.substring(0, i)
        }
        val need = if (v4 != null) 6 else 8
        if (head.startsWith(":") && !head.startsWith("::")) return null
        if (head.endsWith(":") && !head.endsWith("::")) return null
        val dc = head.indexOf("::")
        val left: List<Int>
        val right: List<Int>
        if (dc >= 0) {
            if (head.indexOf("::", dc + 2) >= 0) return null
            left = parseHexGroups(head.substring(0, dc)) ?: return null
            right = parseHexGroups(head.substring(dc + 2)) ?: return null
            if (left.size + right.size >= need) return null
        } else {
            left = parseHexGroups(head) ?: return null
            if (left.size != need) return null
            right = emptyList()
        }
        val zeros = need - left.size - right.size
        val out = IntArray(8)
        var i = 0
        for (g in left) out[i++] = g
        i += zeros
        for (g in right) out[i++] = g
        if (v4 != null) { out[6] = v4[0]; out[7] = v4[1] }
        return out
    }

    private fun parseHexGroups(s: String): List<Int>? {
        if (s.isEmpty()) return emptyList()
        val parts = s.split(':')
        val out = ArrayList<Int>(parts.size)
        for (part in parts) {
            if (part.isEmpty() || part.length > 4 || part.any { it !in '0'..'9' && it !in 'a'..'f' }) return null
            out.add(part.toInt(16))
        }
        return out
    }

    private fun parseIpv4(s: String): IntArray? {
        val p = s.split('.')
        if (p.size != 4) return null
        val o = IntArray(4)
        for (i in 0..3) {
            val part = p[i]
            if (part.isEmpty() || part.length > 3 || (part.length > 1 && part[0] == '0') || part.any { it !in '0'..'9' }) return null   // length: `toInt` can't throw on a long run
            val n = part.toInt()
            if (n !in 0..255) return null
            o[i] = n
        }
        return intArrayOf((o[0] shl 8) or o[1], (o[2] shl 8) or o[3])
    }

    private fun compressIpv6(g: IntArray): String {
        // IPv4-mapped keeps the dotted tail, as Python's ipaddress does. ::1 stays compressed hex, not ::0.0.0.1.
        if (g[0] == 0 && g[1] == 0 && g[2] == 0 && g[3] == 0 && g[4] == 0 && g[5] == 0xffff) {
            val a = g[6] shr 8; val b = g[6] and 0xff; val c = g[7] shr 8; val d = g[7] and 0xff
            return "::ffff:$a.$b.$c.$d"
        }
        var bestStart = -1; var bestLen = 0; var i = 0
        while (i < 8) {
            if (g[i] == 0) {
                val start = i
                while (i < 8 && g[i] == 0) i++
                val len = i - start
                if (len > bestLen) { bestStart = start; bestLen = len }
            } else i++
        }
        fun hex(from: Int, to: Int) = (from until to).joinToString(":") { g[it].toString(16) }
        if (bestLen < 2) return hex(0, 8)
        return hex(0, bestStart) + "::" + hex(bestStart + bestLen, 8)
    }

}

package dev.nasawa.configlauncher.config

import java.net.IDN

/**
 * Origin canonicalization (reflow-widgets.md §5, #366 RW-7): one spelling for `net.fetch` `origins[]`, a source URL's
 * origin and, later, the secret-store key. `scripts/validate.py` mirrors this (`canonical_origin`, `origin_of_url`).
 *
 * Lowercase scheme and host, IDN to punycode, the default port made explicit (`https` 443, `http` 80), no path, no
 * userinfo, no trailing slash. So `https://ha.example`, `https://ha.example:443/` and `https://HA.EXAMPLE` are one
 * origin: `https://ha.example:443`. Only `http` and `https` are origins. A bracketed IPv6 literal keeps its brackets.
 */
object Origins {
    private val LABEL = Regex("^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?$")
    private val IPV6 = Regex("^\\[[0-9a-f:.]{2,45}]$")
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
            host = authority.substring(0, close + 1).lowercase()
            val tail = authority.substring(close + 1)
            if (tail.isNotEmpty() && !tail.startsWith(":")) return null
            portText = tail.removePrefix(":").takeIf { tail.isNotEmpty() }
            if (!IPV6.matches(host)) return null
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
}

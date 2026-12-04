package dev.nasawa.configlauncher.card

import dev.nasawa.configlauncher.config.Bindings
import java.net.IDN
import java.net.URI
import java.util.Locale

/**
 * #362 RW-2 (ux.md §17.9 "Link taps", reflow-widgets.md §5.1): what a `ui.openUrl` tap does. Pure.
 *
 * The URL template is resolved at tap time and the **resolved** string is checked, in this order: blocked (scheme other
 * than https/http, scheme-relative or unparseable, user info), empty or not a web address, a match for the card's
 * `source` or an Always-allow site (opens straight away), anything else (the confirm sheet, every time).
 * Nothing here opens anything: the caller builds `Intent(ACTION_VIEW, uri)` with CATEGORY_BROWSABLE, never `Intent.parseUri`.
 */
object CardLinks {
    enum class Warn(val code: String) {
        Scheme("warn_tap_scheme"), Userinfo("warn_tap_userinfo"), Empty("warn_tap_empty"), Host("warn_tap_host")
    }

    sealed interface Decision {
        /** Opens with no sheet. */
        data class Open(val url: String) : Decision
        /** Confirm sheet. [host] is the punycode host; [alwaysOrigin] is `scheme://host` for the Always-allow list; [alwaysLabel] is the checkbox text (host, or `http://host`). */
        data class Confirm(val url: String, val host: String, val alwaysOrigin: String, val alwaysLabel: String, val http: Boolean) : Decision
        /** Nothing opens. [snackbar] is which snackbar to show: a value that isn't a web address is treated like an empty one (ux.md §17.9 step 2). */
        data class Refused(val warn: Warn, val warning: String, val snackbar: Snackbar) : Decision
    }

    enum class Snackbar { Blocked, Empty }

    /** status.json copy (English in code, ux.md §17.13). */
    fun warning(warn: Warn, path: String, scheme: String, template: String, resolved: String): String = when (warn) {
        Warn.Scheme -> "$path: the tap link uses \"$scheme:\", which widgets can't open, so the tap was ignored. Use https or http."
        Warn.Userinfo -> "$path: the tap link has a user name or password in it, so the tap was ignored."
        Warn.Empty -> "$path: the tap link $template has no value, so the tap was ignored."
        Warn.Host -> "$path: the tap link \"$resolved\" isn't a valid web address, so the tap was ignored."
    }

    private val SCHEME = Regex("^([A-Za-z][A-Za-z0-9+.-]*):")
    private val BIDI = Regex("[\\u200B-\\u200F\\u202A-\\u202E\\u2066-\\u2069\\uFEFF]")

    /** A parsed resolved URL: lower-case scheme, punycode host, port if not the default. [rooted] is a host written with a trailing dot (`example.com.`). */
    data class Parsed(val scheme: String, val host: String, val port: Int?, val userinfo: Boolean, val rooted: Boolean = false)

    /** `source` as an origin (`https://host`, `http://host`, bare host = https), lower-cased. */
    fun sourceOrigin(source: String?): String? {
        val s = source?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return null
        return if (s.startsWith("http://") || s.startsWith("https://")) s else "https://$s"
    }

    private fun punycode(host: String): String? = try {
        IDN.toASCII(host, IDN.ALLOW_UNASSIGNED).lowercase(Locale.ROOT)
    } catch (_: Exception) { null }

    private val HOSTNAME = Regex("^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)*$")

    /**
     * Resolve [template] against [env] and decide. [path] names the tap in warnings (`elements[2].layouts.4x3[1].tap`).
     * [source] is the card's `source`; [allowed] answers "is this scheme + host in the Always-allow list".
     */
    fun decide(template: String, env: Bindings.Env, path: String, source: String?, allowed: (String) -> Boolean): Decision {
        // A token inside a longer URL is percent-encoded; a token that is the whole URL stays raw (RW-9b). Only a token with no value is "no value": a literal "—" in the URL is just a character.
        val v = Bindings.expandUrl(template, env)
        val raw = BIDI.replace(v.text, "").trim()
        if (v.empty || raw.isEmpty() || v.missing) return refuse(Warn.Empty, path, "", template, raw, Snackbar.Empty)
        val scheme = SCHEME.find(raw)?.groupValues?.get(1)?.lowercase(Locale.ROOT)
        // Scheme-relative `//example.com/path`, no scheme at all, or any scheme but http(s): blocked.
        if (scheme == null || (scheme != "https" && scheme != "http")) return refuse(Warn.Scheme, path, scheme.orEmpty(), template, raw, Snackbar.Blocked)
        if (!raw.regionMatches(scheme.length, "://", 0, 3, ignoreCase = false)) return refuse(Warn.Scheme, path, scheme, template, raw, Snackbar.Blocked)
        val p = parse(raw, scheme) ?: return refuse(Warn.Host, path, scheme, template, raw, Snackbar.Empty)
        if (p.userinfo) return refuse(Warn.Userinfo, path, scheme, template, raw, Snackbar.Blocked)
        val origin = origin(p)
        val hostOnly = "$scheme://${p.host}"
        val src = sourceOrigin(source)
        // `example.com.` is the same machine but not the same site string: it never matches `source` or an Always-allow entry, so the sheet asks (RW-9b N2).
        val matchesSource = src != null && p.port == null && !p.rooted && src == hostOnly
        if (matchesSource || (!p.rooted && allowed(origin))) return Decision.Open(raw)
        return Decision.Confirm(raw, p.host, origin, if (scheme == "http") origin else p.host, scheme == "http")
    }

    private fun origin(p: Parsed) = "${p.scheme}://${p.host}" + (p.port?.let { ":$it" } ?: "")

    private fun refuse(w: Warn, path: String, scheme: String, template: String, resolved: String, s: Snackbar) =
        Decision.Refused(w, warning(w, path, scheme, template, resolved), s)

    /** Parses `scheme://[userinfo@]host[:port]/…`; null when the host or port isn't legal. */
    fun parse(raw: String, scheme: String): Parsed? {
        val rest = raw.substring(scheme.length + 3)
        val end = rest.indexOfAny(charArrayOf('/', '?', '#')).let { if (it < 0) rest.length else it }
        var auth = rest.substring(0, end)
        val userinfo = '@' in auth
        if (userinfo) auth = auth.substringAfterLast('@')
        var port: Int? = null
        if (auth.startsWith("[")) return null // IPv6 literals are not accepted as a site
        val colon = auth.lastIndexOf(':')
        var host = auth
        if (colon >= 0) {
            host = auth.substring(0, colon)
            val ps = auth.substring(colon + 1)
            if (ps.isNotEmpty()) {
                val n = ps.toIntOrNull() ?: return null
                if (n !in 1..65535) return null
                port = n.takeIf { !(scheme == "https" && it == 443) && !(scheme == "http" && it == 80) }
            }
        }
        val rooted = host.endsWith(".")
        val h = host.removeSuffix(".").takeIf { it.isNotEmpty() && !it.endsWith(".") }?.let(::punycode) ?: return null
        if (!HOSTNAME.matches(h)) return null
        try { URI(raw) } catch (_: Exception) { /* a space or similar: still decided on the host, the browser will cope */ }
        return Parsed(scheme, h, port, userinfo, rooted)
    }

    /**
     * #430: the link's host in canonical form for TalkBack (`Open %1$s`). Punycode, lower-case, no scheme,
     * path, query or fragment. Null when the host can't be shown (missing token, blocked scheme, unparseable).
     */
    fun spokenHost(template: String, env: Bindings.Env): String? {
        val v = Bindings.expandUrl(template, env)
        val raw = BIDI.replace(v.text, "").trim()
        if (v.empty || raw.isEmpty() || v.missing) return null
        val scheme = SCHEME.find(raw)?.groupValues?.get(1)?.lowercase(Locale.ROOT) ?: return null
        if (scheme != "https" && scheme != "http") return null
        if (!raw.regionMatches(scheme.length, "://", 0, 3, ignoreCase = false)) return null
        return parse(raw, scheme)?.host
    }

    /**
     * Middle-truncate [url] to about [max] characters: the scheme and host are never cut, the `…` goes in the path and
     * the end is kept (ux.md §17.9).
     */
    fun truncate(url: String, max: Int, tail: Int = 14): String {
        if (url.length <= max) return url
        val schemeEnd = url.indexOf("://").let { if (it < 0) 0 else it + 3 }
        val hostEnd = url.indexOfAny(charArrayOf('/', '?', '#'), schemeEnd).let { if (it < 0) url.length else it }
        val keep = max - hostEnd - 1 - tail
        if (hostEnd >= url.length) return url
        if (keep < 0) return url.substring(0, hostEnd) + "…" + url.takeLast(minOf(tail, url.length - hostEnd))
        return url.substring(0, hostEnd + keep) + "…" + url.takeLast(tail)
    }
}

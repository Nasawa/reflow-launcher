package dev.nasawa.configlauncher.secrets

import dev.nasawa.configlauncher.config.Card
import dev.nasawa.configlauncher.config.Origins

/**
 * Request-time `auth` placement (#366 RW-7, reflow-widgets.md §5): the one place a stored secret value turns into part
 * of an outgoing request. `bearer` is `Authorization: Bearer <value>`, `header` is a named header, `query` is a named,
 * percent-encoded query parameter. The value is never in the source's `url` string, and nothing here logs.
 *
 * Fails closed. A secret is looked up for the origin of the very URL being requested ([SecretStore.getForUrl]), so a
 * redirect hop, a lookalike host or another port finds nothing and gets [Placed.NeedsSecret]. A value the server
 * refused ([SecretStore.isRejected], §6.3) is not sent again until it is re-entered: [Placed.Rejected]. Anything
 * malformed (not an http(s) URL, a bad or reserved header name, a name set twice, a query name already in the url, too
 * many entries) is [Placed.Refused] with no value read at all.
 *
 * The HTTP client (#368) calls this once per request and once more for each redirect hop it follows, and sends
 * [Placed.Ok.requestUrl] and [Placed.Ok.headers]; it logs only [Placed.Ok.logUrl].
 */
object AuthPlacement {
    /** One `auth[]` entry as declared on the source: [name] is the header or query name, null for `bearer`. */
    data class Auth(val secret: String, val how: String, val name: String? = null)

    sealed interface Placed {
        /**
         * [requestUrl] holds the value when a `query` entry is used, and [headers] holds it for `bearer` and `header`:
         * both are for the HTTP client's request only. [logUrl] is origin plus path, never a query. [toString] is masked.
         */
        class Ok(val requestUrl: String, val headers: Map<String, String>, val logUrl: String) : Placed {
            override fun toString() = "Placed.Ok(${SecretValue.MASK})"
        }
        /** No value for this name at this URL's origin (never entered, can't be opened, or the URL is at another origin). */
        data class NeedsSecret(val name: String) : Placed
        /** The stored value was marked rejected by the server; enter a new one. */
        data class Rejected(val name: String) : Placed
        /** The declaration or URL is not usable; nothing was read from the store. */
        data object Refused : Placed
    }

    /** [headers] are the source's literal `headers` (already validated); [auth] its `auth[]`, in order. */
    fun place(url: String, headers: Map<String, String>, auth: List<Auth>, store: SecretStore): Placed {
        val origin = Origins.ofUrl(url) ?: return Placed.Refused
        if (auth.size > Card.MAX_AUTH) return Placed.Refused
        val frag = url.indexOf('#')
        val noFrag = if (frag >= 0) url.substring(0, frag) else url
        val q = noFrag.indexOf('?')
        val base = if (q >= 0) noFrag.substring(0, q) else noFrag
        val existing = if (q >= 0) noFrag.substring(q + 1).split('&').filter { it.isNotEmpty() }.map { decodeName(it.substringBefore('=')) } else emptyList()

        // Shape first: no value is read until every entry is known to be well formed.
        val seenHeaders = HashSet<String>(); val seenQuery = HashSet<String>()
        val out = LinkedHashMap<String, String>()
        for ((k, v) in headers) {
            if (!Card.HEADER_NAME.matches(k) || Card.reservedHeader(k) || !seenHeaders.add(k.lowercase()) || hasControl(v)) return Placed.Refused
            out[k] = v
        }
        for (a in auth) {
            if (!Card.SECRET_NAME.matches(a.secret)) return Placed.Refused
            when (a.how) {
                "bearer" -> { if (a.name != null || !seenHeaders.add("authorization")) return Placed.Refused }
                "header" -> {
                    val n = a.name ?: return Placed.Refused
                    if (!Card.HEADER_NAME.matches(n) || Card.reservedHeader(n) || !seenHeaders.add(n.lowercase())) return Placed.Refused
                }
                "query" -> {
                    val n = a.name ?: return Placed.Refused
                    if (!Card.QUERY_NAME.matches(n) || !seenQuery.add(n) || n in existing) return Placed.Refused
                }
                else -> return Placed.Refused
            }
        }

        val values = ArrayList<String>(auth.size)
        for (a in auth) {
            if (store.isRejected(a.secret, origin)) return Placed.Rejected(a.secret)
            val v = store.getForUrl(a.secret, url) ?: return Placed.NeedsSecret(a.secret)
            val s = v.reveal()
            if (hasControl(s)) return Placed.Refused   // the store already refuses these; a header can't carry one
            values += s
        }

        var query = if (q >= 0) noFrag.substring(q) else ""
        auth.forEachIndexed { i, a ->
            when (a.how) {
                "bearer" -> out["Authorization"] = "Bearer " + values[i]
                "header" -> out[a.name!!] = values[i]
                else -> query += (if (query.isEmpty()) "?" else if (query == "?" || query.endsWith("&")) "" else "&") + a.name + "=" + encode(values[i])
            }
        }
        val requestUrl = base + query + if (frag >= 0) url.substring(frag) else ""
        return Placed.Ok(requestUrl, out, base)
    }

    /** The same set the value normalizer refuses ([SecretValues.hasControl]): a header or query value can't carry one. */
    private fun hasControl(s: String) = SecretValues.hasControl(s)

    private fun decodeName(s: String): String = try { java.net.URLDecoder.decode(s, "UTF-8") } catch (_: IllegalArgumentException) { s }

    /** RFC 3986 unreserved characters stay; everything else is %XX of its UTF-8 bytes. */
    private fun encode(s: String): String {
        val sb = StringBuilder()
        for (b in s.toByteArray(Charsets.UTF_8)) {
            val c = b.toInt() and 0xff
            if ((c in 'A'.code..'Z'.code) || (c in 'a'.code..'z'.code) || (c in '0'.code..'9'.code) || c == '-'.code || c == '.'.code || c == '_'.code || c == '~'.code) sb.append(c.toChar())
            else sb.append('%').append("0123456789ABCDEF"[c shr 4]).append("0123456789ABCDEF"[c and 15])
        }
        return sb.toString()
    }
}

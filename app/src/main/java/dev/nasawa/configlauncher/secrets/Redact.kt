package dev.nasawa.configlauncher.secrets

import java.net.URLEncoder

/**
 * What may be written to a log, `status.json`, a toast or a crash report instead of a request URL, a redirect
 * `Location` or an exception (reflow-widgets.md §6.2): **origin plus path**, never the userinfo, the query or the
 * fragment, and never a secret value. The HTTP client (RW-8) logs through this and nothing else; no class in this
 * package logs at all (`NoSecretLoggingTest`).
 */
object Redact {
    const val MASK = "[redacted]"
    private const val UNPARSEABLE = "[unreadable address]"

    /** `scheme://` and everything after it up to the first whitespace or quote. */
    private val SCHEME = Regex("^([A-Za-z][A-Za-z0-9+.-]*://)(.*)$", RegexOption.DOT_MATCHES_ALL)
    private val URL_IN_TEXT = Regex("[A-Za-z][A-Za-z0-9+.-]*://[^\\s\"'<>]+")

    /**
     * [raw] as origin plus path. A relative `Location` (`/next?k=v`) keeps its path only. Anything that isn't a plain
     * URL or path comes back as a fixed placeholder, never echoed, because an odd string may be a secret.
     *
     * Conservative on purpose: everything up to the last `@` before the query is taken as userinfo and dropped, even
     * when it holds a `/` (not legal, but a leak if kept), so a path that itself contains `@` loses its front.
     */
    fun url(raw: String): String {
        val m = SCHEME.matchEntire(raw)
        if (m != null) {
            val beforeQuery = m.groupValues[2].substringBefore('?').substringBefore('#')
            val afterUser = beforeQuery.substringAfterLast('@')
            val host = afterUser.substringBefore('/')
            if (host.isEmpty()) return UNPARSEABLE
            return m.groupValues[1] + host + afterUser.substring(host.length)
        }
        return if (raw.startsWith("/") && !raw.startsWith("//")) pathOf(raw) else UNPARSEABLE
    }

    private fun pathOf(rest: String): String = rest.substringBefore('#').substringBefore('?')

    /**
     * [text] with every URL in it cut to origin plus path, then every secret in [secrets] removed (raw, and as a query
     * value is written). For an exception message or any free text bound for a log.
     */
    fun text(text: String, secrets: Collection<SecretValue> = emptyList()): String {
        var out = URL_IN_TEXT.replace(text) { url(it.value) }
        for (s in secrets) {
            val v = s.reveal()
            if (v.isEmpty()) continue
            out = out.replace(v, MASK)
            out = out.replace(URLEncoder.encode(v, "UTF-8"), MASK)
        }
        return out
    }

    /**
     * A throwable as one safe line: its class, then its redacted message, then the same for each cause. Never a stack
     * trace (a trace's frames are fine, but its message line would repeat the raw message), never the raw message.
     */
    fun throwable(t: Throwable, secrets: Collection<SecretValue> = emptyList()): String {
        val parts = ArrayList<String>()
        var cur: Throwable? = t
        var depth = 0
        while (cur != null && depth < 4) {
            parts += cur.javaClass.let { it.simpleName.ifEmpty { it.name } } + (cur.message?.let { ": " + text(it, secrets) } ?: "")
            cur = cur.cause?.takeIf { it !== cur }
            depth++
        }
        return parts.joinToString(" <- ")
    }
}

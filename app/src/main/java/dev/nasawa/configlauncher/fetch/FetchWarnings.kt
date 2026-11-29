package dev.nasawa.configlauncher.fetch

import dev.nasawa.configlauncher.secrets.SecretEntry

/**
 * The status.json / Warnings sentences the fetch runtime produces (#368 RW-8). Every one starts with the full
 * `elements[N]` path, the same as the other card warnings (ux.md §17.13), and none holds a secret value, a query
 * string, an `Authorization` header or a response body: a URL appears as origin only (a redirect target as origin plus `/…`).
 *
 * Exact sentences are reflow-widgets.md §5 and §6.3 and §6.5. Sentences marked PLACEHOLDER have no wording in the spec yet;
 * Pragma owns them.
 */
object FetchWarnings {
    private fun shown(origin: String) = SecretEntry.displayOrigin(origin)

    /** `warn_fetch_unreachable`. The spec's user text is [unreachableText]; it is written after the path like every other sentence. */
    fun unreachable(path: String, origin: String) = "$path: ${unreachableText(origin)}"
    fun unreachableText(origin: String) = "Can't reach ${shown(origin)}. Reflow connects directly and doesn't use network proxies."

    /** `warn_secret_missing` (§6.3). [path] is `elements[N]`. */
    fun secretMissing(path: String, widget: String, secret: String) = """$path: widget "$widget" needs the secret "$secret" on this phone."""

    /** `warn_secret_rejected` (§6.3). */
    fun secretRejected(path: String, widget: String, secret: String) = """$path: widget "$widget" has a rejected secret "$secret" on this phone. Open it to enter a new one."""

    /** A secret over http with no acknowledgement yet (§6.5): no fetch. */
    fun waitingForOk(path: String, widget: String, secret: String) = """$path: widget "$widget" is waiting for your OK to send $secret unencrypted on your network."""

    /** An http origin that is a public address, or a redirect hop that is ([hop]: the target is written as origin plus `/…`). */
    fun publicAddress(sourcePath: String, origin: String, hop: Boolean) =
        if (hop) """$sourcePath: a redirect to "${shown(origin)}/…" is a public address, so http isn't allowed there. Use https, or a host on your own network."""
        else """$sourcePath: "${shown(origin)}" is a public address, so http isn't allowed there. Use https, or a host on your own network."""

    /** An http name that resolved to a public address at connect time (also a same-origin redirect hop whose next hop does). */
    fun resolvedPublic(sourcePath: String, origin: String, hop: Boolean) =
        """$sourcePath: "${shown(origin)}${if (hop) "/…" else ""}" resolved to a public address, so http isn't allowed there. Use https, or a host on your own network."""

    fun httpsToHttp(sourcePath: String) = "$sourcePath: a redirect from https to http was refused, so the widget didn't follow it."

    fun tooManyRedirects(sourcePath: String) = "$sourcePath: the request was redirected too many times, so the fetch was stopped."

    /** PLACEHOLDER (Pragma): a name or address that resolved to a cloud-metadata address, on http or https. */
    fun metadata(sourcePath: String, origin: String) = """$sourcePath: "${shown(origin)}" is a reserved address, so it can't be used."""

    /** PLACEHOLDER (Pragma): a redirect to an origin this widget isn't approved for. */
    fun unapprovedHop(sourcePath: String, origin: String) =
        """$sourcePath: a redirect to "${shown(origin)}/…" went to an origin this widget isn't approved for, so the fetch was stopped."""

    /** PLACEHOLDER (Pragma): the source's own origin isn't approved for this widget, so nothing was sent. */
    fun unapproved(sourcePath: String, origin: String) = """$sourcePath: "${shown(origin)}" isn't approved for this widget, so it wasn't contacted."""

    /** PLACEHOLDER (Pragma): the secure connection failed (a certificate Android doesn't trust is never accepted silently). */
    fun tlsFailed(sourcePath: String, origin: String) = "$sourcePath: couldn't make a secure connection to ${shown(origin)}, so the last good data is kept."

    /** PLACEHOLDER (Pragma): a redirect with no usable address. */
    fun badRedirect(sourcePath: String) = "$sourcePath: the redirect didn't go to a usable address, so the fetch was stopped."

    /** PLACEHOLDER (Pragma): the answer came but can't be used. [why] is one of [Why]. Last-good data is kept. */
    fun failed(sourcePath: String, origin: String, why: String) =
        "$sourcePath: the answer from ${shown(origin)} couldn't be used ($why), so the last good data is kept."

    object Why {
        fun status(code: Int) = "HTTP $code"
        const val TOO_LARGE = "it was over 128 KB"
        const val NOT_JSON = "it wasn't JSON with an object or array at the top"
        const val UNSUPPORTED = "it used a format Reflow doesn't read"
        const val BAD_REQUEST = "the request couldn't be sent"
        const val TIMEOUT = "it took longer than 10 seconds"
    }
}

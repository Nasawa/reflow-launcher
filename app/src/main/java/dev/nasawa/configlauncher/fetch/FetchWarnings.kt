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

    // Pragma's final copy (#398). `$sourcePath` is `elements[N].data.sources[0]`; the origin is shown like [publicAddress]. No sentence echoes a path, query, header or body.

    /** A name or address that is a cloud-metadata address, on http or https. */
    fun metadata(sourcePath: String, origin: String) =
        """$sourcePath: "${shown(origin)}" points to a cloud metadata address, which Reflow never contacts, so nothing was sent. Use a different host."""

    /** A redirect to an origin this widget isn't approved for. */
    fun unapprovedHop(sourcePath: String, origin: String) =
        """$sourcePath: the server redirected to "${shown(origin)}/…", which isn't approved for this widget, so the redirect wasn't followed. Approve that site for the widget, or point the source at its new address."""

    /** The source's own origin isn't approved for this widget. */
    fun unapproved(sourcePath: String, origin: String) =
        """$sourcePath: "${shown(origin)}" isn't approved for this widget, so nothing was sent. Approve that site for the widget, or remove this source."""

    /** The secure connection failed (a certificate Android doesn't trust is never accepted silently). */
    fun tlsFailed(sourcePath: String, origin: String) =
        """$sourcePath: couldn't connect securely to "${shown(origin)}", so the last good data is kept. Check that the site's certificate is valid and trusted by Android."""

    /** A redirect with no usable address. */
    fun badRedirect(sourcePath: String) =
        "$sourcePath: the server sent a redirect without a usable address, so it wasn't followed. Check the source address."

    /** The answer came (or the request couldn't go) but can't be used; one sentence per [Why]. Last-good data is kept where the sentence says so. */
    fun failed(sourcePath: String, origin: String, why: Why): String {
        val o = shown(origin)
        return when (why) {
            is Why.Status -> """$sourcePath: "$o" answered with HTTP ${why.code}, so the last good data is kept. Check the source address and that the server is working."""
            Why.TooLarge -> """$sourcePath: the answer from "$o" was over 128 KB, so the last good data is kept. Use an endpoint that returns less data."""
            Why.NotJson -> """$sourcePath: the answer from "$o" wasn't JSON with an object or array at the top, so the last good data is kept. Point the source at a JSON endpoint."""
            Why.Unsupported -> """$sourcePath: the answer from "$o" wasn't plain UTF-8 JSON, so the last good data is kept. Use an endpoint that returns uncompressed UTF-8 JSON."""
            Why.BadRequest -> """$sourcePath: the request to "$o" couldn't be built, so nothing was sent. Check the source address and its header values."""
            Why.Timeout -> """$sourcePath: "$o" didn't answer within 10 seconds, so the last good data is kept. Check that the server is running and reachable."""
        }
    }

    sealed interface Why {
        data class Status(val code: Int) : Why
        data object TooLarge : Why
        data object NotJson : Why
        /** [Reply.Malformed]: anything in the answer's HTTP framing or encoding the client won't read (see its doc). */
        data object Unsupported : Why
        data object BadRequest : Why
        data object Timeout : Why
    }
}

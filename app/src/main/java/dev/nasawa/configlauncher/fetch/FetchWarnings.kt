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

    /** The clause used when a last-good snapshot is in memory. */
    const val LAST_GOOD_KEPT = "so the last good data is kept."
    /** The clause used when there is no last-good snapshot (a first failure, or the first failure after a restart). */
    const val NO_LAST_GOOD = "and there's no last good data yet, so values show — and progress bars stay empty until a fetch works."

    /** Swap the last-good clause to match whether a snapshot is in memory right now. Leaves "nothing was sent" and "wasn't followed" sentences alone. */
    fun withLastGood(sentence: String, hasLastGood: Boolean): String = when {
        hasLastGood && NO_LAST_GOOD in sentence -> sentence.replace(NO_LAST_GOOD, LAST_GOOD_KEPT)
        !hasLastGood && LAST_GOOD_KEPT in sentence -> sentence.replace(LAST_GOOD_KEPT, NO_LAST_GOOD)
        else -> sentence
    }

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
    fun tlsFailed(sourcePath: String, origin: String, hasLastGood: Boolean = true) = withLastGood(
        """$sourcePath: couldn't connect securely to "${shown(origin)}", so the last good data is kept. Check that the site's certificate is valid and trusted by Android.""",
        hasLastGood,
    )

    /** `warn_cert_needs_pin` (#371 §8.2): a self-signed certificate with no pin; fetching from [origin] is paused until it is trusted on this phone. */
    fun certNeedsPin(sourcePath: String, origin: String) =
        """$sourcePath: "${shown(origin)}" uses a certificate Android doesn't trust, so fetching from it is paused until you trust the certificate on this phone. Open the widget's permissions to check its fingerprint."""

    /** `warn_cert_changed` (ux.md §17.13): the pinned certificate changed; fetching from [origin] is paused until the new one is approved. */
    fun certChanged(sourcePath: String, origin: String) =
        """$sourcePath: the certificate for ${shown(origin)} changed. Fetching from it is paused until someone approves the new certificate on this phone; the last good data is shown as stale."""

    /** A redirect with no usable address. */
    fun badRedirect(sourcePath: String) =
        "$sourcePath: the server sent a redirect without a usable address, so it wasn't followed. Check the source address."

    /** The answer came (or the request couldn't go) but can't be used; one sentence per [Why]. The last-good clause is swapped when there is no snapshot in memory. */
    fun failed(sourcePath: String, origin: String, why: Why, hasLastGood: Boolean = true): String {
        val o = shown(origin)
        return withLastGood(when (why) {
            is Why.Status -> """$sourcePath: "$o" answered with HTTP ${why.code}, so the last good data is kept. Check the source address and that the server is working."""
            Why.TooLarge -> """$sourcePath: the answer from "$o" was over 128 KB, so the last good data is kept. Use an endpoint that returns less data."""
            Why.NotJson -> """$sourcePath: the answer from "$o" wasn't valid JSON, so the last good data is kept. Point the source at an endpoint that returns a JSON object."""
            Why.NotObject -> """$sourcePath: the answer from "$o" was a JSON array, but Reflow reads only a JSON object, so the last good data is kept. Point the source at an endpoint that returns a JSON object."""
            Why.NotAnObject -> """$sourcePath: the answer from "$o" wasn't a JSON object, so the last good data is kept. Point the source at an endpoint that returns a JSON object."""
            Why.Encoded -> """$sourcePath: the answer from "$o" used an encoding Reflow doesn't read, so the last good data is kept. Use an endpoint that returns uncompressed JSON."""
            Why.Broken -> """$sourcePath: the answer from "$o" was broken or cut off, so the last good data is kept. Check that the address is an HTTP endpoint and that the server is working."""
            // With no usable origin (the source's address didn't parse) the sentence has no "$o" to show; it is Pragma's sentence without `to "$o"`.
            Why.BadRequest ->
                if (origin.isEmpty()) "$sourcePath: the request couldn't be built, so nothing was sent. Check the source address and its header values."
                else """$sourcePath: the request to "$o" couldn't be built, so nothing was sent. Check the source address and its header values."""
            Why.Timeout -> """$sourcePath: "$o" didn't answer within 10 seconds, so the last good data is kept. Check that the server is running and reachable."""
        }, hasLastGood)
    }

    // Pragma's final copy for the scheduler (#403). `$sourcePath` is `elements[N].data.sources[i]`; no sentence echoes a URL path, query, header or body.

    /**
     * The origin has had 60 fetches start in the last hour, so fetching from it pauses until the oldest one is more than an hour old. The 60 an hour
     * is a rolling window (the last 3 600 000 ms) and counts every start, so the sentence says "in the last hour" and "the oldest of those" (Pragma's revision,
     * 2026-11-29 15:57). (The load-time `every` warning is [dev.nasawa.configlauncher.config.Card].)
     */
    fun budgetReached(sourcePath: String, origin: String) =
        """$sourcePath: "${shown(origin)}" was asked for data 60 times in the last hour, so fetching from it pauses until the oldest of those is an hour old. Use a longer every on the sources that fetch from this site."""

    sealed interface Why {
        data class Status(val code: Int) : Why
        data object TooLarge : Why
        data object NotJson : Why
        /** A JSON array at the top (RW-9b B2): the path grammar starts with a key, so nothing can address it. Pragma's copy. */
        data object NotObject : Why
        /** Valid JSON whose root is a string, number, boolean or null (RW-9b): Pragma's "wasn't a JSON object" sentence. */
        data object NotAnObject : Why
        /** [Reply.Encoded]: a `Content-Encoding` or non-chunked `Transfer-Encoding` the client won't decode. */
        data object Encoded : Why
        /** [Reply.Malformed]: not HTTP, a bad status line, a bad length or chunk framing, oversize headers, a body cut short. Nothing from the reply is echoed. */
        data object Broken : Why
        data object BadRequest : Why
        data object Timeout : Why
    }
}

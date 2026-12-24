package dev.nasawa.configlauncher.fetch

import dev.nasawa.configlauncher.config.Elements
import dev.nasawa.configlauncher.config.JsonPreScan
import dev.nasawa.configlauncher.config.Origins
import dev.nasawa.configlauncher.secrets.AuthPlacement
import dev.nasawa.configlauncher.secrets.SecretStore
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.util.Locale

/**
 * One source's fetch, end to end (#368 RW-8): the approval check, the secrets the source's `auth` needs (missing, rejected, or
 * a secret over http that nobody has acknowledged yet), the request through [FetchClients], and what the answer means. It
 * returns an [Outcome]; the scheduler (RW-9) decides when to call it, and records the outcome's warning.
 *
 * **Inert below [Elements.FL_FETCH]**: a constructor parameter that defaults to [Elements.FEATURE_LEVEL]. Below it nothing is read, prompted
 * for or sent. Tests build it at 7. There is no runtime flag, setting, intent extra or broadcast.
 *
 * A request to an origin that isn't in [SourceRequest.approvedOrigins] never leaves the phone. A secret is attached only to a
 * request whose canonical origin equals the stored origin, only as `auth` declares ([AuthPlacement]), and on a redirect only to a
 * same-origin hop; any other hop gets the literal `headers` and no secret. The caller must only ask for widgets whose
 * approval allows it (RW-10); this class checks origins, not consent state.
 */
class SourceFetcher(
    private val clients: FetchClients,
    private val secrets: SecretStore,
    private val acks: HttpSecretAcks,
    private val featureLevel: Int = Elements.FEATURE_LEVEL,
    /** #371 M3 (§5): where the fingerprint a waiting source saw is kept in memory, keyed by canonical origin. */
    private val certWaits: CertWaits = CertWaits(),
) {
    /**
     * What to fetch. [elementIndex] is N in `elements[N]`; [widget] is the card's title, else its id. [url], [headers] and [auth]
     * are the source's, already validated and not skipped ([dev.nasawa.configlauncher.config.Card.usableSources]).
     * [approvedOrigins] are canonical origins. [secretFingerprint] is an in-memory digest of the resolved secret values
     * (see [SecretFingerprint]); it is compared only in memory and is never part of [toString], a log line or a printed key.
     */
    class SourceRequest(
        val elementIndex: Int, val elementId: String, val widget: String, val sourceIndex: Int,
        val url: String, val headers: Map<String, String>, val auth: List<AuthPlacement.Auth>, val approvedOrigins: Set<String>,
        val secretFingerprint: ByteArray = ByteArray(0),
    ) {
        /** url, headers, auth, approved origins and the resolved-secret fingerprint. Not elementIndex, sourceIndex, widget or a path. */
        fun sameRequestIdentity(o: SourceRequest) = url == o.url && sameHeaders(headers, o.headers) && auth == o.auth &&
            approvedOrigins == o.approvedOrigins && MessageDigest.isEqual(secretFingerprint, o.secretFingerprint)
        override fun toString() = "SourceRequest($elementId[$sourceIndex])"

        companion object {
            /**
             * HTTP header names are case-insensitive (the file already rejects a name set twice case-insensitively).
             * Order is not part of identity: these are maps, and the wire order is not significant.
             * Values are compared as written.
             */
            fun sameHeaders(a: Map<String, String>, b: Map<String, String>): Boolean {
                if (a === b) return true
                return fold(a) == fold(b)
            }

            private fun fold(h: Map<String, String>): Map<String, String> {
                val out = HashMap<String, String>(h.size)
                for ((k, v) in h) out[k.lowercase(Locale.ROOT)] = v
                return out
            }
        }
    }

    enum class Waiting { SecretMissing, SecretRejected, NeedsOk, NeedsPin, CertChanged }
    enum class Failure { Refused, Unreachable, Tls, TimedOut, BadAnswer, BadRequest, Unapproved }

    sealed interface Outcome {
        /** A 2xx answer that is a JSON object (an array or any other root is a failed fetch). [body] is the raw bytes (to tell an identical answer from a new one). Never logged. */
        class Data(val json: JsonObject, val body: ByteArray, val logUrl: String) : Outcome { override fun toString() = "Outcome.Data" }
        /** Nothing was sent: the source is waiting. [warning] is the status.json sentence. */
        data class Wait(val why: Waiting, val warning: String) : Outcome
        /**
         * The server refused the secret (401 or 403): every secret the source sent is now `rejected` (each for the origin that answered);
         * last-good stays, shown stale. [warnings] has one `warn_secret_rejected` per marked secret, in the source's `auth` order (§6.3, #399).
         */
        data class Rejected(val secrets: List<String>, val warnings: List<String>) : Outcome
        /** The fetch failed. Last-good stays, shown stale; [warning] is the status.json sentence. */
        data class Failed(val why: Failure, val warning: String) : Outcome
        data object Cancelled : Outcome
        /** Below the feature level: nothing happened. */
        data object Inert : Outcome
    }

    /**
     * #371 M4 follow-up (Grace, #544 and #546 reviews): whenever a fetch attempt has finished, whatever the outcome (data,
     * wait, failure, cancel), [CertWaits] reports every origin it touched (the source's own and any redirect hop) with the
     * attempt's number and whether it reached the client. [CertPinPrompts] uses it to end the post-`Allow` expectation after
     * the attempt that follows `Allow`, so a later background `NeedsPin` never opens the sheet.
     */
    fun fetch(r: SourceRequest): Outcome {
        // The attempt's number is taken before anything else, so CertPinPrompts can tell attempts that started before
        // `Allow` from the one that follows it.
        val attempt = certWaits.beginFetchAttempt()
        // Every origin this attempt touched: the source's own, plus each redirect hop (a hop's wait is keyed by the hop's origin).
        val origins = LinkedHashSet<String>()
        Origins.ofUrl(r.url)?.let { origins += it; certWaits.noteFetchOrigin(attempt, it) }
        // True once the request reached the client; an attempt that returned early (unapproved, secret missing, …) never
        // contacted the origin, so it says nothing about a certificate wait there.
        var contacted = false
        var cancelled = false
        try {
            return fetchAttempt(r, attempt, origins) { contacted = true }.also { cancelled = it == Outcome.Cancelled }
        } finally {
            // Recheck 21 slice 6 (#371): a cancelled attempt (a gate closed, e.g. the next card's consent sheet covered home)
            // says nothing about the certificate, so it must not end the post-`Allow` expectation.
            certWaits.endFetchAttempt(attempt, origins, contacted && !cancelled)
        }
    }

    private fun fetchAttempt(r: SourceRequest, attempt: Long, origins: MutableSet<String>, onContact: () -> Unit): Outcome {
        if (featureLevel < Elements.FL_FETCH) return Outcome.Inert
        val elementPath = "elements[${r.elementIndex}]"
        val path = "$elementPath.data.sources[${r.sourceIndex}]"
        val origin = Origins.ofUrl(r.url) ?: return Outcome.Failed(Failure.BadRequest, FetchWarnings.failed(path, "", FetchWarnings.Why.BadRequest))
        if (origin !in r.approvedOrigins) return Outcome.Failed(Failure.Unapproved, FetchWarnings.unapproved(path, origin))
        val http = origin.startsWith("http://")
        // Second, the literal-address check, the same order as every redirect hop (approved origin, literal public/LAN, the acknowledgement,
        // then the resolved address at connect). A literal public (or metadata) address over http, in any form (IPv4, IPv6, IPv4-mapped,
        // NAT64), skips this source only and is refused without asking for the OK, even when the source has a secret; the card's other
        // sources are unaffected. A name that resolves public still asks for the OK first. A host that only looks numeric (`999.1.1.1`, `127.1`, `0x7f.0.0.1`, `010.0.0.1`) is not a
        // literal: it goes to the resolver, and the connected-address check guards it.
        if (http) Addresses.literal(FetchClient.hostOf(origin))?.let {
            when (Addresses.classify(it)) {
                Addresses.Kind.Public -> return Outcome.Failed(Failure.Refused, FetchWarnings.publicAddress(path, origin, hop = false))
                Addresses.Kind.Metadata -> return Outcome.Failed(Failure.Refused, FetchWarnings.metadata(path, origin))
                Addresses.Kind.Lan -> {}
            }
        }
        val first = when (val p = AuthPlacement.place(r.url, r.headers, r.auth, secrets)) {
            is AuthPlacement.Placed.Ok -> p
            is AuthPlacement.Placed.NeedsSecret -> return Outcome.Wait(Waiting.SecretMissing, FetchWarnings.secretMissing(elementPath, r.widget, p.name))
            is AuthPlacement.Placed.Rejected -> return Outcome.Wait(Waiting.SecretRejected, FetchWarnings.secretRejected(elementPath, r.widget, p.name))
            AuthPlacement.Placed.Refused -> return Outcome.Failed(Failure.BadRequest, FetchWarnings.failed(path, origin, FetchWarnings.Why.BadRequest))
        }
        val names = r.auth.map { it.secret }.distinct()
        if (http) names.firstOrNull { !acks.isAcknowledged(it, origin) }?.let { name ->
            return Outcome.Wait(Waiting.NeedsOk, FetchWarnings.waitingForOk(elementPath, r.widget, name))
        }
        var calls = 0
        onContact()
        val reply = clients.forElement(r.elementId).fetch(r.url, r.approvedOrigins) { url, same ->
            Origins.ofUrl(url)?.let { o -> origins += o; certWaits.noteFetchOrigin(attempt, o) }
            if (calls++ == 0) Prepared(first.requestUrl, first.headers, r.auth.isNotEmpty())
            else if (same && http && names.any { !acks.isAcknowledged(it, origin) }) null      // forgotten mid-fetch: no secret goes over http without the OK
            else if (same) (AuthPlacement.place(url, r.headers, r.auth, secrets) as? AuthPlacement.Placed.Ok)?.let { Prepared(it.requestUrl, it.headers, r.auth.isNotEmpty()) }
            else Prepared(url, r.headers, false)        // another origin: no secret, only the literal headers
        }
        // A hop refused before its request was built (unapproved hop, https to http, …) never reached `place`.
        replyOrigin(reply)?.let { o -> if (o.isNotEmpty()) origins += o }
        return when (reply) {
            is Reply.Ok -> {
                certWaits.clear(origin)
                when (val j = parse(reply.body)) {
                is JsonObject -> Outcome.Data(j, reply.body, first.logUrl)
                // An array (or any other root) can't be addressed by the path grammar: a failed fetch, so the last good answer and its time stay (RW-9b B2).
                is JsonArray -> Outcome.Failed(Failure.BadAnswer, FetchWarnings.failed(path, origin, FetchWarnings.Why.NotObject))
                // Valid JSON with a string, number, boolean or null at the top: not an object either.
                is JsonElement -> Outcome.Failed(Failure.BadAnswer, FetchWarnings.failed(path, origin, FetchWarnings.Why.NotAnObject))
                // Not UTF-8, not JSON, or empty.
                null -> Outcome.Failed(Failure.BadAnswer, FetchWarnings.failed(path, origin, FetchWarnings.Why.NotJson))
                }
            }
            is Reply.Status ->
                (if ((reply.code == 401 || reply.code == 403) && reply.carriedSecret) names.filter { secrets.markRejected(it, origin) } else emptyList())
                    .takeIf { it.isNotEmpty() }
                    ?.let { marked -> Outcome.Rejected(marked, marked.map { FetchWarnings.secretRejected(elementPath, r.widget, it) }) }
                    ?: Outcome.Failed(Failure.BadAnswer, FetchWarnings.failed(path, origin, FetchWarnings.Why.Status(reply.code)))
            is Reply.Refused -> Outcome.Failed(Failure.Refused, refused(path, reply))
            is Reply.Unreachable -> Outcome.Failed(Failure.Unreachable, FetchWarnings.unreachable(path, reply.origin.ifEmpty { origin }))
            is Reply.TlsFailed -> Outcome.Failed(Failure.Tls, FetchWarnings.tlsFailed(path, reply.origin))
            // #371 M3 (§5): a self-signed certificate waiting for the person to trust it pauses the source without backoff.
            is Reply.NeedsPin -> {
                certWaits.record(reply.origin, reply.fingerprint, CertWaits.Why.NeedsPin)
                Outcome.Wait(Waiting.NeedsPin, FetchWarnings.certNeedsPin(path, reply.origin))
            }
            is Reply.CertChanged -> {
                certWaits.record(reply.origin, reply.newFingerprint, CertWaits.Why.CertChanged)
                Outcome.Wait(Waiting.CertChanged, FetchWarnings.certChanged(path, reply.origin))
            }
            is Reply.TooLarge -> Outcome.Failed(Failure.BadAnswer, FetchWarnings.failed(path, reply.origin, FetchWarnings.Why.TooLarge))
            is Reply.Encoded -> Outcome.Failed(Failure.BadAnswer, FetchWarnings.failed(path, reply.origin, FetchWarnings.Why.Encoded))
            is Reply.Malformed -> Outcome.Failed(Failure.BadAnswer, FetchWarnings.failed(path, reply.origin, FetchWarnings.Why.Broken))
            is Reply.TimedOut -> Outcome.Failed(Failure.TimedOut, FetchWarnings.failed(path, reply.origin, FetchWarnings.Why.Timeout))
            is Reply.BadRequest -> Outcome.Failed(Failure.BadRequest, FetchWarnings.failed(path, reply.origin.ifEmpty { origin }, FetchWarnings.Why.BadRequest))
            Reply.Cancelled -> Outcome.Cancelled
            Reply.Inert -> Outcome.Inert
        }
    }

    /** The canonical origin a reply names (a redirect hop's when the chain ended there), or null when it names none. */
    private fun replyOrigin(reply: Reply): String? = when (reply) {
        is Reply.Refused -> reply.origin
        is Reply.Unreachable -> reply.origin
        is Reply.TlsFailed -> reply.origin
        is Reply.NeedsPin -> reply.origin
        is Reply.CertChanged -> reply.origin
        is Reply.TooLarge -> reply.origin
        is Reply.Encoded -> reply.origin
        is Reply.Malformed -> reply.origin
        is Reply.TimedOut -> reply.origin
        is Reply.BadRequest -> reply.origin
        is Reply.Ok, is Reply.Status, Reply.Cancelled, Reply.Inert -> null
    }

    private fun refused(path: String, r: Reply.Refused): String = when (r.reason) {
        Reason.PublicAddress -> FetchWarnings.publicAddress(path, r.origin, r.hop)
        Reason.ResolvedPublic -> FetchWarnings.resolvedPublic(path, r.origin, r.hop)
        Reason.Metadata -> FetchWarnings.metadata(path, r.origin)
        Reason.HttpsToHttp -> FetchWarnings.httpsToHttp(path)
        Reason.TooManyRedirects -> FetchWarnings.tooManyRedirects(path)
        Reason.UnapprovedHop -> if (r.hop) FetchWarnings.unapprovedHop(path, r.origin) else FetchWarnings.unapproved(path, r.origin)
        Reason.BadRedirect -> FetchWarnings.badRedirect(path)
    }

    /**
     * Strict UTF-8, then any JSON value (the caller keeps only an object); null when it isn't UTF-8 or isn't JSON.
     * A leading byte-order mark is dropped first (RFC 8259 §8.1 lets a parser ignore one). Then every bare token, at any depth and at the root, must be a JSON number,
     * `true`, `false` or `null` ([JsonPreScan], tokens only): kotlinx reads `nope`, `NaN` or `Infinity` as a string, and Kotlin `trim()` would drop a no-break space,
     * so neither is left to it. Only space, tab, LF and CR are whitespace (RFC 8259 §2).
     */
    private fun parse(body: ByteArray): JsonElement? = try {
        val text = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(body)).toString().removePrefix("\uFEFF")
        if (JsonPreScan.check(text, tokens = true, structure = false) != null) null else Json.parseToJsonElement(text)
    } catch (_: Exception) { null }
}

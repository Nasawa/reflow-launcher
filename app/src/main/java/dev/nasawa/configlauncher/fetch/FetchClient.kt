package dev.nasawa.configlauncher.fetch

import dev.nasawa.configlauncher.config.Elements
import dev.nasawa.configlauncher.config.Origins
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.TimeoutException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/** Name resolution, as a seam for tests. The default is the system resolver. */
fun interface Dns { fun resolve(host: String): List<InetAddress> }

/** Opens the connection to one resolved address, as a seam for tests. The default connects **directly** ([Proxy.NO_PROXY]). */
fun interface Connector { fun connect(address: InetAddress, port: Int, timeoutMs: Int): Socket }

/** One request as it goes on the wire. [url] and [headers] may hold a secret value, so [toString] shows neither. [carriesSecret]: an `auth` value is in it. */
class Prepared(val url: String, val headers: Map<String, String>, val carriesSecret: Boolean = false) {
    override fun toString() = "Prepared(${Origins.ofUrl(url)})"
}

/** How one fetch ended. Nothing here holds a header, a query string or a secret. */
sealed interface Reply {
    /** A 2xx answer. [body] is at most [FetchClient.MAX_BODY] bytes. [final] says whether the answering request carried a secret (it was a same-origin hop). */
    class Ok(val status: Int, val body: ByteArray, val finalCarriedSecret: Boolean) : Reply { override fun toString() = "Reply.Ok($status)" }
    /** Any other final status (4xx, 5xx, or a 3xx with no usable hop). 401 and 403 with a secret attached mean the server refused the secret. */
    data class Status(val code: Int, val carriedSecret: Boolean) : Reply
    /** Refused by a transport rule before or while connecting, or by a redirect rule. [origin] is canonical; [hop] is true for a redirect target. */
    data class Refused(val reason: Reason, val origin: String, val hop: Boolean) : Reply
    /** No direct connection (down host, no route, DNS failure, no network). `warn_fetch_unreachable`. */
    data class Unreachable(val origin: String) : Reply
    /** The certificate or handshake failed (a self-signed origin until RW-11). The certificate is never accepted silently. */
    data class TlsFailed(val origin: String) : Reply
    /** #371 (§3.2): a self-signed (untrusted-issuer) certificate for [origin] with no pin. [fingerprint] is the leaf's SHA-256, 64 uppercase hex digits. Nothing was sent. */
    data class NeedsPin(val origin: String, val fingerprint: String) : Reply
    /** #371 (§3.2): a self-signed certificate for [origin] that differs from its pin. [newFingerprint] is the new leaf's SHA-256. Nothing was sent. */
    data class CertChanged(val origin: String, val newFingerprint: String) : Reply
    data class TooLarge(val origin: String) : Reply
    /** The answer is HTTP but in an encoding the client won't decode (`Content-Encoding`, or a `Transfer-Encoding` that isn't chunked). */
    data class Encoded(val origin: String) : Reply
    /** Anything else broken in the answer: not HTTP, a bad status line, a bad length or chunk framing, oversize headers, a body cut short. */
    data class Malformed(val origin: String) : Reply
    data class TimedOut(val origin: String) : Reply
    /** The request couldn't be built or sent (a header the client can't send, or a bad URL). Never a crash. */
    data class BadRequest(val origin: String) : Reply
    data object Cancelled : Reply
    /** Feature level below [Elements.FL_FETCH]: nothing was resolved, connected or sent. */
    data object Inert : Reply
}

enum class Reason { PublicAddress, ResolvedPublic, Metadata, HttpsToHttp, TooManyRedirects, UnapprovedHop, BadRedirect }

/**
 * The only networking code in the app (#368 RW-8, reflow-widgets.md §5 and §6.5, dynamic-widgets.md §3). One instance per
 * card element ([FetchClients]): it holds nothing between requests (no cache, no cookies, no connection reuse) except the
 * sockets of the requests in flight, so [cancel] can stop them.
 *
 * **Inert below [Elements.FL_FETCH]** (a constructor parameter that defaults to [Elements.FEATURE_LEVEL]; tests build it at 7).
 * There is no runtime flag, setting, intent extra or broadcast.
 *
 * GET only, no body, no cookies, no `Referer`, a fixed `User-Agent`, `Accept-Encoding: identity`, `Connection: close`. At most
 * [MAX_BODY] bytes of answer, and [timeoutMs] for the whole fetch, redirects included. It always connects directly and ignores
 * the system and Wi-Fi proxy, so the transport check sees the real peer.
 *
 * Every request, and every redirect hop, is checked again: the scheme (an `https` to `http` hop is refused), that the hop's origin is
 * one of the card's approved origins, and the **resolved and connected** address. http may only connect to a LAN address
 * ([Addresses]); https may connect to any address (the private-network check is for http only); the metadata addresses are
 * refused for both. At most [MAX_REDIRECTS] hops are followed; a loop or a longer chain is refused.
 */
class FetchClient(
    private val featureLevel: Int = Elements.FEATURE_LEVEL,
    private val dns: Dns = Dns { host -> InetAddress.getAllByName(host).toList() },
    private val connector: Connector = DirectConnector,
    private val sslFactory: SSLSocketFactory? = null,
    private val timeoutMs: Int = TIMEOUT_MS,
    private val clock: () -> Long = System::nanoTime,
    /** #371 M2 (§3): the device-local certificate pins. Null turns the pin check off (every TLS failure stays [Reply.TlsFailed]). */
    private val pins: CertPins? = null,
    /** The trust manager that stands for the system trust store; tests pass one that trusts a test certificate. */
    private val systemTrust: (() -> javax.net.ssl.X509TrustManager)? = null,
) {
    private val inFlight: MutableSet<Socket> = ConcurrentHashMap.newKeySet()
    @Volatile private var generation = 0

    /** Stops every fetch in flight (their sockets are closed and they end as [Reply.Cancelled]); later fetches are not affected. */
    fun cancel() { generation++; inFlight.toList().forEach { runCatching { it.close() } } }

    /**
     * Fetches [startUrl], which must be under one of [approved] (canonical origins). [place] builds the request for a URL: it is
     * called once for the start and once per hop, with `sameOrigin` true when the hop's canonical origin equals the start's
     * (secrets are attached only then). Returning null ends the fetch as [Reply.BadRequest].
     */
    fun fetch(startUrl: String, approved: Set<String>, place: (url: String, sameOrigin: Boolean) -> Prepared?): Reply {
        if (featureLevel < Elements.FL_FETCH) return Reply.Inert
        val gen = generation
        val startOrigin = Origins.ofUrl(startUrl) ?: return Reply.BadRequest("")
        if (startOrigin !in approved) return Reply.Refused(Reason.UnapprovedHop, startOrigin, hop = false)
        val deadline = clock() + timeoutMs * 1_000_000L
        val seen = HashSet<String>()
        var url = startUrl
        var redirects = 0
        while (true) {
            if (gen != generation) return Reply.Cancelled
            val origin = Origins.ofUrl(url) ?: return Reply.Refused(Reason.BadRedirect, startOrigin, hop = true)
            val hop = redirects > 0
            val scheme = origin.substringBefore("://")
            if (hop && !seen.add(url.substringBefore('#'))) return Reply.Refused(Reason.TooManyRedirects, origin, hop = true)
            if (!hop) seen.add(url.substringBefore('#'))
            val host = hostOf(origin)
            // The order on every request and hop (§6.5, #399): 1. the origin must be one the card lists, so a hop to an unlisted origin
            // (even a literal public IP) fails as unapproved; 2. a literal IP is checked public/LAN, which needs no DNS (a literal public
            // address is refused without asking for the OK); 3. [place], where the caller checks the http acknowledgement before a
            // secret goes anywhere; 4. the resolved and connected address at connect ([exchange]).
            if (hop && origin !in approved) return Reply.Refused(Reason.UnapprovedHop, origin, hop = true)
            if (scheme == "http") Addresses.literal(host)?.let { lit ->
                when (Addresses.classify(lit)) {
                    Addresses.Kind.Metadata -> return Reply.Refused(Reason.Metadata, origin, hop)
                    Addresses.Kind.Public -> return Reply.Refused(Reason.PublicAddress, origin, hop)
                    Addresses.Kind.Lan -> {}
                }
            }
            val prepared = place(url, origin == startOrigin) ?: return Reply.BadRequest(origin)
            val raw = when (val r = exchange(origin, scheme, host, prepared, hop, deadline, gen)) {
                is Exchange.Done -> r.raw
                is Exchange.Stop -> return r.reply
            }
            val code = raw.status
            if (code in REDIRECTS) {
                val next = raw.headers["location"]?.let { resolveLocation(url, it) } ?: return Reply.Refused(Reason.BadRedirect, origin, hop = true)
                val nextOrigin = Origins.ofUrl(next) ?: return Reply.Refused(Reason.BadRedirect, origin, hop = true)
                // https to http is refused before anything else about the hop is looked at.
                if (scheme == "https" && nextOrigin.startsWith("http://")) return Reply.Refused(Reason.HttpsToHttp, nextOrigin, hop = true)
                if (redirects >= MAX_REDIRECTS) return Reply.Refused(Reason.TooManyRedirects, nextOrigin, hop = true)
                redirects++
                url = next
                continue
            }
            return if (code in 200..299) Reply.Ok(code, raw.body, prepared.carriesSecret) else Reply.Status(code, prepared.carriesSecret)
        }
    }

    private sealed interface Exchange {
        class Done(val raw: Raw) : Exchange
        class Stop(val reply: Reply) : Exchange
    }

    private class Raw(val status: Int, val headers: Map<String, String>, val body: ByteArray)

    private fun exchange(origin: String, scheme: String, host: String, p: Prepared, hop: Boolean, deadline: Long, gen: Int): Exchange {
        val port = origin.substringAfterLast(':').toInt()
        val target = try { requestBytes(origin, p) } catch (_: IllegalArgumentException) { return Exchange.Stop(Reply.BadRequest(origin)) }
        val addresses = when (val l = lookup(host.removePrefix("[").removeSuffix("]"), deadline, gen)) {
            is Lookup.Found -> l.addresses
            Lookup.TimedOut -> return Exchange.Stop(Reply.TimedOut(origin))
            Lookup.Cancelled -> return Exchange.Stop(Reply.Cancelled)
        }
        if (addresses.isEmpty()) return Exchange.Stop(Reply.Unreachable(origin))
        val kinds = addresses.map(Addresses::classify)
        if (Addresses.Kind.Metadata in kinds) return Exchange.Stop(Reply.Refused(Reason.Metadata, origin, hop))
        if (scheme == "http" && Addresses.Kind.Public in kinds) return Exchange.Stop(Reply.Refused(Reason.ResolvedPublic, origin, hop))
        var plain: Socket? = null
        for (a in addresses) {
            if (gen != generation) return Exchange.Stop(Reply.Cancelled)
            val left = leftMs(deadline)
            if (left <= 0) return Exchange.Stop(Reply.TimedOut(origin))
            val s = try { connector.connect(a, port, left) } catch (_: IOException) { continue }
            // The connected peer is checked too, not only the answer that was resolved.
            val k = s.inetAddress?.let(Addresses::classify)
            if (k == Addresses.Kind.Metadata) { runCatching { s.close() }; return Exchange.Stop(Reply.Refused(Reason.Metadata, origin, hop)) }
            if (scheme == "http" && k == Addresses.Kind.Public) { runCatching { s.close() }; return Exchange.Stop(Reply.Refused(Reason.ResolvedPublic, origin, hop)) }
            plain = s
            break
        }
        val sock = plain ?: return Exchange.Stop(Reply.Unreachable(origin))
        inFlight += sock
        var live: Socket = sock
        try {
            if (gen != generation) return Exchange.Stop(Reply.Cancelled)
            if (scheme == "https") {
                // The handshake is several reads and writes; a watchdog closes the socket at the overall deadline, so it can't run past
                // the budget however slowly the server answers (a per-read timeout alone would restart with every read).
                val left = leftMs(deadline)
                if (left <= 0) return Exchange.Stop(Reply.TimedOut(origin))
                val fired = AtomicBoolean(false)
                // #371 M2 (§3.3): each hop decides with its own canonical origin and its own PinnedTrust.
                val trust = pins?.let { p -> systemTrust?.let { PinnedTrust(origin, p, it()) } ?: PinnedTrust(origin, p) }
                val dog = watchdog.schedule({ fired.set(true); runCatching { sock.close() } }, left.toLong(), TimeUnit.MILLISECONDS)
                live = try {
                    sock.soTimeout = left.coerceAtLeast(1)
                    val factory = trust?.socketFactory ?: sslFactory ?: (SSLSocketFactory.getDefault() as SSLSocketFactory)
                    val ssl = factory.createSocket(sock, host.removePrefix("[").removeSuffix("]"), port, true) as SSLSocket
                    inFlight += ssl
                    // Without the pin check the socket checks the name itself. With it, the name is checked below, after the handshake,
                    // unless the leaf is the pinned one (§3.2, D5).
                    if (trust == null) ssl.sslParameters = ssl.sslParameters.also { it.endpointIdentificationAlgorithm = "HTTPS" }   // the socket's own parameters (protocols, ciphers), plus name checking
                    ssl.startHandshake()
                    if (trust != null && trust.result != PinnedTrust.Result.PinnedMatch &&
                        !HttpsHostCheck.verify(host.removePrefix("[").removeSuffix("]"), ssl.session))
                        return Exchange.Stop(Reply.TlsFailed(origin))
                    ssl
                } catch (_: SocketTimeoutException) { return Exchange.Stop(if (gen != generation) Reply.Cancelled else Reply.TimedOut(origin)) }
                catch (_: SSLException) {
                    return Exchange.Stop(if (gen != generation) Reply.Cancelled else if (fired.get()) Reply.TimedOut(origin) else when (val t = trust?.result) {
                        is PinnedTrust.Result.NeedsPin -> Reply.NeedsPin(t.origin, t.fingerprint)
                        is PinnedTrust.Result.CertChanged -> Reply.CertChanged(t.origin, t.newFingerprint)
                        else -> Reply.TlsFailed(origin)
                    })
                }
                catch (_: IOException) { return Exchange.Stop(if (gen != generation) Reply.Cancelled else if (fired.get()) Reply.TimedOut(origin) else Reply.Unreachable(origin)) }
                finally { dog.cancel(false) }
            }
            live.getOutputStream().apply { write(target); flush() }
            val raw = readResponse(live, deadline)
            if (gen != generation) return Exchange.Stop(Reply.Cancelled)
            return Exchange.Done(raw)
        } catch (_: TooLargeException) { return Exchange.Stop(Reply.TooLarge(origin))
        } catch (_: EncodedException) { return Exchange.Stop(if (gen != generation) Reply.Cancelled else Reply.Encoded(origin))
        } catch (_: MalformedException) { return Exchange.Stop(if (gen != generation) Reply.Cancelled else Reply.Malformed(origin))
        } catch (_: EOFException) { return Exchange.Stop(if (gen != generation) Reply.Cancelled else Reply.Malformed(origin))   // an answer that ended before its length
        } catch (_: SocketTimeoutException) { return Exchange.Stop(if (gen != generation) Reply.Cancelled else Reply.TimedOut(origin))
        } catch (_: IOException) { return Exchange.Stop(if (gen != generation) Reply.Cancelled else Reply.Unreachable(origin))
        } finally {
            inFlight -= sock; inFlight -= live
            runCatching { live.close() }; runCatching { sock.close() }
        }
    }

    private sealed interface Lookup {
        class Found(val addresses: List<InetAddress>) : Lookup
        data object TimedOut : Lookup
        data object Cancelled : Lookup
    }

    /**
     * The addresses of [host]: a literal address is parsed, never sent to the resolver. A name is looked up on a daemon thread and
     * waited for in short slices against the fetch's own deadline and [cancel], so a slow or stuck system lookup can neither run past
     * the [timeoutMs] budget nor hold a cancelled fetch. A lookup that is given up on is abandoned (interrupted; the system
     * resolver may still finish on its own thread and its answer is dropped). A lookup that fails is no addresses (unreachable).
     */
    private fun lookup(host: String, deadline: Long, gen: Int): Lookup {
        Addresses.literal(host)?.let { return Lookup.Found(listOf(it)) }
        val task = FutureTask<List<InetAddress>> { dns.resolve(host) }
        Thread(task, "reflow-dns").apply { isDaemon = true; start() }
        while (true) {
            if (gen != generation) { task.cancel(true); return Lookup.Cancelled }
            val left = leftMs(deadline)
            if (left <= 0) { task.cancel(true); return Lookup.TimedOut }
            try {
                return Lookup.Found(task.get(minOf(left, LOOKUP_SLICE_MS).toLong(), TimeUnit.MILLISECONDS))
            } catch (_: TimeoutException) {
            } catch (_: ExecutionException) { return Lookup.Found(emptyList())
            } catch (_: InterruptedException) { Thread.currentThread().interrupt(); task.cancel(true); return Lookup.Cancelled }
        }
    }

    private fun leftMs(deadline: Long): Int = ((deadline - clock()) / 1_000_000L).coerceIn(-1L, Int.MAX_VALUE.toLong()).toInt()

    // ---- the request ----

    /**
     * `GET <target> HTTP/1.1` with `Host`, the fixed `User-Agent`, `Accept: application/json` (the source's own `Accept` replaces it),
     * `Accept-Encoding: identity` and `Connection: close`, then the source's headers. A header value goes out as its UTF-8 bytes (a
     * non-ASCII value is fine); a name or value that could split the request (a control character) or a name the client sets itself
     * is refused with [IllegalArgumentException] (the caller turns that into [Reply.BadRequest]), never a crash and never a malformed request.
     */
    private fun requestBytes(origin: String, p: Prepared): ByteArray {
        val out = ByteArrayOutputStream()
        fun line(s: String) { out.write(s.toByteArray(Charsets.UTF_8)); out.write('\r'.code); out.write('\n'.code) }
        val hostHeader = origin.substringAfter("://").let { a -> if (origin.startsWith("https://")) a.removeSuffix(":443") else a.removeSuffix(":80") }
        line("GET ${target(p.url)} HTTP/1.1")
        line("Host: $hostHeader")
        line("User-Agent: $USER_AGENT")
        line("Accept-Encoding: identity")
        line("Connection: close")
        var accept = "application/json"
        for ((k, v) in p.headers) {
            require(k.isNotEmpty() && k.all { it.code in 0x21..0x7e && it != ':' }) { "header name" }
            require(v.none { it.code < 0x20 && it != '\t' || it.code == 0x7f }) { "header value" }
            when (k.lowercase()) {
                "accept" -> accept = v
                "user-agent", "accept-encoding", "host", "connection", "content-length", "transfer-encoding", "cookie", "referer", "te", "upgrade" -> {}
                else -> line("$k: $v")
            }
        }
        line("Accept: $accept")
        line("")
        return out.toByteArray()
    }

    // ---- the answer ----

    private class TooLargeException : IOException()
    private class MalformedException : IOException()
    private class EncodedException : IOException()

    private fun readResponse(s: Socket, deadline: Long): Raw {
        val input = DeadlineInput(s, s.getInputStream(), deadline)
        var status: Int
        var headers: Map<String, String>
        while (true) {
            val first = input.line(MAX_LINE) ?: throw MalformedException()
            val m = STATUS.matchEntire(first) ?: throw MalformedException()
            status = m.groupValues[1].toInt()
            val h = LinkedHashMap<String, String>()
            var total = 0
            while (true) {
                val l = input.line(MAX_LINE) ?: throw MalformedException()
                if (l.isEmpty()) break
                total += l.length
                if (total > MAX_HEADERS) throw MalformedException()
                val c = l.indexOf(':'); if (c <= 0) throw MalformedException()
                val k = l.substring(0, c).trim().lowercase(); val v = l.substring(c + 1).trim()
                h[k] = if (k in h && k != "location") h.getValue(k) + ", " + v else v
            }
            headers = h
            if (status in 100..199 && status != 101) continue      // an interim answer (100 Continue): the real one follows
            break
        }
        if (status in REDIRECTS || status in 100..199 || status == 204 || status == 304) return Raw(status, headers, ByteArray(0))
        val enc = headers["content-encoding"]?.lowercase()
        if (enc != null && enc != "identity") throw EncodedException()
        val te = headers["transfer-encoding"]?.lowercase()
        val body = when {
            te != null && te != "identity" -> { if (te != "chunked") throw EncodedException(); chunked(input) }
            headers["content-length"] != null -> {
                val n = headers.getValue("content-length").trim().toLongOrNull()?.takeIf { it >= 0 } ?: throw MalformedException()
                if (n > MAX_BODY) throw TooLargeException()
                input.exactly(n.toInt())
            }
            else -> input.toEnd(MAX_BODY)
        }
        return Raw(status, headers, body)
    }

    private fun chunked(input: DeadlineInput): ByteArray {
        val out = ByteArrayOutputStream()
        while (true) {
            val sizeLine = input.line(MAX_LINE) ?: throw MalformedException()
            val size = sizeLine.substringBefore(';').trim().toLongOrNull(16)?.takeIf { it >= 0 } ?: throw MalformedException()
            if (size == 0L) { while (true) { val t = input.line(MAX_LINE) ?: break; if (t.isEmpty()) break }; return out.toByteArray() }
            if (out.size() + size > MAX_BODY) throw TooLargeException()
            out.write(input.exactly(size.toInt()))
            val crlf = input.line(MAX_LINE) ?: throw MalformedException()
            if (crlf.isNotEmpty()) throw MalformedException()
        }
    }

    /** Reads with the whole fetch's deadline: before every read the socket timeout is what is left, and none left is a timeout. */
    private inner class DeadlineInput(private val s: Socket, private val raw: InputStream, private val deadline: Long) {
        private val buf = ByteArray(8192); private var pos = 0; private var end = 0
        private fun fill(): Boolean {
            val left = leftMs(deadline)
            if (left <= 0) throw SocketTimeoutException()
            s.soTimeout = left
            val n = raw.read(buf, 0, buf.size)
            if (n < 0) return false
            pos = 0; end = n
            return true
        }
        fun read(): Int { if (pos >= end && !fill()) return -1; return buf[pos++].toInt() and 0xff }
        /** One line without its CR LF, or null at the end of the stream before any byte. */
        fun line(max: Int): String? {
            val b = ByteArrayOutputStream()
            while (true) {
                val c = read()
                if (c < 0) return if (b.size() == 0) null else throw MalformedException()
                if (c == '\n'.code) break
                b.write(c)
                if (b.size() > max) throw MalformedException()
            }
            val bytes = b.toByteArray()
            val n = if (bytes.isNotEmpty() && bytes.last() == '\r'.code.toByte()) bytes.size - 1 else bytes.size
            return String(bytes, 0, n, Charsets.ISO_8859_1)
        }
        fun exactly(n: Int): ByteArray {
            val out = ByteArray(n); var got = 0
            while (got < n) {
                if (pos >= end && !fill()) throw EOFException()
                val k = minOf(n - got, end - pos)
                System.arraycopy(buf, pos, out, got, k); pos += k; got += k
            }
            return out
        }
        fun toEnd(max: Int): ByteArray {
            val out = ByteArrayOutputStream()
            while (true) {
                if (pos >= end && !fill()) return out.toByteArray()
                val k = end - pos
                if (out.size() + k > max) throw TooLargeException()
                out.write(buf, pos, k); pos = end
            }
        }
    }

    companion object {
        const val MAX_BODY = 128 * 1024
        const val MAX_REDIRECTS = 3
        const val TIMEOUT_MS = 10_000
        const val USER_AGENT = "Reflow Launcher"
        private const val LOOKUP_SLICE_MS = 10
        /** Closes a socket whose TLS handshake is still going at the overall deadline. One daemon thread for every client. */
        private val watchdog = ScheduledThreadPoolExecutor(1) { r -> Thread(r, "reflow-fetch-watchdog").apply { isDaemon = true } }
            .apply { removeOnCancelPolicy = true }
        private const val MAX_LINE = 8 * 1024
        private const val MAX_HEADERS = 64 * 1024
        private val REDIRECTS = setOf(301, 302, 303, 307, 308)
        private val STATUS = Regex("^HTTP/1\\.[01] ([0-9]{3})(?: .*)?$")

        /** The authority of a canonical origin: `ha.example.com:8123` or `[::1]:80`. */
        internal fun hostOf(origin: String): String = origin.substringAfter("://").let { a ->
            if (a.startsWith("[")) a.substring(0, a.indexOf(']') + 1) else a.substringBeforeLast(':')
        }

        private const val UNSAFE = "\"<>\\^`{|}"

        /** Anything outside printable ASCII, or unsafe in a URL, as %XX of its UTF-8 bytes; existing `%XX` stays. */
        private fun pct(s: String): String {
            val sb = StringBuilder()
            for (b in s.toByteArray(Charsets.UTF_8)) {
                val c = b.toInt() and 0xff
                if (c <= 0x20 || c >= 0x7f || c.toChar() in UNSAFE) sb.append('%').append("0123456789ABCDEF"[c shr 4]).append("0123456789ABCDEF"[c and 15])
                else sb.append(c.toChar())
            }
            return sb.toString()
        }

        /** The request target of [url]: path and query, no fragment, `/` when empty, with [pct] applied. */
        internal fun target(url: String): String {
            val noFrag = url.substringBefore('#')
            val rest = noFrag.substringAfter("://").let { a -> val i = a.indexOfFirst { it == '/' || it == '?' }; if (i < 0) "" else a.substring(i) }
            return pct(if (rest.isEmpty() || rest[0] == '?') "/$rest" else rest)
        }

        /** A redirect's `Location` resolved against the URL it answered, or null when it isn't a usable URL. */
        internal fun resolveLocation(base: String, location: String): String? = try {
            URI(pct(base.substringBefore('#'))).resolve(URI(pct(location.trim()))).toString()
        } catch (_: Exception) { null }
    }
}

/** A direct connection: no system proxy, no Wi-Fi proxy, ever. */
object DirectConnector : Connector {
    override fun connect(address: InetAddress, port: Int, timeoutMs: Int): Socket {
        val s = Socket(Proxy.NO_PROXY)
        try { s.connect(InetSocketAddress(address, port), timeoutMs.coerceAtLeast(1)) } catch (e: IOException) { runCatching { s.close() }; throw e }
        return s
    }
}

/** One isolated [FetchClient] per card element id (no shared cache, cookie jar or connections); [cancel] stops one element's fetches. */
class FetchClients(private val make: () -> FetchClient) {
    private val clients = ConcurrentHashMap<String, FetchClient>()
    fun forElement(id: String): FetchClient = clients.getOrPut(id) { make() }
    /** A removed origin or source, or a card that left the file (§6.4): in-flight fetches stop and their results are dropped. */
    fun cancel(id: String) { clients[id]?.cancel() }
    fun cancelAll() { clients.values.forEach { it.cancel() } }
    fun drop(id: String) { clients.remove(id)?.cancel() }
}

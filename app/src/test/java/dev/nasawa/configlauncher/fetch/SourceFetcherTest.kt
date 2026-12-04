package dev.nasawa.configlauncher.fetch

import dev.nasawa.configlauncher.config.Origins
import dev.nasawa.configlauncher.fetch.SourceFetcher.Failure
import dev.nasawa.configlauncher.fetch.SourceFetcher.Outcome
import dev.nasawa.configlauncher.fetch.SourceFetcher.SourceRequest
import dev.nasawa.configlauncher.fetch.SourceFetcher.Waiting
import dev.nasawa.configlauncher.secrets.AuthPlacement.Auth
import dev.nasawa.configlauncher.secrets.SecretStore
import dev.nasawa.configlauncher.secrets.TestCipher
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** #368 RW-8: one source's fetch end to end, with the exact warning sentences. Secret values are made-up markers; no real network, DNS or clock. */
class SourceFetcherTest {
    @get:Rule val tmp = TemporaryFolder()
    private val marker = "zq9-marker-value-48151623"
    private val servers = mutableListOf<TestServer>()
    private fun server(tls: Boolean = false, h: (SeenRequest) -> ByteArray?) = TestServer(if (tls) TestTls.server() else null, h).also { servers += it }
    @After fun close() { servers.forEach { it.close() } }

    private val dns = FakeDns().apply { set("ha.lan", "192.168.1.5"); set("nas.lan", "10.0.0.9"); set("ha.example.com", "10.0.0.7") }
    private val conn = RoutedConnector()
    private val secrets by lazy { SecretStore(File(tmp.root, "secrets"), TestCipher()) }
    private val consent by lazy { File(tmp.root, "consent") }
    private val acks by lazy { HttpSecretAcks(consent) }
    private fun fetcher(level: Int = 7, ssl: javax.net.ssl.SSLSocketFactory? = null) =
        SourceFetcher(FetchClients { FetchClient(level, dns, conn, ssl) }, secrets, acks, level)

    private fun o(url: String) = Origins.ofUrl(url)!!
    private fun req(url: String, auth: List<Auth> = emptyList(), headers: Map<String, String> = emptyMap(), approved: Set<String> = setOf(o(url)), n: Int = 3, widget: String = "agent") =
        SourceRequest(n, "e$n", widget, 0, url, headers, auth, approved)
    private val bearer = listOf(Auth("ha", "bearer"))
    private val src = "elements[3].data.sources[0]"

    // ---- gate ----

    @Test fun belowLevelSevenNothingIsReadPromptedOrSent() {
        val s = server { TestServer.json() }
        val u = "http://ha.lan:${s.port}/x"
        secrets.put("ha", o(u), marker)
        val d = SourceFetcher(FetchClients { FetchClient(dev.nasawa.configlauncher.config.Elements.FL_CARDS_READOUT, dns, conn) }, secrets, acks, dev.nasawa.configlauncher.config.Elements.FL_CARDS_READOUT)   // the level before #370
        assertEquals(Outcome.Inert, d.fetch(req(u, bearer)))
        assertEquals(Outcome.Inert, fetcher(level = 6).fetch(req(u, bearer)))
        assertTrue(s.requests.isEmpty()); assertTrue(dns.calls.isEmpty()); assertTrue(conn.asked.isEmpty())
        assertFalse(secrets.isRejected("ha", o(u)))
    }

    // ---- data ----

    @Test fun anObjectAnswerIsData() {
        val s = server { q -> if (q.target == "/arr") TestServer.json("[1,2]") else TestServer.json("""{"a":1}""") }
        val u = "http://ha.lan:${s.port}/obj?x=1"
        val d = fetcher().fetch(req(u)) as Outcome.Data
        assertTrue(d.json is JsonObject); assertEquals("""{"a":1}""", String(d.body)); assertEquals("http://ha.lan:${s.port}/obj", d.logUrl)
    }

    @Test fun anArrayAtTheTopIsAFailedFetchNotAnAnswer() {
        val s = server { q -> TestServer.response(200, (if (q.target == "/arr") "[1,2,3]" else "{\"v\":\"good\"}").toByteArray()) }
        val u = "http://ha.lan:${s.port}/arr"
        val r = fetcher().fetch(req(u))
        assertTrue("$r", r is Outcome.Failed && r.why == Failure.BadAnswer)
        assertEquals(FetchWarnings.failed(src, o(u), FetchWarnings.Why.NotObject), (r as Outcome.Failed).warning)
        assertEquals("""$src: the answer from "${o(u)}" was a JSON array, but Reflow reads only a JSON object, so the last good data is kept. Point the source at an endpoint that returns a JSON object.""", r.warning)
        assertTrue("an object is still an answer", fetcher().fetch(req("http://ha.lan:${s.port}/obj")) is Outcome.Data)
    }

    @Test fun aScalarRootIsAFailedFetchWithTheWasntAJsonObjectSentence() {
        val bodies = mapOf("/num" to "42", "/float" to "1.5", "/neg" to "-0.5e3", "/padded" to " 7 \n", "/str" to "\"x\"", "/true" to "true", "/false" to "false", "/null" to "null")
        val s = server { q -> TestServer.response(200, bodies.getValue(q.target).toByteArray()) }
        for (p in bodies.keys) {
            val u = "http://ha.lan:${s.port}$p"
            val r = fetcher().fetch(req(u))
            assertTrue("$p $r", r is Outcome.Failed && r.why == Failure.BadAnswer)
            assertEquals("""$src: the answer from "${o(u)}" wasn't a JSON object, so the last good data is kept. Point the source at an endpoint that returns a JSON object.""", (r as Outcome.Failed).warning)
        }
    }

    @Test fun anAnswerThatIsNotValidJsonIsAFailureWithTheNotJsonSentence() {
        val bad = mapOf("/text" to "nope".toByteArray(), "/empty" to ByteArray(0), "/word" to "yes".toByteArray(), "/nan" to "NaN".toByteArray(), "/lead" to "01".toByteArray(), "/trail" to "1.".toByteArray(), "/two" to "1 2".toByteArray(),
            "/latin1" to byteArrayOf('{'.code.toByte(), '"'.code.toByte(), 'a'.code.toByte(), '"'.code.toByte(), ':'.code.toByte(), '"'.code.toByte(), 0xE9.toByte(), '"'.code.toByte(), '}'.code.toByte()),
            "/trunc" to "{\"a\":".toByteArray())
        val s = server { q -> TestServer.response(200, bad.getValue(q.target)) }
        for (p in bad.keys) {
            val u = "http://ha.lan:${s.port}$p"
            val r = fetcher().fetch(req(u))
            assertTrue("$p $r", r is Outcome.Failed && r.why == Failure.BadAnswer)
            assertEquals(p, FetchWarnings.failed(src, o(u), FetchWarnings.Why.NotJson), (r as Outcome.Failed).warning)
        }
    }

    // ---- RW-10 nits (Grace, #405): BOM, nested tokens, JSON whitespace only ----

    private fun answer(body: ByteArray): Outcome {
        val s = server { TestServer.response(200, body) }
        return fetcher().fetch(req("http://ha.lan:${s.port}/x"))
    }
    private val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
    private val nbsp = byteArrayOf(0xC2.toByte(), 0xA0.toByte())

    @Test fun aLeadingByteOrderMarkIsIgnoredAndTheObjectAfterItIsTheAnswer() {
        val d = answer(bom + """{"a":1}""".toByteArray()) as Outcome.Data
        assertEquals("""{"a":1}""", d.json.toString())
        assertTrue("the body keeps its bytes for the same-body check", d.body.size == 10)
        assertTrue(answer(bom + " \n\t\r{}".toByteArray()) is Outcome.Data)
    }
    @Test fun aByteOrderMarkInFrontOfAnArrayAScalarOrNothingKeepsItsOwnFailure() {
        fun why(b: ByteArray) = (answer(b) as Outcome.Failed).warning.substringAfter("the answer from \"http://ha.lan:").substringAfter("\" ")
        val arr = why(bom + "[1]".toByteArray()); val sc = why(bom + "42".toByteArray()); val none = why(bom); val two = why(bom + bom + "{}".toByteArray())
        assertTrue(arr, arr.startsWith("was a JSON array")); assertTrue(sc, sc.startsWith("wasn't a JSON object")); assertTrue(none, none.startsWith("wasn't valid JSON"))
        assertTrue("only one BOM is dropped: a second is not JSON", two.startsWith("wasn't valid JSON"))
        assertTrue("a BOM in the middle is not JSON", (answer("{\"a\":".toByteArray() + bom + "1}".toByteArray()) as Outcome.Failed).warning.contains("wasn't valid JSON"))
    }

    @Test fun aBareTokenAtAnyDepthFailsTheFetchAsNotJsonAndNeverReachesTheCard() {
        val bad = listOf("""{"a":nope}""", """{"a":NaN}""", """{"a":-NaN}""", """{"a":Infinity}""", """{"a":-Infinity}""", """{"a":[1,NaN]}""", """{"a":{"b":{"c":yes}}}""",
            """{"a":undefined}""", """{"a":01}""", """{"a":.5}""", """{"a":1.}""", """{"a":+1}""", """{"a":0x10}""", """{"a":'x'}""", """{"a":True}""", """{"a":NULL}""",
            """{"NaN":nope}""", """[{"a":NaN}]""", """{"a":1,"b":2 x}""")
        for (b in bad) {
            val r = answer(b.toByteArray())
            assertTrue("$b gave $r", r is Outcome.Failed && r.why == Failure.BadAnswer)
            assertTrue("$b: ${(r as Outcome.Failed).warning}", r.warning.contains("wasn't valid JSON"))
        }
    }
    @Test fun theWordsInsideStringsAndRealNumbersAndLiteralsAtDepthStillParse() {
        val good = """{"a":"NaN","b":"nope","c":[1,-2.5e3,0,true,false,null,{"d":"Infinity","e":1E+2}],"f":{"g":{"h":-0.0}}}"""
        val d = answer(good.toByteArray()) as Outcome.Data
        assertEquals(good, d.json.toString())
        // Not the file rules: a duplicate key, a deep nest and an escaped NUL are not what this check is about.
        assertTrue(answer("""{"a":1,"a":2}""".toByteArray()) is Outcome.Data)
        assertTrue(answer("""{"a":"x\u0000y"}""".toByteArray()) is Outcome.Data)
        assertTrue(answer(("[".repeat(60) + "]".repeat(60)).let { """{"a":$it}""" }.toByteArray()) is Outcome.Data)
    }

    @Test fun aNoBreakSpaceBeforeAScalarIsNotJsonAndOnlyJsonWhitespaceIsTrimmed() {
        fun failure(b: ByteArray) = (answer(b) as Outcome.Failed).warning.substringAfter("\" ")
        val sp = nbsp + "42".toByteArray()
        assertTrue(failure(sp), failure(sp).startsWith("wasn't valid JSON"))
        assertTrue(failure("42".toByteArray() + nbsp).startsWith("wasn't valid JSON"))
        assertTrue(failure(nbsp + "{}".toByteArray()).startsWith("wasn't valid JSON"))
        assertTrue(failure("""{"a":""".toByteArray() + nbsp + "42}".toByteArray()).startsWith("wasn't valid JSON"))
        for (ws in listOf("\u2003", "\u000B", "\u000C", "\u0085", "\u3000", "\u200B")) {
            assertTrue("$ws", failure((ws + "42").toByteArray()).startsWith("wasn't valid JSON"))
        }
        // Space, tab, LF and CR are the JSON whitespace: a number around them is a number (so not an object), and an object around them is an answer.
        assertTrue(failure(" \t\r\n42\r\n\t ".toByteArray()).startsWith("wasn't a JSON object"))
        assertTrue(answer(" \t\r\n{\"a\":1}\r\n\t ".toByteArray()) is Outcome.Data)
    }

    @Test fun aTooLargeAnswerAndAStatusAreFailuresWithTheirOwnReason() {
        val s = server { q -> if (q.target == "/big") TestServer.response(200, ByteArray(FetchClient.MAX_BODY + 1)) else TestServer.response(503, "x", reason = "Busy") }
        val big = "http://ha.lan:${s.port}/big"; val st = "http://ha.lan:${s.port}/st"
        assertEquals(FetchWarnings.failed(src, o(big), FetchWarnings.Why.TooLarge), (fetcher().fetch(req(big)) as Outcome.Failed).warning)
        val r = fetcher().fetch(req(st)) as Outcome.Failed
        assertEquals(Failure.BadAnswer, r.why); assertEquals(FetchWarnings.failed(src, o(st), FetchWarnings.Why.Status(503)), r.warning)
    }

    // ---- the exact sentences ----

    @Test fun pragmasFinalCopyIsPinnedWordForWord() {
        val p = "elements[2].data.sources[0]"; val o = "http://ha.lan:8123"; val s = "https://ha.example.com:443"
        assertEquals("""$p: "http://ha.lan:8123" points to a cloud metadata address, which Reflow never contacts, so nothing was sent. Use a different host.""", FetchWarnings.metadata(p, o))
        assertEquals("""$p: "https://ha.example.com" points to a cloud metadata address, which Reflow never contacts, so nothing was sent. Use a different host.""", FetchWarnings.metadata(p, s))
        assertEquals("""$p: "http://ha.lan:8123" isn't approved for this widget, so nothing was sent. Approve that site for the widget, or remove this source.""", FetchWarnings.unapproved(p, o))
        assertEquals("""$p: the server redirected to "http://ha.lan:8123/…", which isn't approved for this widget, so the redirect wasn't followed. Approve that site for the widget, or point the source at its new address.""", FetchWarnings.unapprovedHop(p, o))
        assertEquals("""$p: couldn't connect securely to "https://ha.example.com", so the last good data is kept. Check that the site's certificate is valid and trusted by Android.""", FetchWarnings.tlsFailed(p, s))
        assertEquals("$p: the server sent a redirect without a usable address, so it wasn't followed. Check the source address.", FetchWarnings.badRedirect(p))
        assertEquals("""$p: "https://ha.example.com" answered with HTTP 404, so the last good data is kept. Check the source address and that the server is working.""", FetchWarnings.failed(p, s, FetchWarnings.Why.Status(404)))
        assertEquals("""$p: the answer from "https://ha.example.com" was over 128 KB, so the last good data is kept. Use an endpoint that returns less data.""", FetchWarnings.failed(p, s, FetchWarnings.Why.TooLarge))
        // Pragma's #405 copy (RW-9b): the root must be a JSON object
        assertEquals("""$p: the answer from "https://ha.example.com" wasn't valid JSON, so the last good data is kept. Point the source at an endpoint that returns a JSON object.""", FetchWarnings.failed(p, s, FetchWarnings.Why.NotJson))
        assertEquals("""$p: the answer from "https://ha.example.com" was a JSON array, but Reflow reads only a JSON object, so the last good data is kept. Point the source at an endpoint that returns a JSON object.""", FetchWarnings.failed(p, s, FetchWarnings.Why.NotObject))
        assertEquals("""$p: the answer from "https://ha.example.com" wasn't a JSON object, so the last good data is kept. Point the source at an endpoint that returns a JSON object.""", FetchWarnings.failed(p, s, FetchWarnings.Why.NotAnObject))
        assertEquals("""$p: the answer from "https://ha.example.com" used an encoding Reflow doesn't read, so the last good data is kept. Use an endpoint that returns uncompressed JSON.""", FetchWarnings.failed(p, s, FetchWarnings.Why.Encoded))
        assertEquals("""$p: the answer from "https://ha.example.com" was broken or cut off, so the last good data is kept. Check that the address is an HTTP endpoint and that the server is working.""", FetchWarnings.failed(p, s, FetchWarnings.Why.Broken))
        assertEquals("$p: the request couldn't be built, so nothing was sent. Check the source address and its header values.", FetchWarnings.failed(p, "", FetchWarnings.Why.BadRequest))
        assertEquals("""$p: the request to "https://ha.example.com" couldn't be built, so nothing was sent. Check the source address and its header values.""", FetchWarnings.failed(p, s, FetchWarnings.Why.BadRequest))
        assertEquals("""$p: "https://ha.example.com" didn't answer within 10 seconds, so the last good data is kept. Check that the server is running and reachable.""", FetchWarnings.failed(p, s, FetchWarnings.Why.Timeout))
    }

    @Test fun noLastGoodDataSwapsOnlyTheKeptTailOnTlsFailedAndEveryKeptFailure() {
        val p = "elements[2].data.sources[0]"; val s = "https://ha.example.com:443"
        val reasons = listOf(
            FetchWarnings.tlsFailed(p, s, hasLastGood = true) to FetchWarnings.tlsFailed(p, s, hasLastGood = false),
            FetchWarnings.failed(p, s, FetchWarnings.Why.Status(404), hasLastGood = true) to FetchWarnings.failed(p, s, FetchWarnings.Why.Status(404), hasLastGood = false),
            FetchWarnings.failed(p, s, FetchWarnings.Why.TooLarge, hasLastGood = true) to FetchWarnings.failed(p, s, FetchWarnings.Why.TooLarge, hasLastGood = false),
            FetchWarnings.failed(p, s, FetchWarnings.Why.NotJson, hasLastGood = true) to FetchWarnings.failed(p, s, FetchWarnings.Why.NotJson, hasLastGood = false),
            FetchWarnings.failed(p, s, FetchWarnings.Why.NotObject, hasLastGood = true) to FetchWarnings.failed(p, s, FetchWarnings.Why.NotObject, hasLastGood = false),
            FetchWarnings.failed(p, s, FetchWarnings.Why.NotAnObject, hasLastGood = true) to FetchWarnings.failed(p, s, FetchWarnings.Why.NotAnObject, hasLastGood = false),
            FetchWarnings.failed(p, s, FetchWarnings.Why.Encoded, hasLastGood = true) to FetchWarnings.failed(p, s, FetchWarnings.Why.Encoded, hasLastGood = false),
            FetchWarnings.failed(p, s, FetchWarnings.Why.Broken, hasLastGood = true) to FetchWarnings.failed(p, s, FetchWarnings.Why.Broken, hasLastGood = false),
            FetchWarnings.failed(p, s, FetchWarnings.Why.Timeout, hasLastGood = true) to FetchWarnings.failed(p, s, FetchWarnings.Why.Timeout, hasLastGood = false),
        )
        for ((kept, none) in reasons) {
            assertTrue(kept, FetchWarnings.LAST_GOOD_KEPT in kept)
            assertEquals(kept.replace(FetchWarnings.LAST_GOOD_KEPT, FetchWarnings.NO_LAST_GOOD), none)
            assertTrue(none, FetchWarnings.NO_LAST_GOOD in none && FetchWarnings.LAST_GOOD_KEPT !in none)
        }
        // Pragma's #418 item 2 example, word for word (em dash, straight apostrophe)
        assertEquals(
            """$p: couldn't connect securely to "https://ha.example.com", and there's no last good data yet, so values show — and progress bars stay empty until a fetch works. Check that the site's certificate is valid and trusted by Android.""",
            FetchWarnings.tlsFailed(p, s, hasLastGood = false),
        )
        // "nothing was sent" and "wasn't followed" are unchanged when there is no snapshot
        val unchanged = listOf(
            FetchWarnings.metadata(p, s),
            FetchWarnings.unapproved(p, s),
            FetchWarnings.unapprovedHop(p, s),
            FetchWarnings.badRedirect(p),
            FetchWarnings.failed(p, s, FetchWarnings.Why.BadRequest),
            FetchWarnings.failed(p, "", FetchWarnings.Why.BadRequest),
            FetchWarnings.httpsToHttp(p),
            FetchWarnings.tooManyRedirects(p),
        )
        for (w in unchanged) {
            assertEquals(w, FetchWarnings.withLastGood(w, false))
            assertFalse(w, FetchWarnings.LAST_GOOD_KEPT in w)
        }
    }

    @Test fun noSentenceEchoesAPathQueryHeaderOrBody() {
        val p = "elements[2].data.sources[0]"; val o = "https://ha.example.com:443"
        val all = listOf(FetchWarnings.metadata(p, o), FetchWarnings.unapproved(p, o), FetchWarnings.unapprovedHop(p, o), FetchWarnings.tlsFailed(p, o), FetchWarnings.badRedirect(p),
            FetchWarnings.publicAddress(p, o, true), FetchWarnings.resolvedPublic(p, o, true), FetchWarnings.unreachable(p, o)) +
            listOf(FetchWarnings.Why.Status(500), FetchWarnings.Why.TooLarge, FetchWarnings.Why.NotJson, FetchWarnings.Why.NotObject, FetchWarnings.Why.NotAnObject, FetchWarnings.Why.Encoded, FetchWarnings.Why.Broken, FetchWarnings.Why.BadRequest, FetchWarnings.Why.Timeout).map { FetchWarnings.failed(p, o, it) }
        val withNone = all + listOf(FetchWarnings.tlsFailed(p, o, hasLastGood = false)) +
            listOf(FetchWarnings.Why.Status(500), FetchWarnings.Why.TooLarge, FetchWarnings.Why.NotJson, FetchWarnings.Why.NotObject, FetchWarnings.Why.NotAnObject, FetchWarnings.Why.Encoded, FetchWarnings.Why.Broken, FetchWarnings.Why.Timeout).map { FetchWarnings.failed(p, o, it, hasLastGood = false) }
        for (w in withNone) { assertFalse(w, "/api" in w || "?" in w || "Authorization" in w || "Bearer" in w) }
    }

    @Test fun eachCauseOfAnUnreadableAnswerMapsToItsOwnSentenceAndEchoesNothingFromTheReply() {
        val encoded = """$src: the answer from "http://ha.lan:PORT" used an encoding Reflow doesn't read, so the last good data is kept. Use an endpoint that returns uncompressed JSON."""
        val broken = """$src: the answer from "http://ha.lan:PORT" was broken or cut off, so the last good data is kept. Check that the address is an HTTP endpoint and that the server is working."""
        val s = server { q ->
            when (q.target.substringBefore('?')) {
                "/gzip" -> TestServer.response(200, "xx", mapOf("Content-Encoding" to "gzip"))
                "/te" -> TestServer.response(200, "xx", mapOf("Transfer-Encoding" to "gzip"))
                "/junk" -> "SECRET-JUNK 12345\r\n\r\n".toByteArray()
                "/status" -> "HTTP/9.9 777 SECRET-REASON\r\n\r\n".toByteArray()
                "/len" -> TestServer.response(200, "", mapOf("Content-Length" to "SECRET-LEN"))
                "/chunk" -> "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\nSECRET-CHUNK\r\nhello\r\n".toByteArray()
                "/cut" -> "HTTP/1.1 200 OK\r\nX-Secret: SECRET-HDR\r\nContent-Length: 99\r\n\r\nabc".toByteArray()
                else -> "HTTP/1.1 200 OK\r\nX-Big: ${"a".repeat(70_000)}\r\n\r\n".toByteArray()
            }
        }
        for ((p, want) in listOf("/gzip" to encoded, "/te" to encoded, "/junk" to broken, "/status" to broken, "/len" to broken, "/chunk" to broken, "/cut" to broken, "/bighead" to broken)) {
            val u = "http://ha.lan:${s.port}$p?k=v"
            val r = fetcher().fetch(req(u)) as Outcome.Failed
            assertEquals(p, Failure.BadAnswer, r.why)
            assertEquals(p, want.replace("PORT", s.port.toString()), r.warning)
            assertFalse(r.warning, "SECRET" in r.warning || "k=v" in r.warning || "777" in r.warning || "99" in r.warning.replace(s.port.toString(), ""))
        }
    }

    @Test fun aSourceWithNoUsableAddressSaysSoWithoutAnOrigin() {
        val r = fetcher().fetch(req("not a url", approved = emptySet())) as Outcome.Failed
        assertEquals(Failure.BadRequest, r.why)
        assertEquals("$src: the request couldn't be built, so nothing was sent. Check the source address and its header values.", r.warning)
        assertFalse("\"\"" in r.warning)
    }

    @Test fun anHttpNameWithBothLanAndPublicAnswersIsRefusedBeforeAnyByteIsSent() {
        // #399: every answer is checked, and a name is refused if any answer is public, even when another is a LAN address.
        val s = server { TestServer.json() }
        for ((i, answers) in listOf(listOf("192.168.1.5", "93.184.216.34"), listOf("93.184.216.34", "192.168.1.5"), listOf("10.0.0.9", "::ffff:8.8.8.8")).withIndex()) {
            dns.set("mixed$i.lan", *answers.toTypedArray())
            val u = "http://mixed$i.lan:${s.port}/x"
            val r = fetcher().fetch(req(u)) as Outcome.Failed
            assertEquals(Failure.Refused, r.why)
            assertEquals("""$src: "http://mixed$i.lan:${s.port}" resolved to a public address, so http isn't allowed there. Use https, or a host on your own network.""", r.warning)
        }
        assertTrue(conn.asked.isEmpty()); assertTrue(s.requests.isEmpty())
    }

    @Test fun theWarningsAreTheSpecsExactSentences() {
        assertEquals("""elements[3]: widget "agent" needs the secret "ha" on this phone.""", FetchWarnings.secretMissing("elements[3]", "agent", "ha"))
        assertEquals("""elements[3]: widget "agent" has a rejected secret "ha" on this phone. Open it to enter a new one.""", FetchWarnings.secretRejected("elements[3]", "agent", "ha"))
        assertEquals("""elements[3]: widget "agent" is waiting for your OK to send ha unencrypted on your network.""", FetchWarnings.waitingForOk("elements[3]", "agent", "ha"))
        assertEquals("""elements[2].data.sources[0]: "http://203.0.113.5" is a public address, so http isn't allowed there. Use https, or a host on your own network.""",
            FetchWarnings.publicAddress("elements[2].data.sources[0]", "http://203.0.113.5:80", hop = false))
        assertEquals("""elements[2].data.sources[0]: "http://example.com" resolved to a public address, so http isn't allowed there. Use https, or a host on your own network.""",
            FetchWarnings.resolvedPublic("elements[2].data.sources[0]", "http://example.com:80", hop = false))
        assertEquals("""elements[2].data.sources[0]: a redirect to "http://203.0.113.5/…" is a public address, so http isn't allowed there. Use https, or a host on your own network.""",
            FetchWarnings.publicAddress("elements[2].data.sources[0]", "http://203.0.113.5:80", hop = true))
        assertEquals("""elements[2].data.sources[0]: "http://ha.lan/…" resolved to a public address, so http isn't allowed there. Use https, or a host on your own network.""",
            FetchWarnings.resolvedPublic("elements[2].data.sources[0]", "http://ha.lan:80", hop = true))
        assertEquals("elements[2].data.sources[0]: a redirect from https to http was refused, so the widget didn't follow it.", FetchWarnings.httpsToHttp("elements[2].data.sources[0]"))
        assertEquals("elements[2].data.sources[0]: the request was redirected too many times, so the fetch was stopped.", FetchWarnings.tooManyRedirects("elements[2].data.sources[0]"))
        assertEquals("Can't reach http://ha.lan:8123. Reflow connects directly and doesn't use network proxies.", FetchWarnings.unreachableText("http://ha.lan:8123"))
        assertEquals("Can't reach https://ha.example.com. Reflow connects directly and doesn't use network proxies.", FetchWarnings.unreachableText("https://ha.example.com:443"))
    }

    @Test fun aLiteralPublicHttpAddressIsRefusedBeforeAnythingIsResolvedOrConnected() {
        val u = "http://203.0.113.5/x"
        val r = fetcher().fetch(req(u)) as Outcome.Failed
        assertEquals(Failure.Refused, r.why)
        assertEquals("""$src: "http://203.0.113.5" is a public address, so http isn't allowed there. Use https, or a host on your own network.""", r.warning)
        assertTrue(dns.calls.isEmpty()); assertTrue(conn.asked.isEmpty())
    }

    @Test fun theCheckOrderIsApprovedOriginThenLiteralAddressThenTheHttpOkThenTheAddressAtConnect() {
        // Archimedes: 1. approved origin, 2. a literal IP's public/LAN check (no DNS), 3. the http OK, 4. the resolved address at connect.
        val lit = "http://203.0.113.5/x"
        secrets.put("ha", o(lit), marker)
        assertEquals(Failure.Unapproved, (fetcher().fetch(req(lit, bearer, approved = emptySet())) as Outcome.Failed).why)
        // A literal public IP with a secret is refused WITHOUT asking for the OK.
        val r = fetcher().fetch(req(lit, bearer)) as Outcome.Failed
        assertEquals("""$src: "http://203.0.113.5" is a public address, so http isn't allowed there. Use https, or a host on your own network.""", r.warning)
        assertTrue(dns.calls.isEmpty()); assertTrue(conn.asked.isEmpty())
        // A name that resolves public still asks for the OK first, and is refused at connect once it is given.
        dns.set("example.com", "93.184.216.34")
        val u = "http://example.com/x"
        secrets.put("ha", o(u), marker)
        assertEquals(Outcome.Wait(Waiting.NeedsOk, """elements[3]: widget "agent" is waiting for your OK to send ha unencrypted on your network."""), fetcher().fetch(req(u, bearer)))
        assertTrue("example.com" !in dns.calls)
        acks.acknowledge("ha", o(u))
        val c = fetcher().fetch(req(u, bearer)) as Outcome.Failed
        assertEquals("""$src: "http://example.com" resolved to a public address, so http isn't allowed there. Use https, or a host on your own network.""", c.warning)
        assertTrue("example.com" in dns.calls); assertTrue(conn.asked.isEmpty())
    }

    @Test fun everyFormOfALiteralPublicAddressSkipsOnlyThatSourceAndLanFormsFetch() {
        val s = server { TestServer.json() }
        val lanUrl = "http://ha.lan:${s.port}/ok"
        for (lit in listOf("203.0.113.5", "[2001:4860:4860::8888]", "[::ffff:8.8.8.8]", "[64:ff9b::808:808]", "[2606:4700::1111]")) {
            val u = "http://$lit/x"
            val approved = setOf(o(u), o(lanUrl))
            val bad = fetcher().fetch(req(u, approved = approved)) as Outcome.Failed       // source 0 of the card
            assertEquals(lit, Failure.Refused, bad.why)
            assertEquals(lit, """$src: "${o(u).removeSuffix(":80")}" is a public address, so http isn't allowed there. Use https, or a host on your own network.""", bad.warning)
            assertTrue(lit, fetcher().fetch(SourceRequest(3, "e3", "agent", 1, lanUrl, emptyMap(), emptyList(), approved)) is Outcome.Data)   // source 1 of the same card
        }
        assertTrue("only the named LAN host was looked up; no literal was", dns.calls.all { it == "ha.lan" })
        assertEquals(5, s.requests.size)
    }

    @Test fun aHostThatOnlyLooksNumericGetsNoPreCheckAndGoesToTheResolver() {
        // Archimedes: 999.1.1.1, 127.1, 0x7f.0.0.1 and 010.0.0.1 aren't valid IPv4 literals. No pre-check: the resolver is asked,
        // and the address it answers is what the connected-address check guards.
        val s = server { TestServer.json() }
        val hosts = listOf("999.1.1.1", "127.1", "0x7f.0.0.1", "010.0.0.1")
        for (h in hosts) assertNull(h, Addresses.literal(h))
        for (h in hosts) {
            dns.set(h, "93.184.216.34")
            val u = "http://$h:${s.port}/x"
            val r = fetcher().fetch(req(u)) as Outcome.Failed                              // answered public: refused at connect, as for any name
            assertEquals(h, """$src: "http://$h:${s.port}" resolved to a public address, so http isn't allowed there. Use https, or a host on your own network.""", r.warning)
            assertTrue(h, h in dns.calls)
            dns.set(h, "192.168.1.9")
            assertTrue(h, fetcher().fetch(req(u)) is Outcome.Data)                        // answered LAN: allowed
        }
        assertTrue(conn.asked.all { it.hostAddress == "192.168.1.9" })
    }

    @Test fun aSecretForgottenDuringARedirectNeverGoesOverHttpWithoutTheOk() {
        lateinit var base: String
        val s = server { q -> if (q.target == "/a") { acks.forget("ha", o(base)); TestServer.redirect("/b") } else TestServer.json() }
        base = "http://ha.lan:${s.port}"
        secrets.put("ha", o(base), marker); acks.acknowledge("ha", o(base))
        val r = fetcher().fetch(req("$base/a", bearer))
        assertTrue(r.toString(), r is Outcome.Failed)
        assertEquals(listOf("/a"), s.requests.map { it.target })
    }

    @Test fun anHttpNameThatResolvesPublicSaysSoAndNeverConnects() {
        // The spec's own example name: a name is never refused before it is resolved (no list of public names); it is refused at connect time.
        dns.set("example.com", "93.184.216.34")
        val r = fetcher().fetch(req("http://example.com/x")) as Outcome.Failed
        assertEquals(Failure.Refused, r.why)
        assertEquals("""$src: "http://example.com" resolved to a public address, so http isn't allowed there. Use https, or a host on your own network.""", r.warning)
        assertTrue(conn.asked.isEmpty())
    }

    @Test fun aMetadataAddressIsRefusedOnBothSchemes() {
        dns.set("meta.lan", "169.254.169.254")
        for (u in listOf("http://meta.lan/x", "https://meta.lan/x", "http://169.254.169.254/latest", "https://[fd00:ec2::254]/x")) {
            val r = fetcher().fetch(req(u)) as Outcome.Failed
            assertEquals(u, Failure.Refused, r.why); assertTrue(r.warning, r.warning.startsWith("$src: \""))
        }
        assertTrue(conn.asked.isEmpty())
    }

    @Test fun anUnreachableHostGivesTheDirectConnectSentenceAndNeverAProxyFallback() {
        val closed = java.net.ServerSocket(0).use { it.localPort }
        val u = "http://ha.lan:$closed/x"
        val refuse = SourceFetcher(FetchClients { FetchClient(7, dns, { _, _, _ -> throw java.io.IOException("no") }) }, secrets, acks, 7)
        val r = refuse.fetch(req(u)) as Outcome.Failed
        assertEquals(Failure.Unreachable, r.why)
        assertEquals("$src: Can't reach http://ha.lan:$closed. Reflow connects directly and doesn't use network proxies.", r.warning)
        // And a real closed port through the real connector (nothing listens on it).
        val real = SourceFetcher(FetchClients { FetchClient(7) }, secrets, acks, 7)
        val lit = "http://127.0.0.1:$closed/x"
        val r2 = real.fetch(req(lit)) as Outcome.Failed
        assertEquals("$src: Can't reach http://127.0.0.1:$closed. Reflow connects directly and doesn't use network proxies.", r2.warning)
    }

    @Test fun aRedirectToAPublicAddressAndOtherRedirectRefusalsHaveTheirSentences() {
        val s = server { q ->
            when (q.target) {
                "/pub" -> TestServer.redirect("http://93.184.216.34/x")
                "/loop" -> TestServer.redirect("/loop2"); "/loop2" -> TestServer.redirect("/loop")
                "/n0" -> TestServer.redirect("/n1"); "/n1" -> TestServer.redirect("/n2"); "/n2" -> TestServer.redirect("/n3"); "/n3" -> TestServer.redirect("/n4"); "/n4" -> TestServer.redirect("/n5")
                else -> TestServer.json()
            }
        }
        fun u(p: String) = "http://ha.lan:${s.port}$p"
        assertEquals("""$src: a redirect to "http://93.184.216.34/…" is a public address, so http isn't allowed there. Use https, or a host on your own network.""", (fetcher().fetch(req(u("/pub"), approved = setOf(o(u("/pub")), o("http://93.184.216.34")))) as Outcome.Failed).warning)
        // A card that doesn't list that origin gets the unapproved sentence first (#399).
        assertEquals(FetchWarnings.unapprovedHop(src, "http://93.184.216.34:80"), (fetcher().fetch(req(u("/pub"))) as Outcome.Failed).warning)
        assertEquals("$src: the request was redirected too many times, so the fetch was stopped.", (fetcher().fetch(req(u("/n0"))) as Outcome.Failed).warning)
        assertEquals("$src: the request was redirected too many times, so the fetch was stopped.", (fetcher().fetch(req(u("/loop"))) as Outcome.Failed).warning)
    }

    @Test fun aRedirectFromHttpsToHttpIsRefusedWithItsSentence() {
        val plain = server { TestServer.json() }
        val tls = server(tls = true) { TestServer.redirect("http://ha.lan:${plain.port}/x") }
        val u = "https://ha.example.com:${tls.port}/a"
        val r = fetcher(ssl = TestTls.client().socketFactory).fetch(req(u, approved = setOf(o(u), o("http://ha.lan:${plain.port}")))) as Outcome.Failed
        assertEquals("$src: a redirect from https to http was refused, so the widget didn't follow it.", r.warning); assertTrue(plain.requests.isEmpty())
    }

    @Test fun aSameOriginRedirectThatResolvesPublicSaysResolvedToAPublicAddress() {
        val s = server { q -> if (q.target == "/a") TestServer.redirect("/b") else TestServer.json() }
        dns.sequence("ha.lan", listOf("192.168.1.5"), listOf("93.184.216.34"))
        val u = "http://ha.lan:${s.port}/a"
        assertEquals("""$src: "http://ha.lan:${s.port}/…" resolved to a public address, so http isn't allowed there. Use https, or a host on your own network.""", (fetcher().fetch(req(u)) as Outcome.Failed).warning)
    }

    @Test fun anOriginTheWidgetIsNotApprovedForNeverLeavesThePhone() {
        val s = server { TestServer.json() }
        val u = "http://ha.lan:${s.port}/x"
        val r = fetcher().fetch(req(u, approved = setOf(o("http://nas.lan:${s.port}")))) as Outcome.Failed
        assertEquals(Failure.Unapproved, r.why); assertEquals(FetchWarnings.unapproved(src, o(u)), r.warning)
        assertTrue(dns.calls.isEmpty()); assertTrue(conn.asked.isEmpty()); assertTrue(s.requests.isEmpty())
        val b = server { TestServer.json() }
        val a = server { TestServer.redirect("http://nas.lan:${b.port}/x") }
        val v = "http://ha.lan:${a.port}/x"
        val r2 = fetcher().fetch(req(v)) as Outcome.Failed
        assertEquals(FetchWarnings.unapprovedHop(src, o("http://nas.lan:${b.port}")), r2.warning); assertTrue(b.requests.isEmpty())
        assertEquals(Failure.BadRequest, (fetcher().fetch(req("not a url", approved = emptySet())) as Outcome.Failed).why)
    }

    @Test fun aSelfSignedOriginIsATlsFailureUntilRw11() {
        val tls = server(tls = true) { TestServer.json() }
        val u = "https://ha.example.com:${tls.port}/x"
        val r = fetcher().fetch(req(u)) as Outcome.Failed       // the default trust store does not know the certificate
        assertEquals(Failure.Tls, r.why); assertEquals(FetchWarnings.tlsFailed(src, o(u)), r.warning); assertTrue(tls.requests.isEmpty())
    }

    @Test fun anHttpsHostThatResolvesToAPrivateAddressProceedsWithNoPrivateAddressWarning() {
        val tls = server(tls = true) { TestServer.json("""{"ok":1}""") }
        for (ip in listOf("10.0.0.7", "100.64.0.5")) {
            dns.set("ha.example.com", ip)
            val u = "https://ha.example.com:${tls.port}/x"
            val r = fetcher(ssl = TestTls.client().socketFactory).fetch(req(u))
            assertTrue("$ip $r", r is Outcome.Data)
        }
    }

    // ---- secrets ----

    @Test fun aMissingSecretWaitsWithItsSentenceAndSendsNothing() {
        val s = server { TestServer.json() }
        val u = "http://ha.lan:${s.port}/x"
        val r = fetcher().fetch(req(u, bearer))
        assertEquals(Outcome.Wait(Waiting.SecretMissing, """elements[3]: widget "agent" needs the secret "ha" on this phone."""), r)
        assertTrue(s.requests.isEmpty()); assertTrue(conn.asked.isEmpty())
    }

    @Test fun aRejectedSecretWaitsWithItsSentenceAndSendsNothing() {
        val s = server { TestServer.json() }
        val u = "http://ha.lan:${s.port}/x"
        secrets.put("ha", o(u), marker); secrets.markRejected("ha", o(u)); acks.acknowledge("ha", o(u))
        val r = fetcher().fetch(req(u, bearer))
        assertEquals(Outcome.Wait(Waiting.SecretRejected, """elements[3]: widget "agent" has a rejected secret "ha" on this phone. Open it to enter a new one."""), r)
        assertTrue(s.requests.isEmpty())
    }

    @Test fun aSecretOverHttpWaitsForTheOneTimeOkAndNothingLeavesThePhoneUntilThen() {
        val s = server { TestServer.json() }
        val u = "http://ha.lan:${s.port}/x"
        secrets.put("ha", o(u), marker)
        val r = fetcher().fetch(req(u, bearer))
        assertEquals(Outcome.Wait(Waiting.NeedsOk, """elements[3]: widget "agent" is waiting for your OK to send ha unencrypted on your network."""), r)
        // RW-10 (#410): a fetch never opens the sheet, however often it runs (the sheet follows `Allow`, or the row's `Send unencrypted…`). Still nothing is sent.
        repeat(3) { assertTrue(fetcher().fetch(req(u, bearer)) is Outcome.Wait) }
        assertTrue(s.requests.isEmpty())
        // Send unencrypted: the next fetch goes out, with the secret.
        acks.acknowledge("ha", o(u))
        assertTrue(fetcher().fetch(req(u, bearer)) is Outcome.Data)
        assertEquals("Bearer $marker", s.requests.single().header("authorization"))
    }

    @Test fun theOkIsPerSecretNameAndOriginAndSurvivesARestart() {
        val a = server { TestServer.json() }; val b = server { TestServer.json() }
        val ua = "http://ha.lan:${a.port}/x"; val ub = "http://ha.lan:${b.port}/x"
        secrets.put("ha", o(ua), marker); secrets.put("ha", o(ub), marker); secrets.put("other", o(ua), marker)
        acks.acknowledge("ha", o(ua))
        assertTrue(fetcher().fetch(req(ua, bearer)) is Outcome.Data)
        assertTrue(fetcher().fetch(req(ub, bearer)) is Outcome.Wait)                                     // another origin (port)
        assertTrue(fetcher().fetch(req(ua, listOf(Auth("other", "bearer")))) is Outcome.Wait)            // another secret name
        assertTrue(b.requests.isEmpty())
        // A new process: the same file.
        val again = HttpSecretAcks(consent)
        assertTrue(again.isAcknowledged("ha", o(ua))); assertFalse(again.isAcknowledged("ha", o(ub))); assertFalse(again.isAcknowledged("other", o(ua)))
    }

    @Test fun forgetSecretClearsTheOkAndTheSecretTogether() {
        val s = server { TestServer.json() }
        val u = "http://ha.lan:${s.port}/x"
        secrets.put("ha", o(u), marker); acks.acknowledge("ha", o(u))
        assertTrue(SecretForget.forget(secrets, acks, "ha", o(u)))
        assertFalse(acks.isAcknowledged("ha", o(u))); assertFalse(secrets.has("ha", o(u))); assertFalse(HttpSecretAcks(consent).isAcknowledged("ha", o(u)))
        // Entered again: asks again.
        secrets.put("ha", o(u), marker)
        assertTrue(fetcher().fetch(req(u, bearer)) is Outcome.Wait); assertTrue(s.requests.isEmpty())
        // Forgetting a secret that was never acknowledged is fine.
        assertFalse(SecretForget.forget(secrets, acks, "nope", o(u)))
    }

    @Test fun aSecretOverHttpsNeedsNoOk() {
        val tls = server(tls = true) { TestServer.json() }
        val u = "https://ha.example.com:${tls.port}/x"
        secrets.put("ha", o(u), marker)
        val r = fetcher(ssl = TestTls.client().socketFactory).fetch(req(u, bearer))
        assertTrue(r.toString(), r is Outcome.Data)
        assertEquals("Bearer $marker", tls.requests.single().header("authorization"))
    }

    @Test fun withNoPromptSinkTheFetchStillWaits() {
        val s = server { TestServer.json() }
        val u = "http://ha.lan:${s.port}/x"
        secrets.put("ha", o(u), marker)
        assertTrue(fetcher().fetch(req(u, bearer)) is Outcome.Wait); assertTrue(s.requests.isEmpty())
    }

    @Test fun eachPlacementIsSentAsDeclaredAndTheQuerySecretIsNeverInTheLogUrlOrAWarning() {
        val s = server { q -> if (q.target.startsWith("/ok")) TestServer.json() else TestServer.response(404, "no", reason = "Nope") }
        val base = "http://ha.lan:${s.port}"
        secrets.put("ha", o(base), marker); acks.acknowledge("ha", o(base))
        val auth = listOf(Auth("ha", "bearer"), Auth("ha", "header", "X-Api-Key"), Auth("ha", "query", "key"))
        val d = fetcher().fetch(req("$base/ok?q=1", auth, mapOf("X-Lit" to "lit"))) as Outcome.Data
        val q = s.requests.single()
        assertEquals("Bearer $marker", q.header("authorization")); assertEquals(marker, q.header("x-api-key")); assertEquals("lit", q.header("x-lit"))
        assertEquals("/ok?q=1&key=$marker", q.target)
        assertEquals("$base/ok", d.logUrl); assertFalse(marker in d.logUrl); assertFalse(marker in d.toString())
        val f = fetcher().fetch(req("$base/missing", auth)) as Outcome.Failed
        assertFalse(f.warning, marker in f.warning); assertFalse(marker in f.toString())
    }

    @Test fun aServerThatRefusesTheSecretMarksItRejectedAndKeepsNothingSent() {
        val s = server { q -> TestServer.response(if (q.target == "/403") 403 else 401, "no", reason = "No") }
        val base = "http://ha.lan:${s.port}"
        secrets.put("ha", o(base), marker); acks.acknowledge("ha", o(base))
        for (p in listOf("/401", "/403")) {
            secrets.put("ha", o(base), marker)
            val r = fetcher().fetch(req(base + p, bearer))
            assertEquals(Outcome.Rejected(listOf("ha"), listOf("""elements[3]: widget "agent" has a rejected secret "ha" on this phone. Open it to enter a new one.""")), r)
            assertTrue(secrets.isRejected("ha", o(base)))
        }
        // The next fetch waits for a new value and sends nothing.
        val before = s.requests.size
        assertTrue(fetcher().fetch(req("$base/401", bearer)) is Outcome.Wait); assertEquals(before, s.requests.size)
    }

    @Test fun aRefusalMarksEverySecretTheSourceSentAndWarnsOncePerSecret() {
        val s = server { TestServer.response(401, "no", reason = "No") }
        val base = "http://ha.lan:${s.port}"; val other = "http://nas.lan:${s.port}"
        secrets.put("ha", o(base), marker); secrets.put("k", o(base), "second-marker"); secrets.put("ha", o(other), marker)
        acks.acknowledge("ha", o(base)); acks.acknowledge("k", o(base))
        val r = fetcher().fetch(req("$base/x", listOf(Auth("ha", "bearer"), Auth("k", "header", "X-Api-Key"), Auth("ha", "query", "key")))) as Outcome.Rejected
        assertEquals(listOf("ha", "k"), r.secrets)                                                  // each once, in auth order
        assertEquals(listOf(FetchWarnings.secretRejected("elements[3]", "agent", "ha"), FetchWarnings.secretRejected("elements[3]", "agent", "k")), r.warnings)
        assertTrue(secrets.isRejected("ha", o(base))); assertTrue(secrets.isRejected("k", o(base)))
        assertFalse("a secret for another origin is untouched", secrets.isRejected("ha", o(other)))
    }

    @Test fun theSourceResumesOnlyWhenEverySecretItNeedsIsReEntered() {
        val s = server { q -> if (q.header("authorization") == "Bearer new-ha" && q.header("x-api-key") == "new-k") TestServer.json() else TestServer.response(401, "no", reason = "No") }
        val base = "http://ha.lan:${s.port}"; val other = "http://nas.lan:${s.port}"
        secrets.put("ha", o(base), "old-ha"); secrets.put("k", o(base), "old-k"); secrets.put("ha", o(other), "other-ha")
        acks.acknowledge("ha", o(base)); acks.acknowledge("k", o(base))
        val auth = listOf(Auth("ha", "bearer"), Auth("k", "header", "X-Api-Key"))
        assertTrue(fetcher().fetch(req("$base/x", auth)) is Outcome.Rejected)
        val sent = s.requests.size
        // Re-entering one of two does not resume: the other is still rejected, and nothing is sent.
        secrets.put("ha", o(base), "new-ha")
        assertFalse(secrets.isRejected("ha", o(base))); assertTrue(secrets.isRejected("k", o(base)))
        assertEquals(Outcome.Wait(Waiting.SecretRejected, FetchWarnings.secretRejected("elements[3]", "agent", "k")), fetcher().fetch(req("$base/x", auth)))
        assertEquals(sent, s.requests.size)
        // The other order too: only the other secret is named, and still no request.
        secrets.markRejected("ha", o(base)); secrets.put("k", o(base), "new-k")
        assertEquals(Outcome.Wait(Waiting.SecretRejected, FetchWarnings.secretRejected("elements[3]", "agent", "ha")), fetcher().fetch(req("$base/x", auth)))
        assertEquals(sent, s.requests.size)
        // Both re-entered: it resumes.
        secrets.put("ha", o(base), "new-ha")
        assertTrue(fetcher().fetch(req("$base/x", auth)) is Outcome.Data)
        // Re-entering clears only that (name, origin): the same name at another origin was never marked, and a marked one elsewhere stays marked.
        secrets.markRejected("ha", o(other))
        secrets.put("ha", o(base), "again")
        assertTrue(secrets.isRejected("ha", o(other)))
    }

    @Test fun aRefusalWithoutASecretIsAPlainFailureAndNothingIsMarked() {
        val s = server { TestServer.response(401, "no", reason = "No") }
        val base = "http://ha.lan:${s.port}"
        secrets.put("ha", o(base), marker)
        val r = fetcher().fetch(req("$base/x")) as Outcome.Failed
        assertEquals(FetchWarnings.failed(src, o(base), FetchWarnings.Why.Status(401)), r.warning); assertFalse(secrets.isRejected("ha", o(base)))
    }

    @Test fun aSecretIsReattachedOnASameOriginHopAndDroppedOnAnotherApprovedOrigin() {
        val b = server { TestServer.json() }
        val a = server { q -> when (q.target.substringBefore('?')) { "/a" -> TestServer.redirect("/same?r=1"); "/same" -> TestServer.redirect("http://nas.lan:${b.port}/other"); else -> TestServer.json() } }
        val ua = "http://ha.lan:${a.port}/a"; val ob = o("http://nas.lan:${b.port}")
        secrets.put("ha", o(ua), marker); acks.acknowledge("ha", o(ua))
        val r = fetcher().fetch(req(ua, bearer + Auth("ha", "query", "key"), mapOf("X-Lit" to "lit"), approved = setOf(o(ua), ob)))
        assertTrue(r.toString(), r is Outcome.Data)
        assertEquals("Bearer $marker", a.requests[0].header("authorization")); assertEquals("Bearer $marker", a.requests[1].header("authorization"))
        assertTrue(a.requests[1].target.startsWith("/same?r=1&key=")); assertTrue(a.requests[1].target.endsWith(marker))
        val seen = b.requests.single()
        assertNull(seen.header("authorization")); assertFalse(marker in seen.text); assertEquals("lit", seen.header("x-lit")); assertNull(seen.header("referer"))
    }

    @Test fun aRefusalFromAnotherOriginAfterARedirectDoesNotMarkTheSecretRejected() {
        val b = server { TestServer.response(401, "no", reason = "No") }
        val a = server { TestServer.redirect("http://nas.lan:${b.port}/x") }
        val ua = "http://ha.lan:${a.port}/a"
        secrets.put("ha", o(ua), marker); acks.acknowledge("ha", o(ua))
        val r = fetcher().fetch(req(ua, bearer, approved = setOf(o(ua), o("http://nas.lan:${b.port}"))))
        assertTrue(r.toString(), r is Outcome.Failed); assertFalse(secrets.isRejected("ha", o(ua)))
    }

    @Test fun aSecretIsOnlyEverTakenForTheOriginBeingRequested() {
        val s = server { TestServer.json() }
        val other = "http://nas.lan:${s.port}"; val u = "http://ha.lan:${s.port}/x"
        secrets.put("ha", other, marker); acks.acknowledge("ha", other)
        assertTrue(fetcher().fetch(req(u, bearer)) is Outcome.Wait)                // the secret is for another origin
        assertTrue(s.requests.isEmpty())
    }

    @Test fun anAuthDeclarationThatCantBePlacedIsABadRequest() {
        val s = server { TestServer.json() }
        val u = "http://ha.lan:${s.port}/x"
        val r = fetcher().fetch(req(u, listOf(Auth("ha", "header")))) as Outcome.Failed       // header with no name
        assertEquals(Failure.BadRequest, r.why); assertTrue(s.requests.isEmpty())
    }

    @Test fun aHeaderValueThatIsTwoByteNonAsciiGoesThroughTheWholePathAsUtf8() {
        val s = server { TestServer.json() }
        val u = "http://ha.lan:${s.port}/x"
        val r = fetcher().fetch(req(u, headers = mapOf("X-Name" to "\u00e9\u00e8")))
        assertTrue(r.toString(), r is Outcome.Data)
        val raw = s.requests.single().raw
        val want = "X-Name: ".toByteArray() + byteArrayOf(0xC3.toByte(), 0xA9.toByte(), 0xC3.toByte(), 0xA8.toByte())
        assertTrue(String(raw, Charsets.ISO_8859_1).contains(String(want, Charsets.ISO_8859_1)))
    }

    @Test fun nothingPrintsASecretOrAnOutcome() {
        val s = server { TestServer.json() }
        val u = "http://ha.lan:${s.port}/x"
        secrets.put("ha", o(u), marker)
        val r = req(u, bearer)
        assertFalse(marker in r.toString()); assertFalse(marker in Prepared(u + "?k=$marker", mapOf("Authorization" to marker)).toString())
        assertFalse(marker in fetcher().fetch(r).toString())
    }
}

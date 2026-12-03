package dev.nasawa.configlauncher.fetch

import dev.nasawa.configlauncher.config.Origins
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketAddress
import java.net.URI
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** #368 RW-8: the transport rules of reflow-widgets.md §5 and §6.5, against a real socket server on loopback. No real DNS, no real clock in the logic. */
class FetchClientTest {
    private val servers = mutableListOf<TestServer>()
    private fun server(tls: Boolean = false, h: (SeenRequest) -> ByteArray?): TestServer =
        TestServer(if (tls) TestTls.server() else null, h).also { servers += it }
    @After fun close() { servers.forEach { it.close() } }

    private fun o(url: String) = Origins.ofUrl(url)!!
    private fun approve(vararg urls: String) = urls.map(::o).toSet()
    private val plain: (String, Boolean) -> Prepared? = { u, _ -> Prepared(u, emptyMap()) }
    private fun client(dns: Dns, connector: Connector = RoutedConnector(), level: Int = 7, ssl: javax.net.ssl.SSLSocketFactory? = null, timeoutMs: Int = 10_000, clock: () -> Long = { 0L }) =
        FetchClient(level, dns, connector, ssl, timeoutMs, clock)
    private fun lanDns() = FakeDns().apply { set("ha.lan", "192.168.1.5"); set("nas.lan", "10.0.0.9") }

    // ---- request shape ----

    @Test fun theRequestIsAPlainGetWithFixedHeadersAndNothingElse() {
        val s = server { TestServer.json() }
        val url = "http://ha.lan:${s.port}/api/states?x=1"
        val r = client(lanDns()).fetch(url, approve(url)) { u, _ -> Prepared(u, mapOf("X-Api" to "v1", "Authorization" to "Bearer abc"), true) }
        assertTrue(r.toString(), r is Reply.Ok); assertEquals(200, (r as Reply.Ok).status); assertTrue(r.finalCarriedSecret)
        val q = s.requests.single()
        assertEquals("GET /api/states?x=1 HTTP/1.1", q.line)
        assertEquals("ha.lan:${s.port}", q.header("host")); assertEquals("Reflow Launcher", q.header("user-agent"))
        assertEquals("identity", q.header("accept-encoding")); assertEquals("close", q.header("connection")); assertEquals("application/json", q.header("accept"))
        assertEquals("v1", q.header("x-api")); assertEquals("Bearer abc", q.header("authorization"))
        assertEquals(setOf("host", "user-agent", "accept-encoding", "connection", "accept", "x-api", "authorization"), q.headerNames().toSet())
        assertNull(q.header("cookie")); assertNull(q.header("referer")); assertNull(q.header("content-length")); assertTrue(q.text.endsWith("\r\n\r\n"))
    }

    @Test fun aSourceCannotSetTheHeadersTheClientOwns() {
        val s = server { TestServer.json() }
        val url = "http://ha.lan:${s.port}/"
        client(lanDns()).fetch(url, approve(url)) { u, _ ->
            Prepared(u, mapOf("Cookie" to "a=b", "Referer" to "http://x", "User-Agent" to "Evil", "Host" to "evil", "Accept-Encoding" to "gzip", "Connection" to "keep-alive",
                "Content-Length" to "5", "Transfer-Encoding" to "chunked", "Accept" to "text/plain"))
        }
        val q = s.requests.single()
        assertNull(q.header("cookie")); assertNull(q.header("referer")); assertEquals("Reflow Launcher", q.header("user-agent")); assertEquals("ha.lan:${s.port}", q.header("host"))
        assertEquals("identity", q.header("accept-encoding")); assertEquals("close", q.header("connection")); assertNull(q.header("content-length")); assertNull(q.header("transfer-encoding"))
        assertEquals("text/plain", q.header("accept")); assertEquals(1, q.headerNames().count { it == "accept" })
    }

    @Test fun aTwoByteNonAsciiHeaderValueIsSentAsUtf8AndDoesNotThrow() {
        val s = server { TestServer.json() }
        val url = "http://ha.lan:${s.port}/"
        val r = client(lanDns()).fetch(url, approve(url)) { u, _ -> Prepared(u, mapOf("X-Name" to "caf\u00e9")) }
        assertTrue(r.toString(), r is Reply.Ok)
        val raw = s.requests.single().raw
        val want = "X-Name: caf".toByteArray() + byteArrayOf(0xC3.toByte(), 0xA9.toByte())
        assertTrue(indexOf(raw, want) >= 0)
    }

    @Test fun aNonAsciiPathAndQueryAreSentPercentEncodedAsUtf8() {
        val s = server { TestServer.json() }
        val url = "http://ha.lan:${s.port}/caf\u00e9?q=\u00e9#frag"
        client(lanDns()).fetch(url, approve(url), plain)
        assertEquals("/caf%C3%A9?q=%C3%A9", s.requests.single().target)
    }

    @Test fun aHeaderThatCouldSplitTheRequestIsABadRequestNotACrashOrASend() {
        val s = server { TestServer.json() }; val dns = lanDns(); val conn = RoutedConnector()
        val url = "http://ha.lan:${s.port}/"
        for (bad in listOf(mapOf("X-A" to "a\r\nX-B: 1"), mapOf("X-A" to "a\nb"), mapOf("X-A\r\n" to "a"), mapOf("" to "a"), mapOf("X A" to "a"), mapOf("X:A" to "a"))) {
            val r = client(dns, conn).fetch(url, approve(url)) { u, _ -> Prepared(u, bad) }
            assertTrue(bad.toString() + r, r is Reply.BadRequest)
        }
        assertTrue(s.requests.isEmpty()); assertTrue(conn.asked.isEmpty())
        assertTrue(client(dns, conn).fetch(url, approve(url)) { _, _ -> null } is Reply.BadRequest)
    }

    @Test fun aHorizontalTabInAValueIsFine() {
        val s = server { TestServer.json() }
        val url = "http://ha.lan:${s.port}/"
        assertTrue(client(lanDns()).fetch(url, approve(url)) { u, _ -> Prepared(u, mapOf("X-A" to "a\tb")) } is Reply.Ok)
    }

    // ---- the answer ----

    @Test fun anAnswerOfExactlyTheCapIsReadAndOneByteMoreIsTooLarge() {
        val max = FetchClient.MAX_BODY
        val s = server { q -> TestServer.response(200, ByteArray(if (q.target == "/max") max else max + 1) { 'a'.code.toByte() }) }
        val a = "http://ha.lan:${s.port}/max"; val b = "http://ha.lan:${s.port}/over"
        val c = client(lanDns())
        val ok = c.fetch(a, approve(a), plain); assertTrue(ok.toString(), ok is Reply.Ok); assertEquals(max, (ok as Reply.Ok).body.size)
        assertTrue(c.fetch(b, approve(b), plain) is Reply.TooLarge)
    }

    @Test fun aLengthlessAnswerIsReadToTheEndAndCappedToo() {
        val max = FetchClient.MAX_BODY
        val s = server { q ->
            val body = ByteArray(if (q.target == "/max") max else max + 1) { 'b'.code.toByte() }
            "HTTP/1.1 200 OK\r\nConnection: close\r\n\r\n".toByteArray() + body
        }
        val a = "http://ha.lan:${s.port}/max"; val b = "http://ha.lan:${s.port}/over"
        val c = client(lanDns())
        assertEquals(max, (c.fetch(a, approve(a), plain) as Reply.Ok).body.size)
        assertTrue(c.fetch(b, approve(b), plain) is Reply.TooLarge)
    }

    @Test fun aChunkedAnswerIsDecodedAndTheCapAppliesToTheDecodedSize() {
        val max = FetchClient.MAX_BODY
        val s = server { q ->
            val head = "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\nConnection: close\r\n\r\n".toByteArray()
            when (q.target) {
                "/small" -> head + "5\r\nhello\r\n6;ext=1\r\n world\r\n0\r\nTrailer: x\r\n\r\n".toByteArray()
                "/big" -> head + "%x\r\n".format(max).toByteArray() + ByteArray(max) { 'c'.code.toByte() } + "\r\n1\r\nd\r\n0\r\n\r\n".toByteArray()
                else -> head + "zz\r\nhello\r\n".toByteArray()
            }
        }
        fun u(p: String) = "http://ha.lan:${s.port}$p"
        val c = client(lanDns())
        assertEquals("hello world", String((c.fetch(u("/small"), approve(u("/")), plain) as Reply.Ok).body))
        assertTrue(c.fetch(u("/big"), approve(u("/")), plain) is Reply.TooLarge)
        assertTrue(c.fetch(u("/bad"), approve(u("/")), plain) is Reply.Malformed)
    }

    @Test fun anAnswerThatIsNotHttpOrIsCompressedOrTruncatedIsMalformed() {
        val s = server { q ->
            when (q.target) {
                "/junk" -> "not http at all\r\n\r\n".toByteArray()
                "/short" -> "HTTP/1.1 200 OK\r\nContent-Length: 10\r\n\r\nabc".toByteArray()
                "/neg" -> TestServer.response(200, "", mapOf("Content-Length" to "-1"))
                else -> TestServer.response(200, "", mapOf("Content-Length" to "99999999999999999999"))
            }
        }
        val c = client(lanDns())
        for (p in listOf("/junk", "/short", "/neg", "/huge")) {
            val u = "http://ha.lan:${s.port}$p"
            val r = c.fetch(u, approve(u), plain)
            assertTrue("$p $r", r is Reply.Malformed || r is Reply.TooLarge)
        }
        assertTrue(c.fetch("http://ha.lan:${s.port}/short", approve("http://ha.lan:${s.port}"), plain) is Reply.Malformed)
    }

    @Test fun anEncodingTheClientWontDecodeIsEncodedAndEveryOtherBreakIsMalformed() {
        val s = server { q ->
            when (q.target) {
                "/gzip" -> TestServer.response(200, "xx", mapOf("Content-Encoding" to "gzip"))
                "/br" -> TestServer.response(200, "xx", mapOf("Content-Encoding" to "br"))
                "/te-gzip" -> TestServer.response(200, "xx", mapOf("Transfer-Encoding" to "gzip"))
                "/identity" -> TestServer.json()
                "/junk" -> "not http at all\r\n\r\n".toByteArray()
                "/status" -> "HTTP/9 200\r\n\r\n".toByteArray()
                "/short" -> "HTTP/1.1 200 OK\r\nContent-Length: 10\r\n\r\nabc".toByteArray()
                "/neg" -> TestServer.response(200, "", mapOf("Content-Length" to "-1"))
                "/nan" -> TestServer.response(200, "", mapOf("Content-Length" to "abc"))
                "/chunk" -> "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\nzz\r\nhello\r\n".toByteArray()
                "/chunk-cut" -> "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n5\r\nhel".toByteArray()
                else -> "HTTP/1.1 200 OK\r\nX-Big: ${"a".repeat(70_000)}\r\n\r\n".toByteArray()      // a header line over the cap
            }
        }
        val c = client(lanDns())
        fun reply(p: String): Reply { val u = "http://ha.lan:${s.port}$p"; return c.fetch(u, approve(u), plain) }
        for (p in listOf("/gzip", "/br", "/te-gzip")) assertTrue("$p ${reply(p)}", reply(p) is Reply.Encoded)
        assertTrue(reply("/identity") is Reply.Ok)
        for (p in listOf("/junk", "/status", "/short", "/neg", "/nan", "/chunk", "/chunk-cut", "/bighead")) assertTrue("$p ${reply(p)}", reply(p) is Reply.Malformed)
    }

    // ---- the lookup is inside the deadline and the cancel ----

    @Test(timeout = 30_000) fun aLookupLongerThanTheBudgetIsTimedOutAtTheBudgetAndNeverConnects() {
        // The resolver stands for a 1500 ms lookup: it is still going (never released) when the 500 ms budget is gone. Fake clock: each reading is 50 ms later.
        val t = AtomicLong(0); val release = java.util.concurrent.CountDownLatch(1); val conn = RoutedConnector()
        val dns = Dns { release.await(); listOf(FakeDns.addr("192.168.1.5")) }
        val u = "http://ha.lan:80/x"
        val r = client(dns, conn, timeoutMs = 500, clock = { t.getAndAdd(50_000_000L) }).fetch(u, approve(u), plain)
        try {
            assertEquals(Reply.TimedOut(o(u)), r)
            val elapsedMs = t.get() / 1_000_000
            assertTrue("timed out at about the budget, not later: $elapsedMs ms", elapsedMs in 500..700)
            assertEquals(1, release.count); assertTrue(conn.asked.isEmpty())
        } finally { release.countDown() }
    }

    @Test fun aLookupInsideTheBudgetWorksAndAFailedLookupIsUnreachable() {
        val s = server { TestServer.json() }
        val t = AtomicLong(0)
        val dns = FakeDns().apply { set("ha.lan", "192.168.1.5") }
        val u = "http://ha.lan:${s.port}/x"
        assertTrue(client(dns, timeoutMs = 500, clock = { t.get() }).fetch(u, approve(u), plain) is Reply.Ok)
        val boom = Dns { throw java.net.UnknownHostException("x") }
        assertEquals(Reply.Unreachable(o(u)), client(boom, timeoutMs = 500, clock = { t.get() }).fetch(u, approve(u), plain))
    }

    @Test(timeout = 30_000) fun cancelReturnsPromptlyWithoutWaitingForTheLookup() {
        val t = AtomicLong(0); val release = java.util.concurrent.CountDownLatch(1); val started = java.util.concurrent.CountDownLatch(1)
        val dns = Dns { started.countDown(); release.await(); listOf(FakeDns.addr("192.168.1.5")) }
        val c = client(dns, timeoutMs = 500, clock = { t.get() })
        val u = "http://ha.lan:80/x"
        var result: Reply? = null
        val th = Thread { result = c.fetch(u, approve(u), plain) }.apply { isDaemon = true; start() }
        try {
            assertTrue(started.await(10, java.util.concurrent.TimeUnit.SECONDS))
            t.set(200_000_000L)                      // 200 ms into a 500 ms budget: the deadline has not passed
            c.cancel()
            th.join(10_000)
            assertFalse("the fetch is still waiting for the lookup", th.isAlive)
            assertEquals(Reply.Cancelled, result); assertEquals(1, release.count)
        } finally { release.countDown() }
    }

    @Test(timeout = 30_000) fun theTlsHandshakeIsInsideTheDeadlineEvenWhenTheServerDripsBytes() {
        // A server that starts a TLS record and then sends one byte at a time never lets a per-read timeout fire; the overall
        // deadline still ends the fetch (the clock is a constant, so the budget is the 500 ms the watchdog is armed with).
        val srv = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
        val stop = java.util.concurrent.atomic.AtomicBoolean(false)
        val th = Thread {
            try {
                srv.accept().use { s ->
                    s.getOutputStream().apply { write(byteArrayOf(0x16, 0x03, 0x03, 0x3f, 0x00)); flush() }
                    while (!stop.get()) { s.getOutputStream().write(1); s.getOutputStream().flush(); Thread.sleep(100) }
                }
            } catch (_: Exception) {}
        }.apply { isDaemon = true; start() }
        try {
            val dns = FakeDns().apply { set("ha.example.com", "10.0.0.7") }
            val u = "https://ha.example.com:${srv.localPort}/"
            val r = client(dns, RoutedConnector(), ssl = TestTls.client().socketFactory, timeoutMs = 500).fetch(u, approve(u), plain)
            assertEquals(Reply.TimedOut(o(u)), r)
        } finally { stop.set(true); srv.close() }
    }

    @Test fun aHostThatLooksNumericButIsNotAValidIpv4IsNeverPreCheckedAndTheConnectedAddressGuardsIt() {
        val dns = FakeDns().apply { set("999.1.1.1", "8.8.8.8"); set("127.1", "93.184.216.34"); set("0x7f.0.0.1", "169.254.169.254"); set("010.0.0.1", "8.8.4.4") }
        val conn = RoutedConnector()
        val want = mapOf("999.1.1.1" to Reason.ResolvedPublic, "127.1" to Reason.ResolvedPublic, "0x7f.0.0.1" to Reason.Metadata, "010.0.0.1" to Reason.ResolvedPublic)
        for ((h, reason) in want) {
            val u = "http://$h:8123/"
            assertEquals(h, Reply.Refused(reason, o(u), false), client(dns, conn).fetch(u, approve(u), plain))
            assertTrue("the resolver was asked about $h", h in dns.calls)
        }
        assertTrue(conn.asked.isEmpty())
        // And the peer that is actually connected is checked, whatever the name looked like.
        val u = "http://127.1:8123/"; dns.set("127.1", "192.168.1.5")
        assertEquals(Reply.Refused(Reason.ResolvedPublic, o(u), false), client(dns, { _, _, _ -> peer("8.8.8.8") }).fetch(u, approve(u), plain))
    }

    @Test fun aNon2xxAnswerIsAStatusAndRemembersWhetherASecretWasAttached() {
        val s = server { q -> TestServer.response(if (q.target == "/a") 404 else 401, "no", reason = "No") }
        val a = "http://ha.lan:${s.port}/a"; val b = "http://ha.lan:${s.port}/b"
        val c = client(lanDns())
        assertEquals(Reply.Status(404, false), c.fetch(a, approve(a), plain))
        assertEquals(Reply.Status(401, true), c.fetch(b, approve(b)) { u, _ -> Prepared(u, mapOf("Authorization" to "Bearer x"), true) })
    }

    @Test fun anInterimContinueAnswerIsSkipped() {
        val s = server { "HTTP/1.1 100 Continue\r\n\r\n".toByteArray() + TestServer.json("{}") }
        val u = "http://ha.lan:${s.port}/"
        assertEquals("{}", String((client(lanDns()).fetch(u, approve(u), plain) as Reply.Ok).body))
    }

    // ---- time, cancel, inert ----

    @Test fun theWholeFetchHasADeadlineOnAnInjectedClock() {
        val s = server { TestServer.json() }; val conn = RoutedConnector()
        val u = "http://ha.lan:${s.port}/"
        // Every reading of the clock is 6 s later: the deadline (10 s) is gone before the first byte is read.
        val t = AtomicLong(0)
        val r = client(lanDns(), conn, clock = { t.addAndGet(6_000_000_000L) }).fetch(u, approve(u), plain)
        assertTrue(r.toString(), r is Reply.TimedOut)
        // Already past the deadline before connecting: nothing is connected.
        val t2 = AtomicLong(0); val conn2 = RoutedConnector()
        val r2 = client(lanDns(), conn2, clock = { t2.addAndGet(11_000_000_000L) }).fetch(u, approve(u), plain)
        assertTrue(r2.toString(), r2 is Reply.TimedOut); assertTrue(conn2.asked.isEmpty())
    }

    @Test fun cancelStopsAFetchInFlightAndLaterFetchesStillWork() {
        val s = server { q -> if (q.target == "/hang") null else TestServer.json() }
        val c = client(lanDns())
        val hang = "http://ha.lan:${s.port}/hang"
        var result: Reply? = null
        val t = Thread { result = c.fetch(hang, approve(hang), plain) }.apply { isDaemon = true; start() }
        val until = System.nanoTime() + 20_000_000_000L
        while (s.requests.isEmpty() && System.nanoTime() < until) Thread.sleep(2)
        assertEquals(1, s.requests.size)
        c.cancel(); t.join(10_000)
        assertFalse(t.isAlive); assertEquals(Reply.Cancelled, result)
        val ok = "http://ha.lan:${s.port}/ok"
        assertTrue(c.fetch(ok, approve(ok), plain) is Reply.Ok)
    }

    @Test fun cancellingOneElementsClientLeavesAnotherAlone() {
        val reg = FetchClients { client(lanDns()) }
        assertSame(reg.forElement("a"), reg.forElement("a")); assertNotSame(reg.forElement("a"), reg.forElement("b"))
        val s = server { q -> if (q.target == "/hang") null else TestServer.json() }
        val hang = "http://ha.lan:${s.port}/hang"
        var result: Reply? = null
        val t = Thread { result = reg.forElement("a").fetch(hang, approve(hang), plain) }.apply { isDaemon = true; start() }
        val until = System.nanoTime() + 20_000_000_000L
        while (s.requests.isEmpty() && System.nanoTime() < until) Thread.sleep(2)
        reg.cancel("b"); Thread.sleep(20); assertTrue(t.isAlive)
        reg.cancelAll(); t.join(10_000); assertEquals(Reply.Cancelled, result)
        reg.drop("a"); assertNotSame(reg.forElement("a"), reg.forElement("b"))
    }

    @Test fun belowLevelSevenNothingIsResolvedConnectedOrSent() {
        val s = server { TestServer.json() }; val dns = lanDns(); val conn = RoutedConnector()
        val u = "http://ha.lan:${s.port}/"
        for (level in listOf(0, 5, 6)) assertEquals(Reply.Inert, client(dns, conn, level).fetch(u, approve(u), plain))
        assertTrue(dns.calls.isEmpty()); assertTrue(conn.asked.isEmpty()); assertTrue(s.requests.isEmpty())
        // The default level is the shipped FEATURE_LEVEL (7, since #370): the fetch runs.
        assertTrue(FetchClient(dns = dns, connector = conn).fetch(u, approve(u), plain) is Reply.Ok)
    }

    @Test fun aRequestToAnUnapprovedOriginNeverLeavesThePhone() {
        val s = server { TestServer.json() }; val dns = lanDns(); val conn = RoutedConnector()
        val u = "http://ha.lan:${s.port}/"
        val r = client(dns, conn).fetch(u, approve("http://nas.lan:${s.port}"), plain)
        assertEquals(Reply.Refused(Reason.UnapprovedHop, o(u), false), r)
        assertTrue(dns.calls.isEmpty()); assertTrue(conn.asked.isEmpty()); assertTrue(s.requests.isEmpty())
        assertTrue(client(dns, conn).fetch(u, emptySet(), plain) is Reply.Refused)
        assertTrue(client(dns, conn).fetch("not a url", approve(u), plain) is Reply.BadRequest)
        assertTrue(client(dns, conn).fetch("ftp://ha.lan/x", approve(u), plain) is Reply.BadRequest)
        assertTrue(dns.calls.isEmpty())
    }

    // ---- http: LAN only, checked on the resolved and connected address ----

    @Test fun httpConnectsToEveryLanAddressClassAndAskedForTheResolvedAddress() {
        val s = server { TestServer.json() }
        val dns = FakeDns().apply {
            set("a.lan", "10.1.2.3"); set("b.lan", "172.20.0.1"); set("c.lan", "192.168.0.7"); set("d.lan", "169.254.9.9"); set("e.lan", "127.0.0.1")
            set("f.lan", "100.64.0.5"); set("g.lan", "fe80::1"); set("h.lan", "fd12::1"); set("i.lan", "::1"); set("j.lan", "::ffff:192.168.1.5"); set("k.lan", "64:ff9b::c0a8:105")
        }
        for (n in "abcdefghijk") {
            val conn = RoutedConnector(); val u = "http://$n.lan:${s.port}/"
            val r = client(dns, conn).fetch(u, approve(u), plain)
            assertTrue("$n $r", r is Reply.Ok)
            assertEquals(dns.resolve("$n.lan").single(), conn.asked.single())
        }
    }

    @Test fun httpToALiteralLanAddressNeedsNoDns() {
        val s = server { TestServer.json() }; val dns = FakeDns(); val conn = RoutedConnector()
        for (lit in listOf("192.168.1.5", "10.0.0.2", "[fe80::1]", "127.0.0.1", "100.64.0.5", "[::ffff:192.168.1.5]", "[64:ff9b::c0a8:105]")) {
            val u = "http://$lit:${s.port}/"
            val r = client(dns, conn).fetch(u, approve(u), plain)
            assertTrue("$lit $r", r is Reply.Ok)
        }
        assertEquals(7, conn.asked.size)
        assertTrue("a literal is never sent to the resolver", dns.calls.isEmpty())
    }

    @Test fun httpToAPublicLiteralIsRefusedBeforeAnythingIsResolvedOrConnected() {
        val dns = FakeDns(); val conn = RoutedConnector()
        for (lit in listOf("93.184.216.34", "8.8.8.8", "[2001:4860:4860::8888]", "[::ffff:8.8.8.8]", "[64:ff9b::808:808]")) {
            val u = "http://$lit:80/x"
            val r = client(dns, conn).fetch(u, approve(u), plain)
            assertEquals(lit, Reply.Refused(Reason.PublicAddress, o(u), false), r)
        }
        assertTrue(dns.calls.isEmpty()); assertTrue(conn.asked.isEmpty())
    }

    @Test fun httpToANameThatResolvesPublicIsRefusedAndNeverConnected() {
        val s = server { TestServer.json() }
        val dns = FakeDns().apply { set("ha.lan", "93.184.216.34"); set("mixed.lan", "192.168.1.5", "8.8.8.8"); set("m.lan", "::ffff:8.8.8.8"); set("n.lan", "64:ff9b::808:808") }
        val conn = RoutedConnector()
        for (n in listOf("ha.lan", "mixed.lan", "m.lan", "n.lan")) {
            val u = "http://$n:${s.port}/"
            assertEquals(n, Reply.Refused(Reason.ResolvedPublic, o(u), false), client(dns, conn).fetch(u, approve(u), plain))
        }
        assertTrue(conn.asked.isEmpty()); assertTrue(s.requests.isEmpty())
    }

    @Test fun theConnectedPeerIsCheckedToo() {
        val dns = lanDns(); val u = "http://ha.lan:80/"
        val publicPeer = Connector { _, _, _ -> peer("8.8.8.8") }
        assertEquals(Reply.Refused(Reason.ResolvedPublic, o(u), false), client(dns, publicPeer).fetch(u, approve(u), plain))
        val metaPeer = Connector { _, _, _ -> peer("169.254.169.254") }
        assertEquals(Reply.Refused(Reason.Metadata, o(u), false), client(dns, metaPeer).fetch(u, approve(u), plain))
        val https = "https://ha.example.com:443/"; dns.set("ha.example.com", "10.0.0.7")
        assertEquals(Reply.Refused(Reason.Metadata, o(https), false), client(dns, metaPeer).fetch(https, approve(https), plain))
    }

    private fun peer(ip: String): Socket = object : Socket() { override fun getInetAddress(): InetAddress = FakeDns.addr(ip) }

    @Test fun theMetadataAddressesAreRefusedOnBothSchemesInEveryForm() {
        val dns = FakeDns().apply {
            set("m1.lan", "169.254.169.254"); set("m2.lan", "fd00:ec2::254"); set("m3.lan", "::ffff:169.254.169.254"); set("m4.lan", "64:ff9b::a9fe:a9fe"); set("m5.lan", "192.168.1.5", "169.254.169.254")
        }
        val conn = RoutedConnector()
        for (scheme in listOf("http", "https")) {
            for (n in listOf("m1.lan", "m2.lan", "m3.lan", "m4.lan", "m5.lan")) {
                val u = "$scheme://$n:8123/"
                assertEquals("$scheme $n", Reply.Refused(Reason.Metadata, o(u), false), client(dns, conn).fetch(u, approve(u), plain))
            }
            for (lit in listOf("169.254.169.254", "[fd00:ec2::254]", "[::ffff:169.254.169.254]", "[64:ff9b::a9fe:a9fe]")) {
                val u = "$scheme://$lit:8123/"
                assertEquals("$scheme $lit", Reply.Refused(Reason.Metadata, o(u), false), client(dns, conn).fetch(u, approve(u), plain))
            }
        }
        assertTrue(conn.asked.isEmpty())
    }

    @Test fun anUnresolvableOrUnconnectableHostIsUnreachable() {
        val u = "http://gone.lan:8123/"
        assertEquals(Reply.Unreachable(o(u)), client(FakeDns()).fetch(u, approve(u), plain))
        val dns = lanDns(); val v = "http://ha.lan:8123/"
        val refuse = Connector { _, _, _ -> throw IOException("refused") }
        assertEquals(Reply.Unreachable(o(v)), client(dns, refuse).fetch(v, approve(v), plain))
        assertEquals(Reply.Unreachable(o(v)), client(Dns { emptyList() }, refuse).fetch(v, approve(v), plain))
    }

    @Test fun aSecondAddressIsTriedWhenTheFirstWontConnect() {
        val s = server { TestServer.json() }
        val dns = FakeDns().apply { set("ha.lan", "192.168.1.5", "192.168.1.6") }
        val asked = mutableListOf<InetAddress>()
        val conn = Connector { a, p, t -> asked += a; if (asked.size == 1) throw IOException("down") else RoutedConnector().connect(a, s.port, t) }
        val u = "http://ha.lan:${s.port}/"
        assertTrue(client(dns, conn).fetch(u, approve(u), plain) is Reply.Ok); assertEquals(2, asked.size)
    }

    // ---- https: any address, but a certificate that must verify ----

    private fun tlsFor(host: String, ips: Array<String>, ks: java.io.File = TestTls.good, trust: java.io.File = TestTls.good): Triple<TestServer, FakeDns, FetchClient> {
        val s = server(tls = true) { TestServer.json() }
        val dns = FakeDns().apply { set(host, *ips) }
        return Triple(s, dns, client(dns, RoutedConnector(), ssl = TestTls.client(trust).socketFactory))
    }

    @Test fun httpsProceedsWhateverPrivateOrPublicAddressTheNameResolvesTo() {
        for (ip in listOf("10.0.0.7", "100.64.0.5", "192.168.1.9", "172.16.5.5", "fd12::1", "93.184.216.34", "8.8.8.8")) {
            val (s, _, c) = tlsFor("ha.example.com", arrayOf(ip))
            val u = "https://ha.example.com:${s.port}/api"
            val r = c.fetch(u, approve(u), plain)
            assertTrue("$ip $r", r is Reply.Ok)
            assertEquals("ha.example.com:${s.port}", s.requests.single().header("host"))
        }
    }

    /** A TLS socket whose handshake does what [handshake] says; it never touches the network. [under] is the connected socket the client wraps (and the watchdog closes). */
    private class StubSsl(private val under: Socket, private val handshake: (Socket) -> Unit) : javax.net.ssl.SSLSocket() {
        override fun startHandshake() = handshake(under)
        override fun getSupportedCipherSuites() = emptyArray<String>()
        override fun getEnabledCipherSuites() = emptyArray<String>()
        override fun setEnabledCipherSuites(s: Array<out String>?) {}
        override fun getSupportedProtocols() = emptyArray<String>()
        override fun getEnabledProtocols() = emptyArray<String>()
        override fun setEnabledProtocols(p: Array<out String>?) {}
        override fun getSession(): javax.net.ssl.SSLSession? = null
        override fun addHandshakeCompletedListener(l: javax.net.ssl.HandshakeCompletedListener?) {}
        override fun removeHandshakeCompletedListener(l: javax.net.ssl.HandshakeCompletedListener?) {}
        override fun setUseClientMode(m: Boolean) {}
        override fun getUseClientMode() = true
        override fun setNeedClientAuth(n: Boolean) {}
        override fun getNeedClientAuth() = false
        override fun setWantClientAuth(w: Boolean) {}
        override fun getWantClientAuth() = false
        override fun setEnableSessionCreation(f: Boolean) {}
        override fun getEnableSessionCreation() = true
        override fun close() { runCatching { under.close() } }
    }

    private fun stubFactory(handshake: (Socket) -> Unit) = object : javax.net.ssl.SSLSocketFactory() {
        override fun getDefaultCipherSuites() = emptyArray<String>()
        override fun getSupportedCipherSuites() = emptyArray<String>()
        override fun createSocket(s: Socket, host: String?, port: Int, autoClose: Boolean): Socket = StubSsl(s, handshake)
        override fun createSocket(host: String?, port: Int): Socket = throw UnsupportedOperationException()
        override fun createSocket(host: String?, port: Int, a: InetAddress?, p: Int): Socket = throw UnsupportedOperationException()
        override fun createSocket(a: InetAddress?, port: Int): Socket = throw UnsupportedOperationException()
        override fun createSocket(a: InetAddress?, port: Int, l: InetAddress?, p: Int): Socket = throw UnsupportedOperationException()
    }

    @Test(timeout = 30_000) fun anSslExceptionAfterTheWatchdogClosedTheSocketIsTimedOutAndOneBeforeItIsTlsFailed() {
        val srv = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
        val held = java.util.concurrent.CopyOnWriteArrayList<Socket>()
        val th = Thread { try { while (true) held += srv.accept() } catch (_: Exception) {} }.apply { isDaemon = true; start() }
        try {
            val dns = FakeDns().apply { set("ha.example.com", "10.0.0.7") }
            val u = "https://ha.example.com:${srv.localPort}/"
            // The handshake hangs until the watchdog closes the socket at the 300 ms budget; the SSLException that closing causes is the deadline, not a TLS fault.
            val hang = stubFactory { s -> while (!s.isClosed) Thread.sleep(5); throw javax.net.ssl.SSLException("Socket closed") }
            assertEquals(Reply.TimedOut(o(u)), client(dns, RoutedConnector(), ssl = hang, timeoutMs = 300).fetch(u, approve(u), plain))
            // The same exception with the watchdog not fired (the handshake itself failed at once) is a TLS failure.
            val bad = stubFactory { throw javax.net.ssl.SSLHandshakeException("no trust") }
            assertEquals(Reply.TlsFailed(o(u)), client(dns, RoutedConnector(), ssl = bad, timeoutMs = 10_000).fetch(u, approve(u), plain))
        } finally { srv.close(); held.forEach { runCatching { it.close() } } }
    }

    @Test fun anUntrustedOrWrongNameCertificateIsATlsFailureAndNothingIsSent() {
        // The client trusts a different certificate than the server presents (a self-signed origin, until RW-11).
        val (s, _, c) = tlsFor("ha.example.com", arrayOf("10.0.0.7"), ks = TestTls.good, trust = TestTls.other)
        val u = "https://ha.example.com:${s.port}/"
        assertEquals(Reply.TlsFailed(o(u)), c.fetch(u, approve(u), plain)); assertTrue(s.requests.isEmpty())
        // The system trust store does not know the throw-away certificate either.
        val s2 = server(tls = true) { TestServer.json() }; val dns = FakeDns().apply { set("ha.example.com", "10.0.0.7") }
        val u2 = "https://ha.example.com:${s2.port}/"
        assertEquals(Reply.TlsFailed(o(u2)), client(dns, RoutedConnector()).fetch(u2, approve(u2), plain)); assertTrue(s2.requests.isEmpty())
        // A trusted certificate for another name is refused too.
        val s3 = server(tls = true) { TestServer.json() }; val dns3 = FakeDns().apply { set("other.example.com", "10.0.0.7") }
        val u3 = "https://other.example.com:${s3.port}/"
        assertEquals(Reply.TlsFailed(o(u3)), client(dns3, RoutedConnector(), ssl = TestTls.client().socketFactory).fetch(u3, approve(u3), plain)); assertTrue(s3.requests.isEmpty())
    }

    // ---- DNS is looked at again for every request and hop ----

    @Test fun aNameThatChangesItsAnswerIsCheckedAgainOnEveryRequest() {
        val s = server { TestServer.json() }
        val dns = FakeDns().apply { sequence("ha.lan", listOf("192.168.1.5"), listOf("93.184.216.34")) }
        val c = client(dns); val u = "http://ha.lan:${s.port}/"
        assertTrue(c.fetch(u, approve(u), plain) is Reply.Ok)
        assertEquals(Reply.Refused(Reason.ResolvedPublic, o(u), false), c.fetch(u, approve(u), plain))
        assertEquals(1, s.requests.size)
    }

    @Test fun aSameOriginRedirectThatNowResolvesPublicIsRefusedAsAHop() {
        val s = server { q -> if (q.target == "/a") TestServer.redirect("/b") else TestServer.json() }
        val dns = FakeDns().apply { sequence("ha.lan", listOf("192.168.1.5"), listOf("93.184.216.34")) }
        val u = "http://ha.lan:${s.port}/a"
        assertEquals(Reply.Refused(Reason.ResolvedPublic, o(u), true), client(dns).fetch(u, approve(u), plain))
        assertEquals(1, s.requests.size)
    }

    // ---- redirects ----

    @Test fun threeRedirectsAreFollowedAndAFourthIsRefused() {
        val s = server { q ->
            val n = q.target.removePrefix("/").toInt()
            if (n < 3) TestServer.redirect("/${n + 1}") else TestServer.json("[3]")
        }
        val u = "http://ha.lan:${s.port}/0"
        assertEquals("[3]", String((client(lanDns()).fetch(u, approve(u), plain) as Reply.Ok).body))
        assertEquals(listOf("/0", "/1", "/2", "/3"), s.requests.map { it.target })
        val s2 = server { q -> TestServer.redirect("/${q.target.removePrefix("/").toInt() + 1}") }
        val v = "http://ha.lan:${s2.port}/0"
        val r = client(lanDns()).fetch(v, approve(v), plain)
        assertEquals(Reply.Refused(Reason.TooManyRedirects, o(v), true), r)
        assertEquals(4, s2.requests.size)
    }

    @Test fun aRedirectLoopIsStopped() {
        val s = server { q -> TestServer.redirect(if (q.target == "/a") "/b" else "/a") }
        val u = "http://ha.lan:${s.port}/a"
        val r = client(lanDns()).fetch(u, approve(u), plain)
        assertTrue(r.toString(), r is Reply.Refused && r.reason == Reason.TooManyRedirects)
        assertEquals(2, s.requests.size)
    }

    @Test fun aRedirectFromHttpsToHttpIsAlwaysRefusedAndTheTargetIsNeverContacted() {
        val plainServer = server { TestServer.json() }
        val tls = server(tls = true) { TestServer.redirect("http://ha.lan:${plainServer.port}/x") }
        val dns = lanDns().apply { set("ha.example.com", "10.0.0.7") }
        val u = "https://ha.example.com:${tls.port}/a"
        val target = "http://ha.lan:${plainServer.port}/x"
        val r = client(dns, RoutedConnector(), ssl = TestTls.client().socketFactory).fetch(u, approve(u, target), plain)
        assertEquals(Reply.Refused(Reason.HttpsToHttp, o(target), true), r)
        assertTrue(plainServer.requests.isEmpty())
    }

    @Test fun aRedirectFromHttpToHttpsIsFollowed() {
        val tls = server(tls = true) { TestServer.json("[1]") }
        val first = server { TestServer.redirect("https://ha.example.com:${tls.port}/x") }
        val dns = lanDns().apply { set("ha.example.com", "10.0.0.7") }
        val conn = RoutedConnector { _, p -> if (p == tls.port) tls.port else first.port }
        val u = "http://ha.lan:${first.port}/a"
        val r = client(dns, conn, ssl = TestTls.client().socketFactory).fetch(u, approve(u, "https://ha.example.com:${tls.port}"), plain)
        assertTrue(r.toString(), r is Reply.Ok)
    }

    @Test fun aRedirectToALiteralPublicAddressIsRefusedWithoutConnecting() {
        val s = server { TestServer.redirect("http://93.184.216.34/x") }
        val conn = RoutedConnector(); val u = "http://ha.lan:${s.port}/a"
        val r = client(lanDns(), conn).fetch(u, approve(u, "http://93.184.216.34"), plain)       // the card lists that origin
        assertEquals(Reply.Refused(Reason.PublicAddress, "http://93.184.216.34:80", true), r)
        assertEquals(1, conn.asked.size)
    }

    @Test fun aRedirectToAnUnlistedLiteralPublicAddressFailsAsUnapprovedFirst() {
        // #399: a hop to an origin not in `origins` fails earlier as unapproved; the public-address sentence is for an origin the card lists.
        val s = server { TestServer.redirect("http://203.0.113.5/x") }
        val conn = RoutedConnector(); val u = "http://ha.lan:${s.port}/a"
        val r = client(lanDns(), conn).fetch(u, approve(u), plain)
        assertEquals(Reply.Refused(Reason.UnapprovedHop, "http://203.0.113.5:80", true), r)
        assertEquals(1, conn.asked.size)
    }

    @Test fun aRedirectToANameThatResolvesPublicIsRefusedWithoutConnecting() {
        val s = server { TestServer.redirect("http://example.com:${80}/x") }
        val dns = lanDns().apply { set("example.com", "93.184.216.34") }
        val conn = RoutedConnector(); val u = "http://ha.lan:${s.port}/a"
        val r = client(dns, conn).fetch(u, approve(u, "http://example.com"), plain)
        assertEquals(Reply.Refused(Reason.ResolvedPublic, "http://example.com:80", true), r)
        assertEquals(1, conn.asked.size)
    }

    @Test fun aRedirectToAnUnapprovedOriginIsRefusedAndNeverContacted() {
        val b = server { TestServer.json() }
        val a = server { TestServer.redirect("http://nas.lan:${b.port}/x") }
        val conn = RoutedConnector(); val u = "http://ha.lan:${a.port}/a"
        val r = client(lanDns(), conn).fetch(u, approve(u), plain)
        assertEquals(Reply.Refused(Reason.UnapprovedHop, o("http://nas.lan:${b.port}"), true), r)
        assertTrue(b.requests.isEmpty()); assertEquals(1, conn.asked.size)
    }

    @Test fun aSecretIsOnlyAttachedOnASameOriginHopAndRefererIsNeverSent() {
        val b = server { TestServer.json() }
        val a = server { q -> when (q.target) { "/a" -> TestServer.redirect("/same"); "/same" -> TestServer.redirect("http://nas.lan:${b.port}/other"); else -> TestServer.json() } }
        val u = "http://ha.lan:${a.port}/a"; val other = "http://nas.lan:${b.port}"
        val conn = RoutedConnector { _, p -> p }
        val flags = mutableListOf<Pair<String, Boolean>>()
        val r = client(lanDns(), conn).fetch(u, approve(u, other)) { url, same ->
            flags += URI(url).path to same
            Prepared(url, if (same) mapOf("Authorization" to "Bearer s3cret") else emptyMap(), same)
        }
        assertTrue(r.toString(), r is Reply.Ok); assertFalse((r as Reply.Ok).finalCarriedSecret)
        assertEquals(listOf("/a" to true, "/same" to true, "/other" to false), flags)
        assertEquals("Bearer s3cret", a.requests[0].header("authorization")); assertEquals("Bearer s3cret", a.requests[1].header("authorization"))
        assertNull(b.requests.single().header("authorization"))
        for (q in a.requests + b.requests) assertNull(q.header("referer"))
    }

    @Test fun aRedirectWithoutAUsableLocationIsRefused() {
        val s = server { q -> when (q.target) { "/none" -> TestServer.response(302, "", reason = "Found"); "/ftp" -> TestServer.redirect("ftp://ha.lan/x"); else -> TestServer.redirect("http://[bad/x") } }
        for (p in listOf("/none", "/ftp", "/bad")) {
            val u = "http://ha.lan:${s.port}$p"
            val r = client(lanDns()).fetch(u, approve(u), plain)
            assertTrue("$p $r", r is Reply.Refused && r.reason == Reason.BadRedirect)
        }
    }

    @Test fun aRelativeAndAFragmentRedirectResolveAgainstTheRequest() {
        assertEquals("http://ha.lan:80/x/y", FetchClient.resolveLocation("http://ha.lan:80/x/a", "y"))
        assertEquals("http://ha.lan:80/y", FetchClient.resolveLocation("http://ha.lan:80/x/a", "/y"))
        assertEquals("https://other.lan/y", FetchClient.resolveLocation("http://ha.lan:80/x/a", "https://other.lan/y"))
        assertEquals("http://ha.lan:80/x/caf%C3%A9", FetchClient.resolveLocation("http://ha.lan:80/x/a", "caf\u00e9"))
    }

    // ---- proxies ----

    @Test fun theSystemProxyIsNeverConsultedAndAnUnreachablePortIsUnreachable() {
        val asked = AtomicInteger(0)
        val old = ProxySelector.getDefault()
        ProxySelector.setDefault(object : ProxySelector() {
            override fun select(uri: URI?): List<Proxy> { asked.incrementAndGet(); return listOf(Proxy(Proxy.Type.HTTP, java.net.InetSocketAddress("127.0.0.1", 9))) }
            override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: IOException?) { asked.incrementAndGet() }
        })
        try {
            val s = server { TestServer.json() }
            val u = "http://127.0.0.1:${s.port}/"
            // The default connector, the default (system) DNS path for a literal, no seam involved.
            assertTrue(FetchClient(7).fetch(u, approve(u), plain) is Reply.Ok)
            val closed = ServerSocket(0).use { it.localPort }
            val v = "http://127.0.0.1:$closed/"
            assertEquals(Reply.Unreachable(o(v)), FetchClient(7).fetch(v, approve(v), plain))
            assertEquals(0, asked.get())
        } finally { ProxySelector.setDefault(old) }
    }

    @Test fun theDefaultConnectorOpensAProxyFreeSocket() {
        val s = server { TestServer.json() }
        DirectConnector.connect(InetAddress.getByName("127.0.0.1"), s.port, 1000).use { assertTrue(it.isConnected) }
    }

    private fun indexOf(hay: ByteArray, needle: ByteArray): Int {
        outer@ for (i in 0..hay.size - needle.size) { for (j in needle.indices) if (hay[i + j] != needle[j]) continue@outer; return i }
        return -1
    }
}

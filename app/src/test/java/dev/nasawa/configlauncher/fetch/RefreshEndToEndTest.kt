package dev.nasawa.configlauncher.fetch

import dev.nasawa.configlauncher.config.Origins
import dev.nasawa.configlauncher.fetch.RefreshScheduler.Gates
import dev.nasawa.configlauncher.fetch.RefreshScheduler.Reload
import dev.nasawa.configlauncher.fetch.SourceFetcher.SourceRequest
import dev.nasawa.configlauncher.secrets.SecretStore
import dev.nasawa.configlauncher.secrets.TestCipher
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** #369 RW-9 with the real [SourceFetcher] against a local [TestServer] (a LAN-style name routed to it) and a fake clock. */
class RefreshEndToEndTest {
    @get:Rule val tmp = TemporaryFolder()
    private val servers = mutableListOf<TestServer>()
    @After fun close() { servers.forEach { it.close() } }

    private val dns = FakeDns().apply { set("ha.lan", "192.168.1.5") }
    private val fetcher by lazy {
        SourceFetcher(FetchClients { FetchClient(7, dns, RoutedConnector()) }, SecretStore(File(tmp.root, "s"), TestCipher()), HttpSecretAcks(File(tmp.root, "c")), null, 7)
    }

    @Test fun aManualRefreshReachesTheServerAtOnceAndTheAnswerIsPublishedWithoutTheClockMoving() {
        var body = """{"n":1}"""
        val s = TestServer(null) { TestServer.json(body) }.also { servers += it }
        val url = "http://ha.lan:${s.port}/x"
        var now = 5_000_000L; val timers = mutableListOf<Pair<Long, Runnable>>()
        val done = java.util.concurrent.LinkedBlockingQueue<Unit>()
        val sched = RefreshScheduler(
            { req, cb -> Thread { cb(fetcher.fetch(req)); done.add(Unit) }.start() },
            { d, t -> timers += (now + d) to t; {} }, { now }, featureLevel = 7,
        )
        val o = Origins.ofUrl(url)!!
        sched.setSources(listOf(RefreshScheduler.Source("usage", "home", 15 * 60_000L, "elements[0].data.sources[0]", SourceRequest(0, "w1", "agent", 0, url, emptyMap(), emptyList(), setOf(o)))))
        sched.setGates(Gates(started = true, screenOn = true, keyguardUp = false, online = true, page = "home"))
        assertNotNull(done.poll(10, TimeUnit.SECONDS))
        assertEquals(1, s.requests.size)
        assertEquals("""{"n":1}""", (sched.snapshots.value.getValue("w1").getValue("usage") as JsonObject).toString())

        body = """{"n":2}"""; now += 11_000     // past the 5 s gap and the 10 s manual window; the clock is fake and never moves again
        assertEquals(Reload.Started(1), sched.reload("w1"))
        assertNotNull(done.poll(10, TimeUnit.SECONDS))
        assertEquals(2, s.requests.size)
        assertEquals("""{"n":2}""", sched.snapshots.value.getValue("w1").getValue("usage").toString())
        assertEquals(Reload.Ignored, sched.reload("w1"))
        assertTrue(sched.warnings.value.isEmpty())
    }
}

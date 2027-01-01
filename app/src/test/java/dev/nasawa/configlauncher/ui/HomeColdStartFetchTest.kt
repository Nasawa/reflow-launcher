package dev.nasawa.configlauncher.ui

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.ConfigLauncherApp
import dev.nasawa.configlauncher.MainActivity
import dev.nasawa.configlauncher.fetch.CertFingerprint
import dev.nasawa.configlauncher.fetch.TestServer
import dev.nasawa.configlauncher.fetch.TestTls
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/**
 * Cold start card fetch: the phone keeps the last good copy of launcher.json, so at startup the store already holds that config
 * while the consent report (built from the file once it has been read) is still empty. The sources must be rebuilt once the file
 * has been read, even though the config itself doesn't change.
 *
 * Every server is a TLS server on loopback (the test transport); nothing leaves the device.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class HomeColdStartFetchTest {
    private val app get() = ApplicationProvider.getApplicationContext<ConfigLauncherApp>()
    private val servers = mutableListOf<TestServer>()

    private fun server(ks: File = TestTls.good) = TestServer(TestTls.server(ks)) { TestServer.json("""{"n":1}""") }.also { servers += it }

    @After fun close() { servers.forEach { it.close() } }

    @Before fun online() {
        val cm = app.getSystemService(android.net.ConnectivityManager::class.java)
        val scm = shadowOf(cm)
        scm.setActiveNetworkInfo(org.robolectric.shadows.ShadowNetworkInfo.newInstance(null, android.net.ConnectivityManager.TYPE_WIFI, 0, true, true))
        val nc = org.robolectric.shadows.ShadowNetworkCapabilities.newInstance()
        shadowOf(nc).addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(nc).addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        scm.setNetworkCapabilities(cm.activeNetwork, nc)
        app.getSharedPreferences("settings", 0).edit().putBoolean("appOnly", true).putBoolean("homePromptShown", true).commit()
    }

    private fun origin(s: TestServer) = "https://127.0.0.1:" + s.port

    private fun card(id: String, x: Int, y: Int, s: TestServer) =
        """{"id":"$id","type":"card","requires":7,"page":"usage","x":$x,"y":$y,"w":2,"h":2,"title":"$id",
           "capabilities":[{"kind":"net.fetch","origins":["${origin(s)}"]}],
           "data":{"sources":[{"name":"s","url":"${origin(s)}/$id","every":"PT15M"}]},
           "layouts":{"2x2":[{"type":"text","text":"{fetch:s.n}"}]}}"""

    private fun config(cards: List<String>, revision: Int = 1) =
        """{"schemaVersion":1,"revision":$revision,"grid":{"columns":4,"rows":5},"pages":[{"id":"usage","items":[]}],"elements":[${cards.joinToString(",")}]} """.trim()

    /** As the phone saved it after an earlier load: lines and look are what settle recorded, so loading again changes nothing. */
    private fun consentEntry(id: String, origin: String, x: Int, y: Int, s: TestServer, approvedCard: Boolean = true): String {
        val look = dev.nasawa.configlauncher.consent.Consent.look(Json.parseToJsonElement(card(id, x, y, s)).jsonObject)
        val ceiling = if (approvedCard) """["net.fetch $origin"]""" else "[]"
        return """{"ceiling":$ceiling,"off":false,"alwaysAllow":[],"seen":1,"lines":["net.fetch $origin"],"look":$look}"""
    }

    /** The state a phone is in before a cold start: last-good.json equals launcher.json, and the approvals are on disk. */
    private fun seedColdStart(json: String, approved: Map<String, String>, settled: Map<String, String>) {
        val src = File(app.filesDir, "config/source/launcher.json"); src.parentFile!!.mkdirs()
        src.writeText(json)
        File(app.filesDir, "config/last-good.json").writeText(json)
        val c = File(app.filesDir, "consent/consent.json"); c.parentFile!!.mkdirs()
        val widgets = settled.entries.joinToString(",") { (id, e) -> "\"$id\":" + e }
        c.writeText("""{"version":1,"widgets":{$widgets}}""")
    }

    private fun waitFor(until: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + 8_000
        while (!until() && System.currentTimeMillis() < end) { shadowOf(android.os.Looper.getMainLooper()).idle(); Thread.sleep(20) }
        return until()
    }

    private fun settle(ms: Long = 1_500) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) { shadowOf(android.os.Looper.getMainLooper()).idle(); Thread.sleep(20) }
    }

    @Test fun coldStartFetchesTheApprovedCardOnceAndSendsNothingForUnapprovedFirstPinOrChangedCertificates() {
        val ok = server()
        val unapproved = server()
        val firstPin = server()
        val changed = server(TestTls.other)
        val cards = listOf(card("w-ok", 0, 0, ok), card("w-unapproved", 2, 0, unapproved), card("w-firstpin", 0, 2, firstPin), card("w-changed", 2, 2, changed))
        seedColdStart(
            config(cards),
            approved = mapOf("w-ok" to origin(ok), "w-firstpin" to origin(firstPin), "w-changed" to origin(changed)),
            settled = mapOf(
                "w-ok" to consentEntry("w-ok", origin(ok), 0, 0, ok),
                "w-firstpin" to consentEntry("w-firstpin", origin(firstPin), 0, 2, firstPin),
                "w-changed" to consentEntry("w-changed", origin(changed), 2, 2, changed),
                "w-unapproved" to consentEntry("w-unapproved", origin(unapproved), 2, 0, unapproved, approvedCard = false),
            ),
        )
        // Trusted earlier: w-ok's pin is the certificate its server presents; w-changed's pin is another certificate.
        assertTrue(app.certPins.trust(origin(ok), CertFingerprint.of(TestTls.leaf(TestTls.good))))
        assertTrue(app.certPins.trust(origin(changed), CertFingerprint.of(TestTls.leaf(TestTls.good))))

        // Cold start, in the phone's order: the ViewModel is built and home starts before the folder's file has been read.
        val vm = HomeViewModel(app as Application)
        vm.refreshGates.start(); vm.refreshSources()
        settle(300)
        app.store.start()
        vm.refreshGates.setPage("usage")
        try {
            assertTrue("approved card fetched its first snapshot on cold start", waitFor { ok.requests.isNotEmpty() })
            assertTrue("snapshot published", waitFor { app.refresh.snapshots.value["w-ok"]?.containsKey("s") == true })
            settle()
            assertEquals("approved card fetched once", 1, ok.requests.size)
            assertEquals("unapproved card sends nothing before Allow", 0, unapproved.requests.size)
            assertEquals("first-pin origin sends nothing before Trust", 0, firstPin.requests.size)
            assertNotNull("first-pin origin waits for Trust", app.certWaits.seen(origin(firstPin)))
            assertEquals("changed certificate stays paused", 0, changed.requests.size)
            assertNotNull("changed certificate is recorded as waiting", app.certWaits.seen(origin(changed)))

            // Warm start: leaving home and coming back fetches nothing again.
            vm.refreshGates.stop(); app.store.stop()
            settle(300)
            app.store.start()
            vm.refreshGates.start(); vm.refreshSources()
            vm.refreshGates.setPage("usage")
            settle()
            assertEquals("warm start: no second fetch", 1, ok.requests.size)

            // A later config change that keeps the request: still one fetch.
            File(app.filesDir, "config/source/launcher.json").writeText(config(cards, revision = 2))
            runBlocking { app.store.engine.poll(force = true) }
            settle()
            assertEquals("config change with the same request: no second fetch", 1, ok.requests.size)
            assertEquals(0, unapproved.requests.size)
            assertEquals(0, firstPin.requests.size)
            assertEquals(0, changed.requests.size)
        } finally { app.store.stop(); vm.refreshGates.stop() }
    }
}

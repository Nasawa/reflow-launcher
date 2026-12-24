package dev.nasawa.configlauncher.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.ConfigLauncherApp
import dev.nasawa.configlauncher.MainActivity
import dev.nasawa.configlauncher.fetch.TestTls
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLSocket

/**
 * Recheck 21 slice 6 (#371): two cards are approved while both TLS handshakes wait on a slow server. Opening the second
 * card's consent sheet covers home, which closes the refresh gates and cancels the first card's handshake. A cancelled
 * attempt must not end the first origin's post-`Allow` first-pin expectation, so its cert sheet still opens once the
 * first one is answered and home is uncovered again.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class HomeCertSheetQueueR21Test {
    /** Accepts TLS connections but holds each handshake until [release]. Bound to loopback, so it does not depend on the host's addresses. */
    class SlowTls : AutoCloseable {
        private val ss = TestTls.server(TestTls.good).serverSocketFactory.createServerSocket(0, 50, InetAddress.getByName(HOST)) as ServerSocket
        val port: Int get() = ss.localPort
        val accepted = AtomicInteger()
        private val release = CountDownLatch(1)
        private val held = CopyOnWriteArrayList<java.net.Socket>()
        init {
            Thread {
                while (!ss.isClosed) {
                    val s = try { ss.accept() } catch (_: Exception) { break }
                    held += s; accepted.incrementAndGet()
                    Thread {
                        try { release.await(); (s as SSLSocket).startHandshake(); Thread.sleep(60_000) } catch (_: Exception) {}
                        runCatching { s.close() }
                    }.apply { isDaemon = true }.start()
                }
            }.apply { isDaemon = true }.start()
        }
        fun release() = release.countDown()
        override fun close() { release.countDown(); runCatching { ss.close() }; held.forEach { runCatching { it.close() } } }
    }

    companion object { const val HOST = "127.0.0.1" }

    private val slow = SlowTls()
    private val slow2 = SlowTls()
    private val compose = createAndroidComposeRule<MainActivity>()
    private fun card(id: String, title: String, x: Int, port: Int) = Json.parseToJsonElement(
        """{"id":"$id","type":"card","requires":7,"page":"usage","x":$x,"y":3,"w":2,"h":2,"title":"$title",
           "capabilities":[{"kind":"data.file"},{"kind":"net.fetch","origins":["https://$HOST:$port"]}],
           "data":{"sources":[{"name":"s","url":"https://$HOST:$port/$id","every":"PT15M"}]},
           "layouts":{"2x2":[{"type":"text","text":"b"}]}}""") as JsonObject
    private val seed = HomeScreenSeed.rule(
        pageItems = listOf(HomeScreenSeed.app("a-a", "AppA", 0, 1)),
        extraElements = listOf(card("w-one", "Card One", 0, slow.port), card("w-two", "Card Two", 2, slow2.port)),
    )
    @get:Rule val chain: RuleChain = RuleChain.outerRule(seed).around(compose)

    private val app get() = ApplicationProvider.getApplicationContext<ConfigLauncherApp>()
    private val one get() = "https://$HOST:" + slow.port
    private val two get() = "https://$HOST:" + slow2.port

    @Before fun online() {
        val cm = app.getSystemService(android.net.ConnectivityManager::class.java)
        val scm = shadowOf(cm)
        scm.setActiveNetworkInfo(org.robolectric.shadows.ShadowNetworkInfo.newInstance(null, android.net.ConnectivityManager.TYPE_WIFI, 0, true, true))
        val nc = org.robolectric.shadows.ShadowNetworkCapabilities.newInstance()
        shadowOf(nc).addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(nc).addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        scm.setNetworkCapabilities(cm.activeNetwork, nc)
    }
    @After fun closeSlow() { slow.close(); slow2.close() }

    private fun step(until: () -> Boolean): Boolean {
        var frames = 0
        while (!until() && frames++ < 1500) { compose.mainClock.advanceTimeByFrame(); shadowOf(android.os.Looper.getMainLooper()).idle(); Thread.sleep(5) }
        return frames < 1500
    }
    private fun texts() = compose.onAllNodes(SemanticsMatcher("all") { true }, useUnmergedTree = true).fetchSemanticsNodes()
        .flatMap { it.config.getOrElse(androidx.compose.ui.semantics.SemanticsProperties.Text) { emptyList() }.map { t -> t.text } }
    private fun allow(title: String) {
        compose.onAllNodes(SemanticsMatcher("tile $title") { n -> n.config.contains(SemanticsActions.OnClick) && n.config.toString().contains(title) }, useUnmergedTree = true)
            .onFirst().performClick()
        compose.waitForIdle()
        assertTrue("prompt for $title: " + texts(), compose.onAllNodesWithText("Allow \"$title\"?").fetchSemanticsNodes().isNotEmpty())
        compose.onNodeWithText("Allow").performClick()
        compose.waitForIdle()
    }
    private fun certSheet() = compose.onAllNodesWithText("Trust this certificate?").fetchSemanticsNodes().isNotEmpty()
    private fun shownOrigin(): String? = app.certPinPrompts.current.value?.origin

    /** Both cards approved while both handshakes are held; returns once a cert sheet shows after release. */
    private fun approveBothWhileHeld() {
        compose.waitForIdle()
        allow("Card One")
        assertTrue("the first handshake reached the slow server", step { slow.accepted.get() >= 1 })
        allow("Card Two")
        assertTrue("both handshakes reached the slow servers", step { slow.accepted.get() >= 1 && slow2.accepted.get() >= 1 })
        slow.release(); slow2.release()
    }

    private fun answer(button: String) {
        compose.onAllNodesWithText(button).onFirst().performClick()
        compose.waitForIdle()
    }

    @Test fun twoCardsApprovedWhileHandshakesWaitShowBothCertSheetsInOrder() {
        approveBothWhileHeld()
        assertTrue("a cert sheet shows", step { certSheet() })
        val firstShown = shownOrigin()
        assertEquals("the second card's origin finished first", two, firstShown)
        answer("Trust certificate")
        assertTrue("the other origin's cert sheet follows", step { certSheet() && shownOrigin() != firstShown })
        assertEquals(one, shownOrigin())
        answer("Trust certificate")
        assertTrue("no further sheet", step { !certSheet() })
        assertNull(shownOrigin())
        assertNotNull(app.certPins.pin(one)); assertNotNull(app.certPins.pin(two))
    }

    @Test fun neitherOriginLosesItsFirstPinSheetWhenTheOtherCardsConsentSheetCancelsItsHandshake() {
        approveBothWhileHeld()
        assertTrue("a cert sheet shows", step { certSheet() })
        answer("Don't trust")
        assertTrue("the cancelled origin's cert sheet still follows", step { certSheet() })
        assertEquals(one, shownOrigin())
        // Don't trust records nothing: both origins stay waiting and can be reopened from widget detail.
        assertNull(app.certPins.pin(two))
        answer("Don't trust")
        assertTrue(step { !certSheet() })
        assertNotNull("the first origin is still waiting", app.certWaits.seen(one))
        assertNotNull("the second origin is still waiting", app.certWaits.seen(two))
    }

    @Test fun explicitDismissOfTheCertSheetStillCountsAsDontTrust() {
        compose.waitForIdle()
        allow("Card One")
        assertTrue(step { slow.accepted.get() >= 1 })
        slow.release()
        assertTrue("the cert sheet shows", step { certSheet() })
        assertEquals(one, shownOrigin())
        // Back / scrim tap / swipe down all go through the sheet's onDismissRequest.
        compose.runOnUiThread { org.robolectric.shadows.ShadowDialog.getLatestDialog()!!.onBackPressed() }
        compose.waitForIdle()
        assertTrue("the sheet closed", step { !certSheet() })
        assertNull("dismissed: nothing queued", shownOrigin())
        assertNull("Don't trust pins nothing", app.certPins.pin(one))
        assertNotNull("the origin stays waiting", app.certWaits.seen(one))
    }

    /** Grace #554 N1: Allow, leave the app before the handshake finishes, come back: the NeedsPin opens no sheet. */
    @Test fun leavingTheAppAfterAllowMeansALaterNeedsPinOpensNoSheet() {
        compose.waitForIdle()
        allow("Card One")
        assertTrue(step { slow.accepted.get() >= 1 })
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        compose.waitForIdle()
        repeat(100) { compose.mainClock.advanceTimeByFrame(); shadowOf(android.os.Looper.getMainLooper()).idle(); Thread.sleep(5) }
        slow.release()
        // Returning alone did not start a new attempt here, so a refresh is asked for, as a refresh after returning would.
        app.refresh.unblock(); app.refresh.reload("w-one")
        assertTrue("the origin is waiting for a pin", step { app.certWaits.seen(one) != null })
        repeat(200) { compose.mainClock.advanceTimeByFrame(); shadowOf(android.os.Looper.getMainLooper()).idle(); Thread.sleep(5) }
        assertFalse("no first-pin sheet after leaving the app", certSheet())
        assertNull(shownOrigin())
    }

    /** Control for the test above: staying in the app, the NeedsPin right after Allow opens the sheet. */
    @Test fun needsPinRightAfterAllowOpensTheSheetWhileStayingInTheApp() {
        compose.waitForIdle()
        allow("Card One")
        assertTrue(step { slow.accepted.get() >= 1 })
        slow.release()
        assertTrue("the first-pin sheet opens", step { certSheet() })
        assertEquals(one, shownOrigin())
    }

}

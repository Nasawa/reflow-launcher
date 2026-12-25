package dev.nasawa.configlauncher.ui

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.ConfigLauncherApp
import dev.nasawa.configlauncher.fetch.CertWaits
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.rules.RuleChain
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

/**
 * Recheck 22 slice 2: a certificate wait entry stays while any card in the config declares its origin, approved or not, so
 * `Forget approval` no longer drops it (and with it `Trust certificate…` on the detail page). It is pruned only when no
 * card declares its origin.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class HomeCertWaitForgetR22Test {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(compose)

    private val app get() = ApplicationProvider.getApplicationContext<ConfigLauncherApp>()
    private val file get() = File(app.filesDir, "config/source/launcher.json")
    private val ha = "https://ha.example.com:443"
    private val api = "https://api.example.com:443"
    private val fp = "ab".repeat(32)

    private fun fixture() = Json.parseToJsonElement(javaClass.getResource("/configs/valid/card-fetch-ha.json")!!.readText()).jsonObject

    private fun write(root: JsonObject, revision: Int) {
        file.parentFile!!.mkdirs()
        file.writeText(JsonObject(root + ("revision" to JsonPrimitive(revision))).toString())
        runBlocking { app.store.engine.poll(force = true) }
    }

    private fun allow() {
        val consent = app.store.engine.consent!!
        consent.allow("w-example", app.store.engine.consentReport().first { it.id == "w-example" }.lines, app.store.engine.state.value.config)
        runBlocking { app.store.engine.consentChanged() }
    }

    private fun forget() {
        app.store.engine.consent!!.forget("w-example")
        runBlocking { app.store.engine.consentChanged() }
    }

    /** The fixture with the card's declared origins spelled differently (upper-case host, explicit default port, trailing slash). */
    private fun respelled(): JsonObject {
        val root = fixture()
        val els = root["elements"]!!.jsonArray.map { e ->
            val o = e.jsonObject
            if ((o["id"] as? JsonPrimitive)?.content != "w-example") return@map e
            val caps = o["capabilities"]!!.jsonArray.map { c ->
                val co = c.jsonObject
                if ((co["kind"] as? JsonPrimitive)?.content != "net.fetch") c
                else JsonObject(co + ("origins" to JsonArray(listOf(JsonPrimitive("https://HA.example.com:443/"), JsonPrimitive("https://API.Example.com")))))
            }
            JsonObject(o + ("capabilities" to JsonArray(caps))) as kotlinx.serialization.json.JsonElement
        }
        return JsonObject(root + ("elements" to JsonArray(els)))
    }

    @Test fun forgetApprovalKeepsTheCertWaitOfAnOriginTheCardStillDeclares() {
        write(fixture(), 1)
        allow()
        val vm = HomeViewModel(app as Application)
        vm.refreshSources()
        app.certWaits.record(ha, fp, CertWaits.Why.NeedsPin)
        app.certWaits.record(api, fp, CertWaits.Why.CertChanged)
        forget()
        vm.refreshSources()
        assertNotNull("ha wait survives Forget approval", app.certWaits.seen(ha))
        assertNotNull("api wait survives Forget approval", app.certWaits.seen(api))
    }

    @Test fun aCardNeverApprovedKeepsTheCertWaitOfAnOriginItDeclares() {
        write(fixture(), 1)
        val vm = HomeViewModel(app as Application)
        vm.refreshSources()
        app.certWaits.record(ha, fp, CertWaits.Why.NeedsPin)
        vm.refreshSources()
        assertNotNull("never approved, still declared: kept", app.certWaits.seen(ha))
        // A config reload (revision bump, same card) keeps it too.
        write(fixture(), 2)
        vm.refreshSources()
        assertNotNull("reload keeps it", app.certWaits.seen(ha))
    }

    @Test fun removingTheCardFromTheConfigPrunesItsCertWait() {
        write(fixture(), 1)
        allow()
        val vm = HomeViewModel(app as Application)
        vm.refreshSources()
        app.certWaits.record(ha, fp, CertWaits.Why.NeedsPin)
        forget()
        vm.refreshSources()
        write(JsonObject(fixture() + ("elements" to JsonArray(emptyList()))), 2)
        vm.refreshSources()
        assertNull("no card declares the origin any more: pruned", app.certWaits.seen(ha))
    }

    /** The detail page, built from the engine's current consent state and the app's cert waits, as HomeScreen builds it. */
    private fun showDetail() {
        val engine = app.store.engine
        val config = engine.state.value.config
        compose.setContent {
            MaterialTheme {
                val wv by app.certWaits.version.collectAsState()
                val st = engine.consentReport().first { it.id == "w-example" }
                val d = dev.nasawa.configlauncher.consent.ConsentUi.detail(config, st, engine.consent!!.entry("w-example"),
                    certWait = { o -> wv.let { app.certWaits.seen(o)?.why } },
                    certPin = { o -> app.certPins.pin(o) })!!
                DetailScreen(d, { it }, onTurnOff = { null }, onAllow = {}, onForget = {}, onRemoveSite = { null }, onDismiss = {},
                    snack = null, onSnack = {}, onUndo = {}, onReviewCert = app.certPinPrompts::askFromWait)
                val cur by app.certPinPrompts.current.collectAsState()
                cur?.let { p -> CertPinSheet(p, onTrust = app.certPinPrompts::trust, onDontTrust = app.certPinPrompts::dontTrust) }
            }
        }
        compose.waitForIdle()
    }

    @Test fun afterForgetApprovalDetailStillOffersTrustCertificateAndTrustingWorks() {
        write(fixture(), 1)
        allow()
        val vm = HomeViewModel(app as Application)
        vm.refreshSources()
        app.certWaits.record(ha, fp, CertWaits.Why.NeedsPin)
        forget()
        vm.refreshSources()
        showDetail()
        compose.onNodeWithText("Waiting for your OK to trust its certificate").assertIsDisplayed()
        compose.onNode(hasContentDescription("Trust certificate for https://ha.example.com")).assertExists()
        compose.onNode(hasContentDescription("Trust certificate for https://ha.example.com")).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Trust this certificate?").assertIsDisplayed()
        compose.onNodeWithText("Trust certificate").performClick()
        compose.waitForIdle()
        assertEquals("trusting from detail pins the certificate that was waiting", fp.uppercase(), app.certPins.pin(ha)?.uppercase())
        assertNull("and clears the wait", app.certWaits.seen(ha))
    }

    @Test fun declaredOriginsAreMatchedCanonically() {
        write(respelled(), 1)
        val vm = HomeViewModel(app as Application)
        app.certWaits.record(ha, fp, CertWaits.Why.NeedsPin)
        app.certWaits.record(api, fp, CertWaits.Why.NeedsPin)
        vm.refreshSources()
        assertNotNull("https://HA.example.com:443/ declares https://ha.example.com:443", app.certWaits.seen(ha))
        assertNotNull("https://API.Example.com declares https://api.example.com:443", app.certWaits.seen(api))
    }

    private fun withCard(f: (JsonObject) -> JsonObject): JsonObject {
        val els = fixture()["elements"]!!.jsonArray.map { e -> f(e.jsonObject) as kotlinx.serialization.json.JsonElement }
        return JsonObject(fixture() + ("elements" to JsonArray(els)))
    }

    private fun narrowedToHa(o: JsonObject): JsonObject {
        val caps = o["capabilities"]!!.jsonArray.map { c ->
            val co = c.jsonObject
            if ((co["kind"] as? JsonPrimitive)?.content != "net.fetch") c
            else JsonObject(co + ("origins" to JsonArray(listOf(JsonPrimitive("https://ha.example.com")))) + ("secrets" to JsonArray(listOf(JsonPrimitive("ha")))))
        }
        val data = o["data"]!!.jsonObject
        return JsonObject(o + ("capabilities" to JsonArray(caps)) + ("data" to JsonObject(data + ("sources" to JsonArray(data["sources"]!!.jsonArray.take(1))))))
    }

    /**
     * Grace #559 N1 (probe r1): the card stays approved with approved {ha, api} after the file narrows to ha. A wait on api (a
     * redirect hop to an approved origin) is kept, because retain keeps declared origins plus active sources' approved origins.
     */
    @Test fun aWaitOnAnApprovedOriginTheCardNoLongerDeclaresIsKept() {
        write(fixture(), 1)
        allow()
        val vm = HomeViewModel(app as Application)
        write(withCard(::narrowedToHa), 2)
        assertEquals(dev.nasawa.configlauncher.consent.Consent.State.Allowed, app.store.engine.consentReport().first { it.id == "w-example" }.state)
        assertTrue("api is still approved", api in app.store.engine.consent!!.approvedOrigins("w-example"))
        assertTrue("api is no longer declared", api !in dev.nasawa.configlauncher.fetch.SourcePlan.declaredHttpsOrigins(app.store.engine.state.value.config))
        app.certWaits.record(api, fp, CertWaits.Why.NeedsPin)
        vm.refreshSources()
        assertNotNull("wait on approved but no longer declared api is kept", app.certWaits.seen(api))
    }

    /** Grace #559 N1: once approval is forgotten, the approved origins are gone, so a wait on an origin no longer declared is pruned. */
    @Test fun afterForgetApprovalAWaitOnAnOriginNoLongerDeclaredIsPruned() {
        write(fixture(), 1)
        allow()
        val vm = HomeViewModel(app as Application)
        write(withCard(::narrowedToHa), 2)
        forget()
        app.certWaits.record(api, fp, CertWaits.Why.NeedsPin)
        app.certWaits.record(ha, fp, CertWaits.Why.NeedsPin)
        vm.refreshSources()
        assertNull("api neither declared nor approved any more", app.certWaits.seen(api))
        assertNotNull("ha still declared", app.certWaits.seen(ha))
    }
}

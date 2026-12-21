package dev.nasawa.configlauncher.ui

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.ConfigLauncherApp
import dev.nasawa.configlauncher.fetch.CertWaits
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

/**
 * #371 M4 follow-up (Grace, #544 review): a behavioral check that [HomeViewModel.refreshSources] prunes captured
 * [CertWaits] entries whose origin no active source references any more, instead of only grepping the source.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class HomeViewModelCertWaitsRetainTest {
    private val app get() = ApplicationProvider.getApplicationContext<ConfigLauncherApp>()
    private val file get() = File(app.filesDir, "config/source/launcher.json")

    private fun fixture() = Json.parseToJsonElement(javaClass.getResource("/configs/valid/card-fetch-ha.json")!!.readText()).jsonObject

    private fun write(root: JsonObject, revision: Int) {
        file.writeText(JsonObject(root + ("revision" to kotlinx.serialization.json.JsonPrimitive(revision))).toString())
        runBlocking { app.store.engine.poll(force = true) }
    }

    @Test fun refreshSourcesPrunesCertWaitsOfACardRemovedFromTheConfig() {
        file.parentFile!!.mkdirs()
        val root = fixture()
        write(root, 1)
        val consent = app.store.engine.consent!!
        consent.allow("w-example", app.store.engine.consentReport().first { it.id == "w-example" }.lines, app.store.engine.state.value.config)
        runBlocking { app.store.engine.consentChanged() }
        val vm = HomeViewModel(app as Application)
        vm.refreshSources()

        val ha = "https://ha.example.com:443"
        val api = "https://api.example.com:443"
        val gone = "https://removed.example.com:443"
        val fp = "ab".repeat(32)
        app.certWaits.record(ha, fp, CertWaits.Why.NeedsPin)
        app.certWaits.record(api, fp, CertWaits.Why.NeedsPin)
        app.certWaits.record(gone, fp, CertWaits.Why.NeedsPin)

        // Nothing changed in the config: a refresh keeps every wait of an origin the card still uses.
        vm.refreshSources()
        assertNotNull(app.certWaits.seen(ha))
        assertNotNull(app.certWaits.seen(api))

        // The card leaves the file: no active source references its origins any more.
        write(JsonObject(root + ("elements" to JsonArray(emptyList()))), 2)
        vm.refreshSources()

        assertNull("removed card: ha wait pruned", app.certWaits.seen(ha))
        assertNull("removed card: api wait pruned", app.certWaits.seen(api))
        assertNull("an origin no source ever used is pruned too", app.certWaits.seen(gone))
    }
}

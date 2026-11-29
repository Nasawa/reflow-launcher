package dev.nasawa.configlauncher.store

import dev.nasawa.configlauncher.consent.Consent
import dev.nasawa.configlauncher.consent.ConsentStore
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** #378 RW-13: with no `cardsLive` switch the engine polls card data and writes the consent warnings in every build. */
class CardsLiveStatusTest {
    @get:Rule val tmp = TemporaryFolder()

    private val fixture = File("../test-fixtures/configs/valid/card-example.json").takeIf { it.isFile }
        ?: File("test-fixtures/configs/valid/card-example.json")

    private fun status(dir: File) = Json.parseToJsonElement(File(dir, ".configlauncher/status.json").readText()).jsonObject
    private fun warningsOf(dir: File) = status(dir)["warnings"]!!.jsonArray.map { it.jsonPrimitive.content }

    @Test fun theConsentWarningIsWrittenAndNoLaterVersionWarningIs() = runBlocking {
        val dir = tmp.newFolder()
        val src = LocalFileSource(dir); src.file.writeText(fixture.readText())
        val e = ConfigEngine(src, LastGoodStore(tmp.newFolder()), 0, clock = { 1_700_000_000_000L }, consent = ConsentStore(tmp.newFolder(), clock = { 1_700_000_000_000L }))
        e.poll(force = true)
        val loaded = warningsOf(dir)
        assertEquals(e.warnings.value, loaded)
        assertTrue(loaded.toString(), loaded.any { it.startsWith("elements[0]") && "waiting for approval" in it })
        assertTrue(loaded.toString(), loaded.none { "isn't shown in this version" in it })
        val consentObj = status(dir)["consent"]!!.jsonObject["w-example"]!!.jsonObject
        assertEquals("needsApproval", consentObj["state"]!!.jsonPrimitive.content)
        assertTrue("the waiting sentence is on the card's consent entry", consentObj.containsKey("warning"))
    }

    @Test fun anApprovedCardsDataIsPolledAndApprovalsAreKept() = runBlocking {
        val dir = tmp.newFolder()
        val src = LocalFileSource(dir); src.file.writeText(fixture.readText())
        val consent = ConsentStore(tmp.newFolder(), clock = { 1_700_000_000_000L })
        val e = ConfigEngine(src, LastGoodStore(tmp.newFolder()), 0, clock = { 1_700_000_000_000L }, consent = consent)
        e.poll(force = true)
        assertTrue(consent.allow("w-example", e.consentReport().first { it.id == "w-example" }.lines, e.state.value.config))
        e.consentChanged()
        val ceiling = consent.entry("w-example")!!.ceiling
        val data = File(dir, ".configlauncher/widgets-data/w-example.json"); data.parentFile.mkdirs()
        data.writeText("""{"updatedAt":"2026-11-27T21:06:00-07:00","state":"ok"}""")
        e.pollWidgets(force = true)
        assertTrue("card data was polled: ${e.widgetData.value.keys}", "w-example" in e.widgetData.value)
        val loaded = warningsOf(dir)
        assertTrue(loaded.toString(), loaded.none { "waiting for approval" in it || "isn't shown in this version" in it })
        assertEquals(Consent.State.Allowed, consent.report(e.state.value.config).single().state)
        assertEquals(ceiling, consent.entry("w-example")!!.ceiling)
        val consentObj = status(dir)["consent"]!!.jsonObject["w-example"]!!.jsonObject
        assertEquals("allowed", consentObj["state"]!!.jsonPrimitive.content)
        assertFalse(consentObj.containsKey("warning"))
    }
}

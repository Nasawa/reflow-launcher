package dev.nasawa.configlauncher.config

import dev.nasawa.configlauncher.fetch.SourcePlan
import dev.nasawa.configlauncher.widgetdata.WidgetData
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/**
 * #403 follow-up (Grace's should-fix 1, Archimedes's ruling): `every` and `staleAfter` are at most P30D. Anything larger, or anything that would overflow a Long, is the
 * existing invalid-duration load error (not a saturated value), and nothing throws a NumberFormatException. The cases are in `scripts/testdata/durations.json`, shared with
 * `test_validate.py`, so both validators agree.
 */
class CardDurationCapTest {
    private val cases: List<Pair<String, Long?>> = Json.parseToJsonElement(File(System.getProperty("repoRoot")!!, "scripts/testdata/durations.json").readText())
        .jsonObject["cases"]!!.jsonArray.map { it.jsonObject.let { o -> (o["s"] as JsonPrimitive).content to (o["ms"] as JsonPrimitive).takeIf { p -> p.content != "null" }?.content?.toLong() } }

    private fun q(s: String) = Json.encodeToString(String.serializer(), s)
    private fun card(every: String, stale: String? = null) =
        """{"id":"w-1","type":"card","requires":7,"page":"home","x":0,"y":0,"w":4,"h":3,"capabilities":[{"kind":"net.fetch","origins":["https://ha.example.com"]}],""" +
        """"data":{${stale?.let { """"staleAfter":${q(it)},""" } ?: ""}"sources":[{"name":"a","url":"https://ha.example.com/a","every":${q(every)}}]},"layouts":{"1x1":[{"type":"text","text":"hi"}]}}"""
    private fun doc(card: String) = """{"schemaVersion":1,"grid":{"columns":4,"rows":12},"pages":[{"id":"home","items":[]}],"elements":[$card]}"""
    private fun errors(card: String) = (ConfigCodec.decode(doc(card), featureLevel = Elements.FL_FETCH) as? ParseResult.Invalid)?.errors.orEmpty()

    @Test fun theSharedCasesParseTheSameInKotlinAndPython() {
        assertTrue(cases.size > 20)
        for ((s, ms) in cases) assertEquals("durationMs($s)", ms, Card.durationMs(s))
        for ((s, ms) in cases) assertEquals("WidgetData.durationMs($s)", ms, WidgetData.durationMs(s))
    }

    @Test fun everyAndStaleAfterOverTheCapAreTheInvalidDurationErrorAndAtTheCapAreFine() {
        for ((s, ms) in cases.filter { it.first.startsWith("P") && it.first.trim() == it.first }) {
            val e = errors(card(s)); val st = errors(card("PT5M", s))
            if (ms != null) { assertEquals("every $s", emptyList<String>(), e); assertEquals("staleAfter $s", emptyList<String>(), st) }
            else {
                assertEquals("every $s", listOf("elements[0].data.sources[0].every: \"$s\" is not valid"), e)
                assertEquals("staleAfter $s", listOf("elements[0].data.staleAfter: \"$s\" is not valid"), st)
            }
        }
        assertEquals(emptyList<String>(), errors(card("P30D")))
        assertEquals(listOf("elements[0].data.sources[0].every: \"P30DT1S\" is not valid"), errors(card("P30DT1S")))
    }

    @Test fun nothingThrowsFromTheWarningsTheStatusOrTheSchedulersPlanForAHugeDuration() {
        val ok = (ConfigCodec.decode(doc(card("PT5M")), featureLevel = Elements.FL_FETCH) as ParseResult.Ok).config
        for ((s, _) in cases.filter { it.first.startsWith("P") && it.first.trim() == it.first && it.first.length > 1 && it.first != "PT" && it.first != "P1H" }) {
            val el = Json.parseToJsonElement(card(s, s)).jsonObject                    // not a file the phone would load, but these must still not throw
            val c = ok.copy(elements = listOf(el))
            Card.sourceWarnings(el, "elements[0]"); Card.usableSources(el); WidgetData.staleAfterMs(el)
            Elements.warnings(c, featureLevel = Elements.FL_FETCH)
            assertEquals(s, 1, SourcePlan.sources(c, Elements.FL_FETCH).size)
        }
    }

    @Test fun aHugeDurationNeverThrowsFromCardSpecParseAndNeverMakesStaleAfterNegativeOrSmall() {
        // Before the fix a 20-digit day count threw NumberFormatException out of CardSpec.parse, and P999999999999D wrapped staleAfter negative.
        for ((s, ms) in cases.filter { it.first.startsWith("P") && it.first.trim() == it.first && Card.DURATION.matches(it.first) }) {
            val el = Json.parseToJsonElement(card(s, s)).jsonObject
            val spec = dev.nasawa.configlauncher.card.CardSpec.parse(el)                 // must not throw
            assertNotNull(s, spec)
            val stale = WidgetData.staleAfterMs(el)
            assertTrue("$s staleAfter $stale", stale >= 0)
            if (ms == null) assertEquals("an over-cap or overflowing staleAfter is the 30 minute default, not a wrapped number", WidgetData.DEFAULT_STALE_MS, stale)
            else assertEquals(ms, stale)
            assertEquals(stale, spec!!.staleAfterMs)
        }
    }
}

package dev.nasawa.configlauncher.config

import dev.nasawa.configlauncher.card.CardSpec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test

/** #364 RW-5: the `ui.openDrawer` capability and tap kind (reflow-widgets.md §9, C10), checked next to its Python mirror in test_validate.py. */
class CardOpenDrawerTest {
    private val DECLARED = ""","capabilities":[{"kind":"ui.openDrawer"}]"""
    private fun doc(card: String) =
        """{"schemaVersion":1,"grid":{"columns":4,"rows":5},"pages":[{"id":"home","items":[]}],"elements":[$card]}"""
    private fun card(caps: String = DECLARED, tap: String) =
        """{"id":"w-1","type":"card","requires":6,"page":"home","x":0,"y":0,"w":2,"h":1$caps,"layouts":{"2x1":[{"type":"button","label":"Apps","tap":$tap}]}}"""
    private fun errors(s: String) = (ConfigCodec.decode(s) as? ParseResult.Invalid)?.errors ?: emptyList()

    @Test fun theTapNeedsItsCapabilityAndTakesOnlyAnOptionalBooleanKeyboard() {
        assertEquals(emptyList<String>(), errors(doc(card(tap = """{"kind":"ui.openDrawer"}"""))))
        assertEquals(emptyList<String>(), errors(doc(card(tap = """{"kind":"ui.openDrawer","keyboard":false}"""))))
        assertEquals(listOf("elements[0].layouts.2x1[0].tap: ui.openDrawer isn't in this card's capabilities"),
            errors(doc(card(caps = "", tap = """{"kind":"ui.openDrawer"}"""))))
        assertTrue(errors(doc(card(tap = """{"kind":"ui.openDrawer","keyboard":"yes"}"""))).any { it.startsWith("elements[0].layouts.2x1[0].tap.keyboard") })
        assertTrue(errors(doc(card(tap = """{"kind":"ui.openDrawer","page":2}"""))).any { it.contains("unknown key \"page\"") })
        assertTrue("the kinds list in the message names ui.openDrawer",
            errors(doc(card(tap = """{"kind":"ui.openSettings"}"""))).contains("elements[0].layouts.2x1[0].tap.kind: must be one of ui.openUrl, ui.openApp, ui.openDrawer or ui.reload, so the last working layout is shown. Use one of those kinds."))
    }

    @Test fun theCapabilityTakesNoFieldsAndIsListedOnce() {
        assertTrue(errors(doc(card(""","capabilities":[{"kind":"ui.openDrawer","keyboard":true}]""", """{"kind":"ui.openDrawer"}"""))).any { it.contains("unknown key \"keyboard\"") })
        assertTrue(errors(doc(card(""","capabilities":[{"kind":"ui.openDrawer"},{"kind":"ui.openDrawer"}]""", """{"kind":"ui.openDrawer"}"""))).any { it.contains("is listed twice") })
    }

    @Test fun keyboardIsTrueWhenLeftOut() {
        fun tap(t: String) = CardSpec.parse(Json.parseToJsonElement(
            card(tap = t)).jsonObject)!!.layouts.single().nodes.single().tap
        assertEquals(CardSpec.Tap.OpenDrawer(true), tap("""{"kind":"ui.openDrawer"}"""))
        assertEquals(CardSpec.Tap.OpenDrawer(true), tap("""{"kind":"ui.openDrawer","keyboard":true}"""))
        assertEquals(CardSpec.Tap.OpenDrawer(false), tap("""{"kind":"ui.openDrawer","keyboard":false}"""))
    }

    @Test fun aUiOpenDrawerCardIsNotSkippedAndHasNoWarning() {
        val c = (ConfigCodec.decode(doc(card(tap = """{"kind":"ui.openDrawer"}"""))) as ParseResult.Ok).config
        assertEquals(emptyList<String>(), Elements.warnings(c))
        assertEquals(1, Elements.shown(c).size)
    }
}

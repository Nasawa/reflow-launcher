package dev.nasawa.configlauncher.ui

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.core.text.BidiFormatter
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.R
import dev.nasawa.configlauncher.card.CardFixtures
import dev.nasawa.configlauncher.card.CardSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.text.Bidi
import java.util.Locale

/**
 * #431: digits follow the language of the resolved string resource, not the device locale.
 * The English `+%1$d more` is LTR-isolated in an RTL layout; a translated string is left alone.
 * Robolectric, fake clock (CardFixtures.NOW).
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "ar-ldrtl-w320dp-h711dp-xhdpi")
class ResourceLocaleTest {
    @get:Rule val rule = createComposeRule()

    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()

    private fun visual(s: String, rtl: Boolean): String {
        val b = Bidi(s, if (rtl) Bidi.DIRECTION_RIGHT_TO_LEFT else Bidi.DIRECTION_LEFT_TO_RIGHT)
        val runs = b.getRunCount()
        val levels = ByteArray(runs) { b.getRunLevel(it).toByte() }
        val order = Array(runs) { it }
        Bidi.reorderVisually(levels, 0, order, 0, runs)
        return buildString { for (r in order) append(s, b.getRunStart(r), b.getRunLimit(r)) }
            .replace("\u2066", "").replace("\u2067", "").replace("\u2068", "").replace("\u2069", "")
            .replace("\u202A", "").replace("\u202B", "").replace("\u202C", "").replace("\u200E", "").replace("\u200F", "")
    }


    /** Exact LTR isolate marks: LRI (U+2066) or FSI (U+2068) … PDI (U+2069). Rejects LRE/PDF (isolate = false). */
    private fun assertExactLtrIsolate(s: String, core: String) {
        val codes = s.codePoints().toArray().joinToString(",") { "U+%04X".format(it) }
        assertTrue("expected LRI (U+2066) or FSI (U+2068) at the start, got $codes", s.startsWith("\u2066") || s.startsWith("\u2068"))
        assertTrue("expected PDI (U+2069) at the end, got $codes", s.endsWith("\u2069"))
        assertFalse("isolate=false would wrap with LRE/PDF, got $codes", "\u202A" in s || "\u202B" in s || "\u202C" in s)
        assertEquals(core, s.substring(1, s.lastIndex))
    }

    @Test fun englishFallbackKeepsLatinDigitsInAnArabicLocale() {
        // The device is Arabic; there is no values-ar, so the English fallback is the resolved resource.
        assertEquals("9 items", ResourceLocale.quantity(ctx, R.plurals.card_list_items, 9))
        assertEquals("1 item", ResourceLocale.quantity(ctx, R.plurals.card_list_items, 1))
        assertEquals("9 more items", ResourceLocale.quantity(ctx, R.plurals.card_more_a11y, 9))
        assertEquals("1 more item", ResourceLocale.quantity(ctx, R.plurals.card_more_a11y, 1))
        assertEquals("50 percent", ResourceLocale.string(ctx, R.string.card_percent_a11y_unlabelled, 50))
        assertEquals("CPU, 50 percent", ResourceLocale.string(ctx, R.string.card_percent_a11y, "CPU", 50))
        assertEquals("+3 more", ResourceLocale.string(ctx, R.string.card_more, 3))
        val arabicNine = String.format(Locale("ar"), "%d", 9)
        assertNotEquals("the device locale itself would use native digits", "9", arabicNine)
        assertFalse(ResourceLocale.quantity(ctx, R.plurals.card_list_items, 9).contains(arabicNine))
    }

    @Test fun aTranslatedTemplateFormatsDigitsInTheDeviceLocale() {
        val ar = Locale("ar")
        val translated = "%d عناصر"
        val english = "%d items"
        assertEquals(ar, ResourceLocale.digitsLocale(translated, english, ar))
        assertEquals(Locale.US, ResourceLocale.digitsLocale(english, english, ar))
        assertEquals(String.format(ar, "%d", 9) + " عناصر", String.format(ResourceLocale.digitsLocale(translated, english, ar), translated, 9))
        assertEquals("9 items", String.format(ResourceLocale.digitsLocale(english, english, ar), english, 9))
    }

    @Test fun englishPlusNMoreIsWrappedInAnLtrIsolateInRtlAndATranslatedStringIsNot() {
        val formatted = "+3 more"
        val wrapped = ResourceLocale.wrapEnglishFallback(formatted, "+%1\$d more", "+%1\$d more", rtl = true)
        assertExactLtrIsolate(wrapped, formatted)
        assertEquals("+3 more", visual(wrapped, rtl = true))
        assertEquals(formatted, ResourceLocale.wrapEnglishFallback(formatted, "+%1\$d more", "+%1\$d more", rtl = false))
        val fromResources = ResourceLocale.wrapEnglishCardMore(ctx, ResourceLocale.string(ctx, R.string.card_more, 3), rtl = true)
        assertExactLtrIsolate(fromResources, "+3 more")

        // A translated string that unicodeWrap would actually change if we wrapped translations too.
        val translated = "+3 de plus"
        val translatedTemplate = "+%1\$d de plus"
        val wouldWrap = BidiFormatter.getInstance(true).unicodeWrap(translated, true)
        assertNotEquals("fixture must change if translations were wrapped", translated, wouldWrap)
        assertEquals(translated, ResourceLocale.wrapEnglishFallback(translated, translatedTemplate, "+%1\$d more", rtl = true))
    }

    @Test fun aTruncatedListUsesLatinDigitsAndKeepsPlusNMoreInRtl() {
        val el = CardFixtures.spec(
            """{"id":"w-x","type":"card","requires":6,"page":"home","x":0,"y":0,"w":4,"h":2,"title":"Q","header":false,
               "layouts":{"4x2":[{"type":"list","label":"Queue","items":"{data:queue}","maxItems":1}]}}""")
        rule.setContent {
            HomeThemed(false) {
                Box(Modifier.size(304.dp, 152.dp)) {
                    CardTile(CardView(el, CardFixtures.env("""{"queue":["alpha","beta","gamma","delta"]}"""), false), 76f, Modifier.size(304.dp, 152.dp))
                }
            }
        }
        rule.waitForIdle()
        val content = rule.onAllNodes(
            SemanticsMatcher("merging content") { it.config.isMergingSemanticsOfDescendants && it.config.getOrNull(SemanticsProperties.ContentDescription) != null },
            useUnmergedTree = true,
        ).fetchSemanticsNodes().first { node ->
            node.config.getOrNull(SemanticsProperties.ContentDescription)?.any { "Queue" in it && "more item" in it } == true
        }
        val said = content.config.getOrNull(SemanticsProperties.ContentDescription)!!.single()
        assertTrue("Latin list count in $said", "4 items" in said)
        assertTrue("Latin more phrase in $said", "3 more items" in said)
        val arabic = String.format(Locale("ar"), "%d", 4)
        assertFalse("device-locale digits must not appear in $said", arabic in said)

        val texts = rule.onAllNodes(
            SemanticsMatcher("has text") { it.config.getOrNull(SemanticsProperties.Text) != null },
            useUnmergedTree = true,
        ).fetchSemanticsNodes().mapNotNull { it.config.getOrNull(SemanticsProperties.Text)?.joinToString("") { a -> a.text } }
        val more = texts.single { "more" in it && "3" in it }
        assertExactLtrIsolate(more, "+3 more")
        assertEquals("+3 more", visual(more, rtl = true))

        // #434 nit: what TalkBack gets is the merged region; it says the more phrase once and never the drawn `+3 more`.
        val merged = rule.onAllNodes(
            SemanticsMatcher("merged region") { it.config.getOrNull(SemanticsProperties.ContentDescription)?.any { d -> "Queue" in d } == true },
        ).fetchSemanticsNodes().single()
        val spoken = merged.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().joinToString(" | ")
        val mergedText = merged.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" | ") { it.text }
        assertEquals("the more phrase once in [$spoken]", 1, Regex("3 more items").findAll(spoken).count())
        assertTrue("the region speaks it at the end: [$spoken]", spoken.endsWith("3 more items"))
        assertFalse("no drawn +N more in merged speech [$spoken]", "+3" in spoken || "more" in mergedText || "+3" in mergedText)
    }
}

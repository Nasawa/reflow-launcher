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


    /** BidiFormatter.unicodeWrap(..., isolate = true) uses LRI/FSI…PDI; older embeddings are LRE…PDF, sometimes with RLM. */
    private fun isLtrWrapped(s: String): Boolean {
        val core = s.trim('‏', '‎')
        val starts = core.startsWith("⁨") || core.startsWith("⁦") || core.startsWith("‪")
        val ends = core.endsWith("⁩") || core.endsWith("‬")
        return starts && ends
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
        assertTrue("expected an LTR isolate or embedding around +3 more, got " + wrapped.codePoints().toArray().joinToString(",") { "U+%04X".format(it) },
            isLtrWrapped(wrapped) && formatted in wrapped)
        assertEquals("+3 more", visual(wrapped, rtl = true))
        assertEquals(formatted, ResourceLocale.wrapEnglishFallback(formatted, "+%1\$d more", "+%1\$d more", rtl = false))
        val translated = "+٣ أكثر"
        assertEquals(translated, ResourceLocale.wrapEnglishFallback(translated, "+%1\$d أكثر", "+%1\$d more", rtl = true))
        // The real English fallback in an Arabic context is also wrapped.
        val fromResources = ResourceLocale.wrapEnglishCardMore(ctx, ResourceLocale.string(ctx, R.string.card_more, 3), rtl = true)
        assertTrue(isLtrWrapped(fromResources))
        assertEquals("+3 more", visual(fromResources, rtl = true))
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

        // The drawn '+3 more' is clearAndSetSemantics so TalkBack reads card_more_a11y; wrap is asserted above.
    }
}

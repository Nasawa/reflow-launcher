package dev.nasawa.configlauncher.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.card.CardFixtures
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.text.Bidi

/** #421: a leading minus stays on the left of the digits in an RTL locale. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "ar-ldrtl-w320dp-h711dp-xhdpi")
class BidiNumbersTest {
    @get:Rule val rule = createComposeRule()

    private fun visual(s: String, rtl: Boolean): String {
        val b = Bidi(s, if (rtl) Bidi.DIRECTION_RIGHT_TO_LEFT else Bidi.DIRECTION_LEFT_TO_RIGHT)
        val runs = b.getRunCount()
        val levels = ByteArray(runs) { b.getRunLevel(it).toByte() }
        val order = Array(runs) { it }
        Bidi.reorderVisually(levels, 0, order, 0, runs)
        return buildString { for (r in order) append(s, b.getRunStart(r), b.getRunLimit(r)) }.replace("\u200E", "")
    }

    @Test fun aLeadingMinusIsMarkedAndStaysLeftOfTheDigitsInRtl() {
        assertEquals("\u200E-53.6", BidiNumbers.forDisplay("-53.6"))
        assertEquals("\u200E-1h 3m", BidiNumbers.forDisplay("-1h 3m"))
        assertEquals("53.6", BidiNumbers.forDisplay("53.6"))
        assertEquals("-abc", BidiNumbers.forDisplay("-abc"))
        assertEquals("53.6-", visual("-53.6", rtl = true))
        assertEquals("-53.6", visual(BidiNumbers.forDisplay("-53.6"), rtl = true))
        assertEquals("-53.6", visual(BidiNumbers.forDisplay("-53.6"), rtl = false))
    }

    @Test fun aNegativeMetricIsDrawnWithTheLtrMarkInAnArabicLocale() {
        val el = CardFixtures.spec(
            """{"id":"w-x","type":"card","requires":6,"page":"home","x":0,"y":0,"w":4,"h":2,"title":"Temp","header":false,
               "layouts":{"4x2":[{"type":"metric","label":"Outside","value":"{data:t|round:1}"}]}}""")
        rule.setContent {
            HomeThemed(false) {
                Box(Modifier.size(304.dp, 152.dp)) {
                    CardTile(CardView(el, CardFixtures.env("""{"t":-53.6}"""), false), 76f, Modifier.size(304.dp, 152.dp))
                }
            }
        }
        rule.waitForIdle()
        val texts = rule.onAllNodes(hasText("-53.6", substring = true), useUnmergedTree = true).fetchSemanticsNodes()
            .mapNotNull { it.config.getOrNull(SemanticsProperties.Text)?.joinToString("") { a -> a.text } }
        assertTrue("drawn metric text carries LRM: $texts", texts.any { it == "\u200E-53.6" })
        assertEquals("-53.6", visual(texts.first { "-53.6" in it }, rtl = true))
    }
}

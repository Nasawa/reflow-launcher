package dev.nasawa.configlauncher.ui

import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import dev.nasawa.configlauncher.card.CardChrome
import dev.nasawa.configlauncher.card.CardSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** #377: `accent` is the card's own text colour; warn/ok/error follow the card surface, not the phone theme. */
class CardLookTest {
    private val scheme = lightColorScheme(primary = Color(0xFF6750A4))
    private val teal = CardChrome.Surface.Custom(CardSpec.ColorSpec("#0F6E6E", "#0F6E6E"), 100)

    @Test fun accentOnADarkCardIsTheCardTextNotM3Primary() {
        val look = CardLook.of(teal, dark = false, scheme)
        assertEquals(Color.White, look.text)
        assertEquals(look.text, look.tone("accent"))
        assertNotEquals(scheme.primary, look.tone("accent"))
    }

    @Test fun warnOnADarkCardIsTheBrightToneEvenInLightTheme() {
        val look = CardLook.of(teal, dark = false, scheme)
        assertEquals(Color(0xFFFFC400), look.tone("warn"))
        val autoLight = CardLook.of(CardChrome.Surface.Auto, dark = false, scheme)
        assertEquals(Color(0xFFB06000), autoLight.tone("warn"))
        assertEquals(autoLight.text, autoLight.tone("accent"))
    }

    @Test fun warnAgainstAPassedScrimFollowsThatSurface() {
        val look = CardLook.of(teal, dark = false, scheme)
        assertEquals(Color(0xFFB06000), look.tone("warn", against = Color.White))
        assertEquals(Color(0xFFFFC400), look.tone("warn", against = Color(0xFF0F6E6E)))
    }
}

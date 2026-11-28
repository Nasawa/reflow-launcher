package dev.nasawa.configlauncher.card

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CardContrastTest {
    private fun card(surface: String = "", layers: String = "", color: String, node: String = "text") = CardFixtures.spec(
        """{"id":"w-x","type":"card","requires":6,"page":"home","x":0,"y":0,"w":4,"h":3,"capabilities":[{"kind":"data.file"}]$surface$layers,
           "layouts":{"4x3":[${nodeJson(node, color)}]}}""")

    private fun nodeJson(node: String, color: String) = when (node) {
        "icon" -> """{"type":"icon","name":"check","color":$color}"""
        "progress" -> """{"type":"progress","value":"1","color":$color}"""
        else -> """{"type":"text","text":"hi","color":$color}"""
    }

    private val theme = mapOf("surface" to "#FFFBFE", "onSurface" to "#1C1B1F", "primary" to "#6750A4", "secondary" to "#625B71")
    private fun warn(s: CardSpec.Spec, dark: Boolean) = CardContrast.warnings(s, "elements[3]", dark) { theme[it] }

    private val teal = ""","surface":{"color":"#0F6E6E"}"""
    private val pic = ""","layers":[{"kind":"picture","src":"a.png"},{"kind":"content"}]"""
    private val picNone = ""","layers":[{"kind":"picture","src":"a.png","scrim":"none"},{"kind":"content"}]"""

    @Test fun lightTextOnTheDarkAutoSurfacePasses() = assertEquals(emptyList<String>(), warn(card(color = "\"#FFFFFF\""), dark = true))

    @Test fun darkTextOnTheDarkAutoSurfaceWarnsWithTheKeyAndRatio() {
        val w = warn(card(color = "\"#2A2A2A\""), dark = true).single()
        assertTrue(w, w.startsWith("elements[3].layouts.4x3[0].color: contrast 1."))
        assertTrue(w, w.endsWith(":1 on the card surface over a light wallpaper (4.5:1 recommended), checked on this phone in dark theme, so it's shown anyway. Use a colour that meets 4.5:1, or make the surface more opaque."))
    }

    @Test fun lightThemeAutoSurfaceUsesTheThemeSurface() {
        val w = warn(card(color = "\"#FFFFFF\""), dark = false).single()
        assertTrue(w, w.endsWith(":1 on the card surface over a light wallpaper (4.5:1 recommended), checked on this phone in light theme, so it's shown anyway. Use a colour that meets 4.5:1, or make the surface more opaque."))
        assertEquals(emptyList<String>(), warn(card(color = "\"onSurface\""), dark = false))
    }

    @Test fun themeTokenColoursAreMeasuredWithThePhoneTheme() {
        // secondary #625B71 on the dark auto surface is below 4.5.
        assertEquals(1, warn(card(color = "\"secondary\""), dark = true).size)
    }

    @Test fun lightDarkPairUsesTheCurrentVariantAndNamesIt() {
        val c = "{\"light\":\"#222222\",\"dark\":\"#2A2A2A\"}"
        assertEquals(emptyList<String>(), warn(card(color = c), dark = false))
        assertTrue(warn(card(color = c), dark = true).single().contains(".color.dark: contrast"))
    }

    @Test fun customSurfaceIsMeasured() {
        val w = warn(card(surface = teal, color = "\"#C0C0C0\""), dark = true).single()
        assertTrue(w, "contrast 3.3:1" in w)
    }

    @Test fun defaultScrimOverThePictureIsWhatTextIsMeasuredOver() {
        // The dark default scrim (black at 45%) darkens teal enough for #C0C0C0 to pass; nothing is measured on the picture.
        assertEquals(emptyList<String>(), warn(card(surface = teal, layers = pic, color = "\"#C0C0C0\""), dark = true))
    }

    @Test fun scrimNoneIsMeasuredAgainstTheCardSurface() {
        assertEquals(1, warn(card(surface = teal, layers = picNone, color = "\"#C0C0C0\""), dark = true).size)
    }

    @Test fun customScrimIsUsed() {
        val layers = ""","layers":[{"kind":"picture","src":"a.png","scrim":{"color":"#FFFFFF","opacity":0.9}},{"kind":"content"}]"""
        assertEquals(1, warn(card(surface = teal, layers = layers, color = "\"#C0C0C0\""), dark = true).size)
    }

    @Test fun dotsAndBarsNeedThreeToOne() {
        val w = warn(card(surface = teal, color = "\"#C0C0C0\"", node = "progress"), dark = true)
        assertEquals(emptyList<String>(), w) // 3.3:1 ≥ 3:1
        val low = warn(card(surface = teal, color = "\"#4A8F8F\"", node = "icon"), dark = true).single()
        assertTrue(low, "(3:1 recommended)" in low)
        assertTrue(low, "Use a colour that meets 3:1, or change the surface or a picture layer's scrim." in low)
        assertTrue(low, "on the card surface or scrim" in low)
        assertFalse("title-bar wording must not leak", "backdrop" in low)
    }

    @Test fun translucentCustomSurfaceNamesTheWorseWallpaper() {
        val s = ""","surface":{"color":"#0F6E6E","opacity":90}"""
        val w = warn(card(surface = s, color = "\"#4A8F8F\"", node = "icon"), dark = true).single()
        assertTrue(w, "(3:1 recommended)" in w)
        assertTrue(w, "Use a colour that meets 3:1, or make the surface more opaque." in w)
        assertTrue(w, "on the card surface over a light wallpaper" in w)
        assertFalse("opaque wording must not leak", "card surface or scrim" in w)
    }

    @Test fun opaqueCustomSurfaceKeepsTheEarlierWording() {
        val low = warn(card(surface = teal, color = "\"#4A8F8F\"", node = "icon"), dark = true).single()
        assertTrue(low, "on the card surface or scrim" in low)
        assertTrue(low, "or change the surface or a picture layer's scrim." in low)
        assertFalse(low, "wallpaper" in low)
    }

    @Test fun surfaceNoneIsNotMeasured() = assertEquals(emptyList<String>(), warn(card(surface = ""","surface":"none"""", color = "\"#2A2A2A\""), dark = true))

    @Test fun noCustomColourMeansNoWarning() {
        val s = CardFixtures.spec("""{"id":"w-x","type":"card","requires":6,"page":"home","x":0,"y":0,"w":4,"h":3,"layouts":{"4x3":[{"type":"text","text":"hi"}]}}""")
        assertEquals(emptyList<String>(), warn(s, true))
    }
}

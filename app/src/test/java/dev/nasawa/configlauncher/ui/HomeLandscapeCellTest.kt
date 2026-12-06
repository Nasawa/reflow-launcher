package dev.nasawa.configlauncher.ui

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.ConfigLauncherApp
import dev.nasawa.configlauncher.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * #466 (Archimedes' ruling, item 1): the cell size home reports to the widget size math comes from the landscape window
 * and the 4 × 5 grid, with the system bars but never the keyboard. Cells in landscape are measured from the real width
 * and height, so a pick sized against them is not sized against a portrait or keyboard-shrunk window.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w914dp-h411dp-land-420dpi")
class HomeLandscapeCellTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val seed = HomeScreenSeed.rule(
        pageItems = listOf(HomeScreenSeed.app("a-a", "AppA", 0, 0, HomeScreenSeed.ABSENT)),
        hostedProvider = true,
    )
    @get:Rule val chain: RuleChain = RuleChain.outerRule(seed).around(compose)

    private fun insets(imePx: Int) {
        val v = compose.onRoot().fetchSemanticsNode().root as android.view.View
        compose.runOnUiThread {
            val w = WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.systemBars(), Insets.of(0, 66, 0, 63))
                .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, imePx))
                .setVisible(WindowInsetsCompat.Type.ime(), imePx > 0)
                .build().toWindowInsets() as android.view.WindowInsets
            v.rootView.dispatchApplyWindowInsets(w)
        }
        compose.waitForIdle()
    }

    @Test fun landscapeCellsComeFromTheLandscapeWindowAndIgnoreTheKeyboard() {
        compose.waitForIdle()
        val rt = (compose.activity.application as ConfigLauncherApp).widgets
        insets(0)
        val (cw, ch) = rt.cellDp!!
        assertTrue("four columns of the landscape window, not a portrait one (cell $cw × $ch)", cw * 4 <= 914f && cw > 60f)
        assertTrue("five rows of the landscape height (cell $cw × $ch)", ch * 5 <= 411f)
        assertTrue("cells stay at most 1.25 × as wide as tall (cell $cw × $ch)", cw <= ch * 1.25f + 1f)
        insets(450)
        val (cw2, ch2) = rt.cellDp!!
        assertEquals("an open keyboard does not change the cell width", cw, cw2, 0.01f)
        assertEquals("an open keyboard does not change the cell height", ch, ch2, 0.01f)
        assertNotNull(rt.picks(dev.nasawa.configlauncher.model.Grid(4, 5)))
    }
}

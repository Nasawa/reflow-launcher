package dev.nasawa.configlauncher.ui

import android.app.Activity
import android.graphics.Rect

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.window.layout.WindowMetrics
import androidx.window.layout.WindowMetricsCalculator
import androidx.window.layout.WindowMetricsCalculatorDecorator
import dev.nasawa.configlauncher.ConfigLauncherApp
import dev.nasawa.configlauncher.hosted.HostedWidgets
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

    /**
     * #466 item 1: the 5 × 2 minimum on a 250 × 56 dp provider is not from the drawn home cells
     * (those are ~90 × 72). It comes from `PageGrid` feeding `BoxWithConstraints` after the
     * activity window itself has been shrink-wrapped by the IME (`SOFT_INPUT_ADJUST_RESIZE` on
     * API 29, where IME insets are often 0). Cells must stay those of the un-shrunk window, so
     * the provider stays 3 × 1.
     */
    @Test fun landscapeCellsIgnoreAnImeResizedWindow() {
        compose.waitForIdle()
        val rt = (compose.activity.application as ConfigLauncherApp).widgets
        insets(0)
        val (cw, ch) = rt.cellDp!!
        assertTrue("baseline cells are the large landscape ones (cell $cw × $ch)", cw > 80f && ch > 60f)
        assertEquals(3 to 1, HostedWidgets.cells(250f, cw) to HostedWidgets.cells(56f, ch))
        val d = compose.activity.resources.displayMetrics.density
        val decor = compose.activity.window.decorView
        val fullH = decor.height
        val shrinkPx = (160 * d).toInt()
        val shrunkH = (fullH - shrinkPx).coerceAtLeast((200 * d).toInt())
        // Robolectric's maximum WindowMetrics follow the activity window; a real device keeps the
        // un-shrunk maximum. Freeze it at the pre-shrink bounds so the test pins the production path.
        val activity = compose.activity
        val before = WindowMetricsCalculator.getOrCreate().computeMaximumWindowMetrics(activity)
        val maxBounds = Rect(before.bounds)
        val maxDensity = before.density
        WindowMetricsCalculator.overrideDecorator(object : WindowMetricsCalculatorDecorator {
            override fun decorate(calculator: WindowMetricsCalculator) = object : WindowMetricsCalculator {
                override fun computeCurrentWindowMetrics(a: Activity) = calculator.computeCurrentWindowMetrics(a)
                override fun computeMaximumWindowMetrics(a: Activity) = WindowMetrics(maxBounds, maxDensity)
            }
        })
        try {
            compose.runOnUiThread {
                activity.window.setLayout(decor.width, shrunkH)
                val content = activity.findViewById<android.view.View>(android.R.id.content)
                content?.layoutParams = content.layoutParams.apply { height = shrunkH }
                content?.requestLayout()
            }
            compose.waitForIdle()
            val windowH = activity.window.decorView.height
            assertTrue("test setup: the window must actually shrink (now $windowH, was $fullH, target $shrunkH)", windowH < fullH - 8)
            // Re-apply the system bars so the pager slot still has the same chrome as the un-shrunk
            // window; setLayout alone can drop the insets and make the slot look taller than it is.
            insets(0)
            val (cw2, ch2) = rt.cellDp!!
            assertEquals("an IME-resized window does not change the cell width", cw, cw2, 0.01f)
            assertEquals("an IME-resized window does not change the cell height", ch, ch2, 0.01f)
            assertEquals(
                "a 250×56 shortcuts provider stays 3×1, not a 5×2 minimum from the shrunken window",
                3 to 1,
                HostedWidgets.cells(250f, cw2) to HostedWidgets.cells(56f, ch2),
            )
        } finally {
            WindowMetricsCalculator.reset()
        }
    }
}

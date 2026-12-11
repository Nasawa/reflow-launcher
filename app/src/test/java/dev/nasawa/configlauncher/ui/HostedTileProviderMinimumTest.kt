package dev.nasawa.configlauncher.ui

import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.ConfigLauncherApp
import dev.nasawa.configlauncher.MainActivity
import dev.nasawa.configlauncher.hosted.LongPressHostView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Grace #476 A7: HomeScreen hands the provider's minimum to HomeGeometry.widgetHostSizeDp, so a hosted widget is drawn
 * at least as large as the provider's minimum in dp (never beyond its cells). A 2 x 2 widget is drawn at most 240 dp wide
 * by the visual cap; this provider asks for 300 x 100 dp, so the drawn width is 300 dp. If HomeScreen stopped passing the
 * minimum, the tile would be the 240 dp visual cap. Density 420 dpi (2.625): 300 dp = 788 px, 100 dp = 263 px.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w914dp-h411dp-land-420dpi")
class HostedTileProviderMinimumTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val seed = HomeScreenSeed.rule(
        pageItems = listOf(HomeScreenSeed.app("a-a", "AppA", 0, 0, HomeScreenSeed.ABSENT)),
        hostedProvider = true, boundWidget = "w-gal" to 7,
        extraElements = listOf(HomeScreenSeed.widget("w-gal", 2, 2)),
        providerMinPx = 788 to 263,
    )
    @get:Rule val chain: RuleChain = RuleChain.outerRule(seed).around(compose)

    private fun hostView(): LongPressHostView? {
        fun find(v: View): LongPressHostView? =
            if (v is LongPressHostView) v
            else (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
        return find(compose.activity.window.decorView)
    }

    @Test fun theDrawnHostedTileIsAtLeastTheProvidersMinimum() {
        compose.waitForIdle()
        val host = hostView()
        assertNotNull("the bound widget's view is on home", host)
        val d = compose.activity.resources.displayMetrics.density
        val rt = (compose.activity.application as ConfigLauncherApp).widgets
        val (cw, ch) = rt.cellDp!!
        val (minW, minH) = rt.providerMinDp("com.example.gallery", "com.example.gallery.GalleryWidget")
        assertEquals("test setup: the provider minimum is 300 x 100 dp", 300f, minW, 0.5f)
        assertEquals("test setup: the provider minimum is 300 x 100 dp", 100f, minH, 0.5f)
        val (wantW, wantH) = HomeGeometry.widgetHostSizeDp(2, 2, cw, ch, minW, minH)
        assertEquals("test setup: 300 dp is above the 240 dp visual cap and within the span", 300f, wantW, 0.5f)
        assertEquals("drawn width = the provider's minimum, not the 240 dp visual cap", wantW, host!!.width / d, 1f)
        assertEquals("drawn height", wantH, host.height / d, 1f)
    }
}

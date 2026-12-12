package dev.nasawa.configlauncher.ui


import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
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

    private val bar = kotlinx.serialization.json.Json.parseToJsonElement(
        """{"id":"t-main","type":"titleBar","anchor":"top","content":{"slots":{"start":"{page}","center":"{page}","end":"{page}"}},"style":{"size":"large","color":"light"}}"""
    ) as kotlinx.serialization.json.JsonObject
    private val seed = HomeScreenSeed.rule(
        pageItems = listOf(HomeScreenSeed.app("a-a", "AppA", 0, 0, HomeScreenSeed.ABSENT)),
        hostedProvider = true,
        extraElements = listOf(bar),
    )
    @get:Rule val chain: RuleChain = RuleChain.outerRule(seed).around(compose)

    private fun insets(imePx: Int, left: Int = 0, right: Int = 0) {
        val v = compose.onRoot().fetchSemanticsNode().root as android.view.View
        compose.runOnUiThread {
            val w = WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.systemBars(), Insets.of(left, 66, right, 63))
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
        // #466 (Grace #473 nit): an exact bound instead of `cw > ch`: the cell width is the page column ÷ 4 columns.
        // Landscape with the rail: the page column is the 914 dp window minus the 80 dp rail (the system bars are top
        // and bottom here).
        val pageColumnW = 914f - HomeGeometry.railWidthDp(0f)
        assertEquals("cell width = page column ÷ 4 columns", pageColumnW / 4f, cw, 0.5f)
        insets(450)
        val (cw2, ch2) = rt.cellDp!!
        assertEquals("an open keyboard does not change the cell width", cw, cw2, 0.01f)
        assertEquals("an open keyboard does not change the cell height", ch, ch2, 0.01f)
        assertNotNull(rt.picks(dev.nasawa.configlauncher.model.Grid(4, 5)))
    }

    /** Shrinks the activity window the way `SOFT_INPUT_ADJUST_RESIZE` does, and sets the window's soft-input mode. */
    private fun shrinkWindow(softInputMode: Int): Pair<Int, Int> {
        val activity = compose.activity
        val d = activity.resources.displayMetrics.density
        val decor = activity.window.decorView
        val fullH = decor.height
        val shrunkH = (fullH - (160 * d).toInt()).coerceAtLeast((200 * d).toInt())
        compose.runOnUiThread {
            activity.window.setSoftInputMode(softInputMode)
            activity.window.setLayout(decor.width, shrunkH)
            val content = activity.findViewById<android.view.View>(android.R.id.content)
            content?.layoutParams = content.layoutParams.apply { height = shrunkH }
            content?.requestLayout()
        }
        compose.waitForIdle()
        return fullH to activity.window.decorView.height
    }

    /**
     * #466 item 1: a fullscreen window shrink-wrapped by the keyboard (`adjust=resize`, keyboard visible) must not
     * shrink the cell metrics. Robolectric's maximum and current WindowMetrics both stay at the full size when the
     * activity window is resized (debug: max and current 1078 px while the decor is 658 px), so this drives a real
     * resized activity window without freezing any metrics: the production path reads the decor height as current.
     */
    @Test fun landscapeCellsIgnoreAnImeResizedWindow() {
        compose.waitForIdle()
        val rt = (compose.activity.application as ConfigLauncherApp).widgets
        insets(0)
        val (cw, ch) = rt.cellDp!!
        assertTrue("baseline cells are the large landscape ones (cell $cw × $ch)", cw > 80f && ch > 60f)
        assertEquals(2 to 1, HostedWidgets.cells(250f, cw) to HostedWidgets.cells(56f, ch))
        val (fullH, windowH) = shrinkWindow(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        assertTrue("test setup: the window must actually shrink (now $windowH, was $fullH)", windowH < fullH - 8)
        // Re-apply the system bars with the IME inset at 0 (ruling item 1: the window shrinks while the keyboard
        // inset reads 0); setLayout alone can drop the insets. Reintroducing a keyboard-visible condition fails here.
        insets(0)
        val (cw2, ch2) = rt.cellDp!!
        assertEquals("an IME-resized window does not change the cell width", cw, cw2, 0.01f)
        assertEquals("an IME-resized window does not change the cell height", ch, ch2, 0.01f)
        assertEquals(
            "a 250×56 shortcuts provider stays 2×1 when the window is shrink-wrapped",
            2 to 1,
            HostedWidgets.cells(250f, cw2) to HostedWidgets.cells(56f, ch2),
        )
    }

    /**
     * #466 (Grace round 2): in split-screen / freeform the pane is legitimately shorter than the display, so a shorter
     * window gets no add-back there, even with the keyboard up and `adjust=resize`. Same for a fullscreen window whose
     * soft-input mode is `adjust=pan` (the API 29 A51-profile device) — it does not shrink for the keyboard.
     */
    @Test fun landscapeCellsGetNoAddBackInMultiWindowOrWithAdjustPan() {
        compose.waitForIdle()
        val rt = (compose.activity.application as ConfigLauncherApp).widgets
        insets(0)
        val (cw, ch) = rt.cellDp!!
        org.robolectric.Shadows.shadowOf(compose.activity).setInMultiWindowMode(true)
        val (fullH, windowH) = shrinkWindow(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        assertTrue("test setup: the window must actually shrink (now $windowH, was $fullH)", windowH < fullH - 8)
        insets(fullH - windowH)
        val (mw, mh) = rt.cellDp!!
        assertTrue("multi-window: the shorter pane is used as measured (cell $mw × $mh, full $cw × $ch)", mh < ch - 1f)
        org.robolectric.Shadows.shadowOf(compose.activity).setInMultiWindowMode(false)
        compose.runOnUiThread { compose.activity.window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN) }
        compose.waitForIdle()
        insets(fullH - windowH)
        val (pw, ph) = rt.cellDp!!
        assertTrue("adjust=pan: no add-back (cell $pw × $ph, full $cw × $ch)", ph < ch - 1f)
    }

    /**
     * #466 follow-up (Archimedes): the title-bar chrome width follows the grid pitch (columns × cell pitch), not
     * columns × 144 dp. Landscape with the rail: the page column is the 914 dp window minus the 80 dp rail, and the
     * pitch fills it, so the chrome (`contentWidthInner`) is the whole page column, not 4 × 144 = 576 dp.
     */
    @Test fun titleBarChromeWidthFollowsTheGridPitch() {
        compose.waitForIdle()
        insets(0)
        val chrome = compose.onAllNodes(androidx.compose.ui.test.hasTestTag("contentWidthInner")).fetchSemanticsNodes()
        assertTrue("the chrome is composed", chrome.isNotEmpty())
        val d = compose.activity.resources.displayMetrics.density
        val pageColumnW = 914f - HomeGeometry.railWidthDp(0f)
        for (n in chrome) {
            // The laid-out size: in this fixture the title-bar chrome has zero bounds in the root (nothing drawn in it).
            val w = n.size.width / d
            println("QA466CHROME chrome=$w pageColumn=$pageColumnW")
            assertEquals("chrome width = columns × cell pitch = the page column", pageColumnW, w, 1f)
        }
    }

    /**
     * #482 item 1: the chrome width comes from the measured pager slot (the page column inside the rail and the side insets),
     * not from `LocalConfiguration.screenWidthDp`. With non-zero side insets and the rail the chrome (`contentWidthInner`) is
     * exactly the width the grid reports to the widget size math (columns × cell width), and it moves with the insets.
     */
    @Test fun titleBarChromeWidthIsTheMeasuredPagerSlotWithSideInsetsAndRail() {
        compose.waitForIdle()
        val rt = (compose.activity.application as ConfigLauncherApp).widgets
        val d = compose.activity.resources.displayMetrics.density
        for ((left, right) in listOf(0 to 0, 40 to 40, 90 to 20)) {
            insets(0, left, right)
            val (cw, _) = rt.cellDp!!
            val slotW = cw * 4f
            val expected = 914f - HomeGeometry.railWidthDp(0f) - (left + right) / d
            assertEquals("the pager slot is the window minus the rail and the side insets ($left, $right)", expected, slotW, 1f)
            val chrome = compose.onAllNodes(androidx.compose.ui.test.hasTestTag("contentWidthInner")).fetchSemanticsNodes()
            assertTrue("the chrome is composed", chrome.isNotEmpty())
            for (n in chrome) assertEquals("chrome width = the measured pager slot ($left, $right)", slotW, n.size.width / d, 1f)
        }
    }

    /**
     * #482 item 1: the chrome must not be derived from `LocalConfiguration.screenWidthDp`. A configuration whose width
     * differs from the window the page column is laid out in (a device whose reported screen width excludes bars or a
     * cutout the insets then remove again) used to move the chrome off the grid. Here the configuration is told 834 dp
     * while the window and its page column stay 914 dp − rail: the chrome still equals the measured pager slot.
     */
    @Test fun titleBarChromeWidthIgnoresTheConfigurationWidth() {
        compose.waitForIdle()
        val rt = (compose.activity.application as ConfigLauncherApp).widgets
        val d = compose.activity.resources.displayMetrics.density
        insets(0, 33, 33)
        val slotW = rt.cellDp!!.first * 4f
        val skewed = android.content.res.Configuration(compose.activity.resources.configuration).apply { screenWidthDp = 834 }
        val v = compose.onRoot().fetchSemanticsNode().root as android.view.View
        compose.runOnUiThread { v.dispatchConfigurationChanged(skewed) }
        compose.waitForIdle()
        val chrome = compose.onAllNodes(androidx.compose.ui.test.hasTestTag("contentWidthInner")).fetchSemanticsNodes()
        assertTrue("the chrome is composed", chrome.isNotEmpty())
        for (n in chrome) assertEquals("chrome width = the measured pager slot, whatever the configuration says", slotW, n.size.width / d, 1f)
    }
}

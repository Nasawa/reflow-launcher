package dev.nasawa.configlauncher.ui

import android.appwidget.AppWidgetProviderInfo
import android.view.View
import android.view.WindowInsets
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performTextInput
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.hosted.WidgetRuntime.Pick
import dev.nasawa.configlauncher.model.RecipeEdits
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * #466 (ruling item 5): in landscape with the search keyboard up, the picker leaves out its title row and its section
 * headers so at least one full 48 dp result row shows above the keyboard. Everywhere else (landscape with the keyboard
 * closed, portrait with the keyboard up) the title row and the headers stay.
 *
 * Grace's #473 review (6275196616): the header-condition mutants H2 (hide whenever the keyboard is up), H3 (hide in
 * landscape always), H4 (`landscape || ime`) and H6 (always show the per-app group header) survived, so the negatives
 * below pin each orientation × keyboard combination, for the title row, the recipe header and the per-app header.
 *
 * The keyboard-up cases run on SDK 30, 33 and 35 only: Robolectric on API 29 does not deliver dispatched IME insets or
 * the IME-visible flag to the Compose dialog (a probe showed inset 0 and visible=false after dispatching both).
 */
@RunWith(AndroidJUnit4::class)
class WidgetPickerHeaderImeTest {
    @get:Rule val compose = createComposeRule()

    private val info = AppWidgetProviderInfo()
    private val picks = (1..6).map { Pick("p.app$it", "p.app$it.W", "Clock widget $it", "App ${it.toString().padStart(2, '0')}", 3, 1, info) }
    private var density = 1f

    private fun show(recipes: List<RecipeEdits.Recipe> = RecipeEdits.ALL) {
        compose.setContent {
            density = LocalDensity.current.density
            WidgetPicker(picks, onPick = {}, onAppInfo = {}, onDismiss = {}, recipes = recipes)
        }
        compose.waitForIdle()
    }

    /** Dispatches IME insets to the dialog; [visible] is the platform's IME-visible flag, which can differ from the size. */
    private fun ime(px: Int, visible: Boolean = px > 0) {
        val dialog = compose.onNode(isDialog()).fetchSemanticsNode()
        val view = dialog.root as View
        compose.runOnUiThread {
            val w = WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, px))
                .setVisible(WindowInsetsCompat.Type.ime(), visible)
                .build().toWindowInsets() as WindowInsets
            view.rootView.dispatchApplyWindowInsets(w)
        }
        compose.waitForIdle()
    }

    private fun bounds(text: String): Rect? =
        compose.onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes().firstOrNull()?.boundsInRoot

    /** The clickable result row that contains [text] (the row's own bounds, padding included). */
    private fun rowBounds(text: String): Rect? =
        compose.onAllNodes(hasText(text) and androidx.compose.ui.test.hasClickAction(), useUnmergedTree = false)
            .fetchSemanticsNodes().firstOrNull()?.boundsInRoot

    private fun keyboardTop(imePx: Int): Float {
        val view = compose.onNode(isDialog()).fetchSemanticsNode().root as View
        return (view.rootView.height - imePx).toFloat()
    }

    /**
     * [recipeHeader] / [groupHeader]: whether the `Reflow Launcher` recipe header and the first per-app header (`App 01`)
     * are expected. The group-header case uses no recipes, so the per-app header is the first list item and composed.
     */
    private fun assertChrome(title: Boolean, recipeHeader: Boolean, groupHeader: Boolean, case: String) {
        for ((text, present) in listOf("Widgets" to title, "Close" to title, "Reflow Launcher" to recipeHeader, "App 01" to groupHeader)) {
            val b = bounds(text)
            if (present) assertTrue("$case: '$text' is shown (bounds $b)", b != null && b.height > 0f)
            else assertNull("$case: '$text' is left out", b)
        }
    }

    /** Landscape, keyboard up (584 px, the A51 landscape Samsung keyboard): title row and headers gone, a full 48 dp row above the keyboard. */
    @Test @Config(sdk = [30, 33, 35], qualifiers = "w914dp-h411dp-land-420dpi")
    fun landscapeKeyboardUpCollapsesTitleAndHeadersAndShowsAFull48dpRow() {
        show()
        compose.onNode(hasSetTextAction()).performTextInput("clock")
        compose.waitForIdle()
        ime(584)
        val top = keyboardTop(584)
        assertChrome(title = false, recipeHeader = false, groupHeader = false, case = "landscape, keyboard up")
        val row = rowBounds("Clock and date")
        println("QA466F landscape+IME row=$row keyboardTop=$top density=$density")
        assertNotNull("the first result row exists", row)
        val visible = minOf(row!!.bottom, top) - row.top
        assertTrue(
            "a full 48 dp result row is visible above the keyboard (row $row, keyboard top $top, visible ${visible / density} dp)",
            row.top < top && visible >= 48f * density - 1f,
        )
    }

    /** Grace H3 / H4: landscape with the keyboard closed keeps the title row and the recipe header. */
    @Test @Config(sdk = [29, 33, 35], qualifiers = "w914dp-h411dp-land-420dpi")
    fun landscapeKeyboardClosedKeepsTitleAndRecipeHeader() {
        show()
        ime(0)
        assertChrome(title = true, recipeHeader = true, groupHeader = false, case = "landscape, keyboard closed")
    }

    /** Grace H3 / H4 / H6: landscape with the keyboard closed keeps the title row and the first per-app header. */
    @Test @Config(sdk = [29, 33, 35], qualifiers = "w914dp-h411dp-land-420dpi")
    fun landscapeKeyboardClosedKeepsThePerAppGroupHeader() {
        show(recipes = emptyList())
        ime(0)
        assertChrome(title = true, recipeHeader = false, groupHeader = true, case = "landscape, keyboard closed, no recipes")
    }

    /** Grace H2 / H4: portrait with the keyboard up keeps the title row and the recipe header. */
    @Test @Config(sdk = [29, 33, 35], qualifiers = "w411dp-h914dp-port-420dpi")
    fun portraitKeyboardUpKeepsTitleAndRecipeHeader() {
        show()
        compose.onNode(hasSetTextAction()).performTextInput("clock")
        compose.waitForIdle()
        ime(900)
        assertChrome(title = true, recipeHeader = true, groupHeader = true, case = "portrait, keyboard up")
    }

    /** Grace H2 / H4 / H6: portrait with the keyboard up keeps the title row and the per-app group headers. */
    @Test @Config(sdk = [29, 33, 35], qualifiers = "w411dp-h914dp-port-420dpi")
    fun portraitKeyboardUpKeepsThePerAppGroupHeader() {
        show(recipes = emptyList())
        compose.onNode(hasSetTextAction()).performClick()
        compose.waitForIdle()
        ime(900)
        assertChrome(title = true, recipeHeader = false, groupHeader = true, case = "portrait, keyboard up, no recipes")
    }

    /** Portrait, keyboard closed: unchanged. */
    @Test @Config(sdk = [33], qualifiers = "w411dp-h914dp-port-420dpi")
    fun portraitKeyboardClosedKeepsTitleAndHeaders() {
        show()
        assertChrome(title = true, recipeHeader = true, groupHeader = true, case = "portrait, keyboard closed")
    }

    /**
     * Robustness (Grace): the IME inset reads 0 but the platform reports the IME visible. Landscape still collapses the
     * title row and the recipe header.
     */
    @Test @Config(sdk = [30, 33, 35], qualifiers = "w914dp-h411dp-land-420dpi")
    fun landscapeImeVisibleWithZeroInsetCollapsesTitleAndRecipeHeader() {
        show()
        ime(0, visible = true)
        assertChrome(title = false, recipeHeader = false, groupHeader = false, case = "landscape, IME visible flag with a 0 inset")
    }

    /** Grace H6: the per-app group header is hidden together with the recipe header (landscape, IME visible, 0 inset). */
    @Test @Config(sdk = [30, 33, 35], qualifiers = "w914dp-h411dp-land-420dpi")
    fun landscapeKeyboardUpHidesThePerAppGroupHeader() {
        show(recipes = emptyList())
        ime(584)
        assertChrome(title = false, recipeHeader = false, groupHeader = false, case = "landscape, keyboard up, no recipes")
    }

    /**
     * Grace #476 K2: the keyboard condition is "inset above 0 OR the platform reports the IME visible". Every other
     * keyboard-up test sets both, so a condition that read only the visible flag passed. Here the inset is above 0 and the
     * flag is false (a window that is resized or panned for the keyboard): landscape still collapses.
     */
    @Test @Config(sdk = [30, 33, 35], qualifiers = "w914dp-h411dp-land-420dpi")
    fun landscapeImeInsetAboveZeroWithTheVisibleFlagFalseCollapsesTitleAndHeaders() {
        show()
        ime(584, visible = false)
        assertChrome(title = false, recipeHeader = false, groupHeader = false, case = "landscape, IME inset 584 px, visible flag false")
    }
}

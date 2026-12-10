package dev.nasawa.configlauncher.ui

import android.appwidget.AppWidgetProviderInfo
import android.view.View
import android.view.WindowInsets
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextInput
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.hosted.WidgetRuntime.Pick
import dev.nasawa.configlauncher.model.RecipeEdits
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * #466 (ruling item 5, Claw's A51 recheck): in landscape with the search keyboard up, only a strip about one row high of
 * the picker list fits above the keyboard, and the sticky section header covers that strip, so no result is visible.
 * At least one result row must be visible (displayed, inside the list, not overlapped by a header).
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [33, 35], qualifiers = "w914dp-h411dp-land-420dpi")
class WidgetPickerHeaderImeTest {
    @get:Rule val compose = createComposeRule()

    private val info = AppWidgetProviderInfo()
    private val picks = (1..6).map { Pick("p.app$it", "p.app$it.W", "Clock widget $it", "App ${it.toString().padStart(2, '0')}", 3, 1, info) }

    private fun ime(px: Int) {
        val dialog = compose.onNode(isDialog()).fetchSemanticsNode()
        val view = dialog.root as View
        compose.runOnUiThread {
            val w = WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, px))
                .setVisible(WindowInsetsCompat.Type.ime(), px > 0)
                .build().toWindowInsets() as WindowInsets
            view.rootView.dispatchApplyWindowInsets(w)
        }
        compose.waitForIdle()
    }

    private fun bounds(text: String): Rect? {
        val nodes = compose.onAllNodes(androidx.compose.ui.test.hasText(text), useUnmergedTree = true).fetchSemanticsNodes()
        return nodes.firstOrNull()?.boundsInRoot
    }

    @Test fun aResultRowIsVisibleAboveTheKeyboardInLandscape() {
        compose.setContent {
            WidgetPicker(picks, onPick = {}, onAppInfo = {}, onDismiss = {}, recipes = RecipeEdits.ALL)
        }
        compose.waitForIdle()
        compose.onNode(hasSetTextAction()).performTextInput("clock")
        compose.waitForIdle()
        // Samsung keyboard in landscape on the A51: ~584 px at 420 dpi.
        ime(584)
        val dialog = compose.onNode(isDialog()).fetchSemanticsNode()
        val view = dialog.root as View
        val keyboardTop = (view.rootView.height - 584).toFloat()

        val header = bounds("Reflow Launcher")
        val row = bounds("Clock and date")
        println("QA466 header=$header row=$row keyboardTop=$keyboardTop")
        assertTrue("the first result row exists", row != null)
        assertTrue(
            "the first result row is above the keyboard (row $row, keyboard top $keyboardTop)",
            row!!.height > 0f && row.bottom <= keyboardTop + 1f,
        )
        if (header != null) {
            val overlap = minOf(header.bottom, row.bottom) - maxOf(header.top, row.top)
            assertTrue("the section header does not cover the first result row (header $header, row $row)", overlap <= 1f)
        }
    }
}

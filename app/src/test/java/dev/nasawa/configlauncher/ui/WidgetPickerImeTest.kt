package dev.nasawa.configlauncher.ui

import android.appwidget.AppWidgetProviderInfo
import android.view.View
import android.view.WindowInsets
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.hosted.WidgetRuntime.Pick
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * #466: in landscape the picker's search keyboard covered the list. The picker sheet makes room for the IME (only the home
 * grid's cell metrics ignore it, #454): the list ends above the keyboard so a result stays tappable.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [33, 35], qualifiers = "w914dp-h411dp-land-420dpi")
class WidgetPickerImeTest {
    @get:Rule val compose = createComposeRule()

    private val info = AppWidgetProviderInfo()
    private val picks = (1..30).map { Pick("p.app$it", "p.app$it.W", "Widget $it", "App ${it.toString().padStart(2, '0')}", 3, 1, info) }

    @Test fun theListEndsAboveAnOpenKeyboard() {
        compose.setContent { WidgetPicker(picks, onPick = {}, onAppInfo = {}, onDismiss = {}) }
        compose.waitForIdle()
        val dialog = compose.onNode(isDialog()).fetchSemanticsNode()
        val view = dialog.root as View
        val imePx = 450
        compose.runOnUiThread {
            val w = WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, imePx))
                .setVisible(WindowInsetsCompat.Type.ime(), true)
                .build().toWindowInsets() as WindowInsets
            view.rootView.dispatchApplyWindowInsets(w)
        }
        compose.waitForIdle()
        val windowH = view.rootView.height
        val list = compose.onNode(hasScrollAction()).fetchSemanticsNode()
        assertTrue("the picker has a list", list.boundsInRoot.height > 0f)
        val bottom = list.boundsInWindow.bottom
        assertTrue("the list bottom ($bottom) is above the keyboard top (${windowH - imePx}, window $windowH)", bottom <= windowH - imePx + 1f)
        // #466 follow-up (Archimedes): in landscape with the keyboard up the title row is left out too, so a full 48 dp
        // result row fits above the keyboard. (Was `assertExists` before that change.)
        compose.onNodeWithText("Widgets").assertDoesNotExist()
    }
}

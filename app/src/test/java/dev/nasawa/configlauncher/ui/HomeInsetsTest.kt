package dev.nasawa.configlauncher.ui

import android.view.View
import android.view.WindowInsets
import androidx.compose.foundation.layout.WindowInsets as ComposeInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.systemBars
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * #454: the home screen's grid cell metrics must not follow the keyboard. The insets it measures against keep the
 * system bars and cutout but never the IME, so an open keyboard cannot shrink a cell (and with it a widget's size
 * range, the Resize steppers or the size check).
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class HomeInsetsTest {
    @get:Rule val compose = createComposeRule()

    @Test fun anOpenKeyboardDoesNotChangeTheHomeDrawingInsets() {
        var view: View? = null
        var home = -1; var ime = -1; var bars = -1
        compose.setContent {
            view = LocalView.current
            val d = LocalDensity.current
            home = homeDrawingInsets.getBottom(d); ime = ComposeInsets.ime.getBottom(d); bars = ComposeInsets.systemBars.getBottom(d)
        }
        compose.waitForIdle()
        val closed = home
        val v = view!!
        compose.runOnUiThread {
            val w = WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.systemBars(), Insets.of(0, 0, 0, 48))
                .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, 640))
                .setVisible(WindowInsetsCompat.Type.ime(), true)
                .build().toWindowInsets() as WindowInsets
            v.rootView.dispatchApplyWindowInsets(w)
        }
        compose.waitForIdle()
        assertTrue("the test really opened the keyboard (ime=$ime)", ime >= 640)
        assertEquals("the system bar inset is kept (bars=$bars)", 48, bars)
        assertTrue("home bottom inset is the bars, not the IME (home=$home)", home in 0..48)
    }
}

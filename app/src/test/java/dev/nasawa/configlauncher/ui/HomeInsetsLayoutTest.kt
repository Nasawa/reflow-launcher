package dev.nasawa.configlauncher.ui

import android.view.View
import android.view.WindowInsets
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
/**
 * #454 (Grace's #462 host probe): the real HomeScreen's grid cells must not move when an IME inset is dispatched.
 * HomeInsetsTest only reads `homeDrawingInsets`; this fails if HomeScreen goes back to `safeDrawing`.
 */
class HomeInsetsLayoutTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val seed = HomeScreenSeed.rule(pageItems = listOf(
        HomeScreenSeed.app("a-a", "AppA", 0, 2, HomeScreenSeed.ABSENT), HomeScreenSeed.app("a-b", "AppB", 3, 4, HomeScreenSeed.ABSENT)))
    @get:Rule val chain: RuleChain = RuleChain.outerRule(seed).around(compose)

    private fun bounds(label: String): String {
        val n = compose.onAllNodes(SemanticsMatcher("has $label") { n ->
            (n.config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true) ||
                (n.config.getOrNull(SemanticsProperties.ContentDescription)?.any { it.contains(label) } == true) }, useUnmergedTree = true)
            .fetchSemanticsNodes().first()
        return n.boundsInRoot.toString()
    }

    @Test fun cellsDoNotMoveWhenTheKeyboardOpens() {
        compose.waitForIdle()
        var view: View? = null
        compose.runOnUiThread { view = compose.activity.window.decorView }
        fun dispatch(ime: Boolean) = compose.runOnUiThread {
            val b = WindowInsetsCompat.Builder().setInsets(WindowInsetsCompat.Type.systemBars(), Insets.of(0, 0, 0, 48))
            if (ime) b.setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, 640)).setVisible(WindowInsetsCompat.Type.ime(), true)
            view!!.dispatchApplyWindowInsets(b.build().toWindowInsets() as WindowInsets)
        }
        dispatch(false); compose.waitForIdle()
        val before = listOf(bounds("AppA"), bounds("AppB"), bounds("Agent usage"))
        dispatch(true)
        compose.waitForIdle()
        val after = listOf(bounds("AppA"), bounds("AppB"), bounds("Agent usage"))
        assertEquals("icon and card bounds must not follow the keyboard", before, after)
    }
}

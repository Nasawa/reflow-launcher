package dev.nasawa.configlauncher.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** #440: what an icon or dock item gets from `tileKeys`: keyboard focus, and Enter / numpad Enter / centre to activate. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class TileKeysTest {
    @get:Rule val rule = createComposeRule()
    private var taps = 0
    private var longs = 0

    private fun show() {
        rule.setContent { HomeThemed(false) { Box(Modifier.size(64.dp).testTag("tile").tileKeys({ taps++ }, { longs++ })) } }
        rule.onNodeWithTag("tile").performSemanticsAction(SemanticsActions.RequestFocus)
        rule.waitForIdle()
    }

    @Test fun theTileIsKeyboardFocusable() {
        show()
        val cfg = rule.onNodeWithTag("tile").fetchSemanticsNode().config
        assertNotNull("has a focus state, so Tab can land on it", cfg.getOrNull(SemanticsProperties.Focused))
        assertEquals(true, cfg.getOrNull(SemanticsProperties.Focused))
        assertNotNull(cfg.getOrNull(SemanticsActions.RequestFocus))
    }

    @Test fun enterNumpadEnterAndCentreEachTapOnce() {
        show()
        for (k in listOf(Key.Enter, Key.NumPadEnter, Key.DirectionCenter)) rule.onNodeWithTag("tile").performKeyInput { pressKey(k) }
        assertEquals(3, taps)
        assertEquals(0, longs)
    }

    @Test fun otherKeysDoNothingAndPassThrough() {
        show()
        rule.onNodeWithTag("tile").performKeyInput { pressKey(Key.A); pressKey(Key.Spacebar) }
        assertEquals(0, taps + longs)
    }

    @Test fun aHeldEnterOpensTheSheetOnceAndDoesNotTap() {
        show()
        // Key repeats can't be injected through performKeyInput (a key already down), so send the raw events: down,
        // two repeats, up, as a keyboard that repeats held keys does.
        val view = rule.onNodeWithTag("tile").fetchSemanticsNode().root as android.view.View
        fun send(action: Int, repeat: Int, t: Long) =
            view.dispatchKeyEvent(android.view.KeyEvent(0L, t, action, android.view.KeyEvent.KEYCODE_ENTER, repeat))
        send(android.view.KeyEvent.ACTION_DOWN, 0, 0L)
        send(android.view.KeyEvent.ACTION_DOWN, 1, 500L)
        send(android.view.KeyEvent.ACTION_DOWN, 2, 550L)
        send(android.view.KeyEvent.ACTION_UP, 0, 600L)
        rule.waitForIdle()
        assertEquals(1, longs)
        assertEquals(0, taps)
    }
}

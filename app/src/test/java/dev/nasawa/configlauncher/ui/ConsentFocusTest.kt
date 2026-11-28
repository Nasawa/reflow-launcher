package dev.nasawa.configlauncher.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.consent.ConsentUi
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * #380: the consent sheet's title and the Forget dialog's Cancel ask for focus once, after the first frame (the same
 * as the link sheet), not after a timed delay. The clock here is the test's own (`mainClock`), never the real one: with
 * auto-advance off, a 100 ms delay has not run after two frames, a one-frame wait has.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w320dp-h711dp-xhdpi")
class ConsentFocusTest {
    @get:Rule val rule = createComposeRule()

    private val prompt = ConsentUi.Prompt("w-1", "Weather", null, false, null, listOf(ConsentUi.Line(ConsentUi.Line.Kind.ShowFile, "weather.json", isNew = true)))

    private fun frames(n: Int) { repeat(n) { rule.mainClock.advanceTimeByFrame() }; rule.waitForIdle() }

    @Test fun consentSheetTitleHasFocusAfterTheFirstFramesNotAfterADelay() {
        rule.mainClock.autoAdvance = false
        rule.setContent { MaterialTheme { ConsentSheet(prompt, { it }, onAllow = {}, onDismiss = {}) } }
        frames(4) // well under 100 ms of the test clock
        rule.onNodeWithText("Allow \"Weather\"?").assertIsFocused()
    }

    // JVM limit: under Robolectric the dialog window already puts initial focus on its first button (Cancel), so this
    // passes even without the LaunchedEffect (mutation-checked). It guards the outcome (Cancel, not Forget, has focus);
    // the touch-mode timing of the effect itself is an emulator check.
    @Test fun forgetDialogCancelHasFocusAfterTheFirstFrames() {
        rule.mainClock.autoAdvance = false
        rule.setContent { MaterialTheme { ForgetDialog("Weather", onForget = {}, onCancel = {}) } }
        frames(4)
        rule.onNodeWithText("Cancel").assertIsFocused()
        rule.onNodeWithText("Forget").assertIsNotFocused()
    }
}

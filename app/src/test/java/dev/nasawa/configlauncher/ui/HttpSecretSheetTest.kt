package dev.nasawa.configlauncher.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.fetch.HttpSecretPrompts
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** #368 RW-8: the `Send "ha" unencrypted?` sheet (ux.md §17.13 `http_secret_*`): exact copy, Cancel focused first, callbacks. Made-up names. No clock. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w360dp-h740dp-xhdpi")
class HttpSecretSheetTest {
    @get:Rule val rule = createComposeRule()
    private var sent = 0; private var cancelled = 0
    private val prompt = HttpSecretPrompts.Prompt("agent", "ha", "http://ha.lan:8123")

    private fun show(fontScale: Float = 1f, p: HttpSecretPrompts.Prompt = prompt) {
        rule.setContent {
            val d = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(d.density, fontScale)) { MaterialTheme { HttpSecretSheet(p, { sent++ }, { cancelled++ }) } }
        }
        rule.waitForIdle()
    }

    @Test fun theSheetUsesTheSpecCopy() {
        show()
        rule.onNodeWithText("Send \"ha\" unencrypted?").assertIsDisplayed()
        rule.onNodeWithText("\"agent\" wants to send the secret \"ha\" to http://ha.lan:8123. The connection isn't private. Others on your network could see or change it. Only allow this if you trust this network. You're choosing a less secure connection.").assertIsDisplayed()
        rule.onNodeWithText("Send unencrypted").assertIsDisplayed()
        rule.onNodeWithText("Cancel").assertIsDisplayed()
    }

    @Test fun theDefaultPortIsNotShown() {
        show(p = HttpSecretPrompts.Prompt("agent", "ha", "http://ha.lan:80"))
        rule.onNode(hasText("to http://ha.lan. The connection", substring = true)).assertExists()
    }

    @Test fun cancelHasTheInitialFocusAndSendDoesNot() {
        show()
        rule.onNodeWithText("Cancel").assertIsFocused()
        rule.onNodeWithText("Send unencrypted").assertIsNotFocused()
    }

    @Test fun theButtonsCallBackAndOnlyTheirOwn() {
        show()
        rule.onNodeWithText("Cancel").performClick(); assertEquals(listOf(0, 1), listOf(sent, cancelled))
        rule.onNodeWithText("Send unencrypted").performClick(); assertEquals(listOf(1, 1), listOf(sent, cancelled))
    }

    @Test fun theTitleIsAHeadingAndTheFirstThingInTheSheet() {
        show()
        assertNotNull(rule.onNodeWithText("Send \"ha\" unencrypted?").fetchSemanticsNode().config.getOrNull(SemanticsProperties.Heading))
        val title = rule.onNodeWithText("Send \"ha\" unencrypted?").getUnclippedBoundsInRoot()
        for (t in listOf("wants to send the secret", "Cancel", "Send unencrypted"))
            assertTrue(t, title.top < rule.onNode(hasText(t, substring = true), useUnmergedTree = true).getUnclippedBoundsInRoot().top)
    }

    @Test fun atALargeFontEverythingIsStillThere() {
        show(fontScale = 2f)
        rule.onNodeWithText("Cancel").assertExists(); rule.onNodeWithText("Send unencrypted").assertExists()
        rule.onNodeWithText("Cancel").performClick(); assertEquals(1, cancelled)
    }

    @Test fun aLoopbackOriginGetsTheOnDeviceCopy() {
        // #535 item 2: loopback stays on this phone, so the body doesn't talk about "your network".
        show(p = HttpSecretPrompts.Prompt("agent", "ha", "http://127.0.0.1:8765"))
        rule.onNodeWithText(""""agent" wants to send the secret "ha" to http://127.0.0.1:8765. The connection isn't encrypted, but it stays on this phone. Only allow this if you trust the app or service on this phone that answers there.""").assertIsDisplayed()
        rule.onNode(hasText("your network", substring = true)).assertDoesNotExist()
    }
}

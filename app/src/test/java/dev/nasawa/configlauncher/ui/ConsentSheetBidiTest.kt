package dev.nasawa.configlauncher.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.R
import dev.nasawa.configlauncher.consent.ConsentUi
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * #467 (follow-up to #456, #464): the consent sheet's heading, source line and author line, and the permissions history
 * lines, are one LTR run with Latin digits when they are the English fallback in an RTL layout. No copy changes. Times come
 * from a fixed past instant, never the real clock.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "ar-ldrtl-w320dp-h711dp-xhdpi")
class ConsentSheetBidiTest {
    @get:Rule val rule = createComposeRule()

    private val at = java.util.Calendar.getInstance().apply { clear(); set(2020, java.util.Calendar.MARCH, 4, 10, 52) }.timeInMillis
    private val prompt = ConsentUi.Prompt("w-1", "Weather", "agent", false, at, listOf(ConsentUi.Line(ConsentUi.Line.Kind.ShowFile, "weather.json", isNew = true)))

    private fun text(re: Regex) = SemanticsMatcher("text matches $re") { n -> n.config.getOrNull(SemanticsProperties.Text)?.any { re.matches(it.text) } == true }
    private fun nativeDigits() = text(Regex(".*[\u0660-\u0669\u06F0-\u06F9].*"))

    @Test fun theHeadingSourceAndAuthorLinesAreEachOneLtrRun() {
        rule.setContent { MaterialTheme { ConsentSheet(prompt, { it }, onAllow = {}, onDismiss = {}) } }
        rule.waitForIdle()
        rule.onNode(text(Regex("\u2066Allow \"Weather\"\\?\u2069"))).assertExists()
        rule.onNode(text(Regex("\u2066Added in launcher\\.json · .*\u2069"))).assertExists()
        rule.onNode(text(Regex("\u2066says \"agent\"\u2069"))).assertExists()
        rule.onNode(nativeDigits()).assertDoesNotExist()
    }

    @Test fun theBroadenedHeadingIsOneRunToo() {
        rule.setContent { MaterialTheme { ConsentSheet(prompt.copy(broadened = true), { it }, onAllow = {}, onDismiss = {}) } }
        rule.waitForIdle()
        rule.onNode(text(Regex("\u2066\"Weather\" wants more access\u2069"))).assertExists()
    }

    @Test fun aHistoryLineIsOneLtrRunWithLatinDigits() {
        rule.setContent { MaterialTheme { Text(historyLine(at, "Allowed")) } }
        rule.onNode(text(Regex("\u2066.+ · Allowed\u2069"))).assertExists()
        rule.onNode(nativeDigits()).assertDoesNotExist()
    }

    @Test @Config(sdk = [35], qualifiers = "en-ldltr-w320dp-h711dp-xhdpi")
    fun anLtrLayoutIsLeftAlone() {
        rule.setContent { MaterialTheme { ConsentSheet(prompt, { it }, onAllow = {}, onDismiss = {}) } }
        rule.waitForIdle()
        rule.onNode(text(Regex("Allow \"Weather\"\\?"))).assertExists()
        rule.onNode(text(Regex("\u2066.*"))).assertDoesNotExist()
    }

    @Suppress("unused") private val keep = R.string.consent_title
}

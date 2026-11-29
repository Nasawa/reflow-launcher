package dev.nasawa.configlauncher.ui

import android.app.Application
import android.view.View
import android.view.inputmethod.BaseInputConnection
import androidx.compose.runtime.remember
import androidx.test.core.app.ApplicationProvider
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.platform.PlatformTextInputSession
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.secrets.SecretEntry
import dev.nasawa.configlauncher.secrets.SecretStore
import dev.nasawa.configlauncher.secrets.TestCipher
import java.io.File
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * #366 RW-7, reflow-widgets.md §6.1, §6.2: the entry sheet's exact copy and TalkBack text, the masked field, and the
 * surfaces the value must not reach (screenshots, autofill, IME learning, saved state). The test clock is the
 * compose rule's own; the real one is never read.
 */
@OptIn(ExperimentalComposeUiApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w360dp-h740dp-xhdpi")
class SecretSheetsTest {
    @get:Rule val rule = createComposeRule()

    private val missing = SecretEntry.Request("ha", "https://ha.example.com:443", "Example Co", SecretEntry.Reason.Missing)
    private val rejected = missing.copy(reason = SecretEntry.Reason.Rejected)
    private val marker = "zq9-marker-value"

    private fun setSheet(req: SecretEntry.Request = missing, onSave: (CharSequence) -> SecretEntry.Next = { SecretEntry.Next.Close }, onDismiss: () -> Unit = {}) {
        rule.setContent { MaterialTheme { SecretEntrySheet(req, onSave, onDismiss) } }
        rule.waitForIdle()
    }

    // ---- exact copy (reflow-widgets.md §6.1, Pragma) ----

    @Test fun theMissingSheetUsesThePragmaCopy() {
        setSheet()
        rule.onNodeWithText("Enter \"ha\"").assertIsDisplayed()
        rule.onNodeWithText("For https://ha.example.com, used by \"Example Co\".").assertIsDisplayed()
        rule.onNodeWithText("\"Example Co\" needs this secret on this phone before it can update.").assertIsDisplayed()
        rule.onNodeWithText("Save").assertIsDisplayed()
        rule.onNodeWithText("Not now").assertIsDisplayed()
    }

    @Test fun theRejectedSheetUsesThePragmaCopy() {
        setSheet(rejected)
        rule.onNodeWithText("https://ha.example.com rejected \"ha\". Enter a new value to try again.").assertIsDisplayed()
        rule.onNodeWithText("Enter \"ha\"").assertIsDisplayed()
        rule.onNodeWithText("For https://ha.example.com, used by \"Example Co\".").assertIsDisplayed()
    }

    @Test fun talkBackReadsTheFieldAsAHiddenPasswordField() {
        setSheet()
        rule.onNodeWithContentDescription("Value for ha, password field, hidden").assertIsDisplayed()
        val node = rule.onNode(hasSetTextAction()).fetchSemanticsNode()
        assertTrue(node.config.contains(SemanticsProperties.Password))
        // The sheet's pane title is the spoken heading.
        val pane = rule.onNode(SemanticsMatcher("pane title") { it.config.getOrNull(SemanticsProperties.PaneTitle) == "Enter ha, for https://ha.example.com" })
        pane.assertExists()
    }

    @Test fun focusStartsOnTheField() {
        rule.mainClock.autoAdvance = false
        rule.setContent { MaterialTheme { SecretEntrySheet(missing, { SecretEntry.Next.Close }, {}) } }
        repeat(6) { rule.mainClock.advanceTimeByFrame() }
        rule.waitForIdle()
        rule.onNode(hasSetTextAction()).assertIsFocused()
        rule.onNodeWithText("Save").assertIsNotFocused()
    }

    // ---- the value ----

    @Test fun theFieldIsMaskedAndTheAccessibilityTreeNeverHoldsTheText() {
        setSheet()
        rule.onNode(hasSetTextAction()).performTextInput(marker)
        rule.waitForIdle()
        val node = rule.onNode(hasSetTextAction()).fetchSemanticsNode()
        assertTrue(node.config.contains(SemanticsProperties.Password))
        assertFalse(node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString().orEmpty().contains(marker))
        // What TalkBack and other accessibility services are given for this node: a password node whose text is masked.
        val info = (node.root as View).accessibilityNodeProvider!!.createAccessibilityNodeInfo(node.id)!!
        assertTrue("isPassword", info.isPassword)
        assertFalse("text: ${info.text}", info.text?.toString().orEmpty().contains(marker))
        assertFalse("description: ${info.contentDescription}", info.contentDescription?.toString().orEmpty().contains(marker))
        // No copy or cut for the field (§6.2: the field has no copy action).
        assertFalse(node.config.contains(androidx.compose.ui.semantics.SemanticsActions.CopyText))
        assertFalse(node.config.contains(androidx.compose.ui.semantics.SemanticsActions.CutText))
    }

    @Test fun saveHandsTheTypedTextToTheCallerAndClosesOnClose() {
        var got: String? = null; var dismissed = 0
        setSheet(onSave = { got = it.toString(); SecretEntry.Next.Close }, onDismiss = { dismissed++ })
        rule.onNode(hasSetTextAction()).performTextInput(marker)
        rule.onNodeWithText("Save").performClick(); rule.waitForIdle()
        assertEquals(marker, got); assertEquals(1, dismissed)
    }

    @Test fun anInvalidOrFailedSaveKeepsTheSheetAndShowsASentence() {
        var next = SecretEntry.Next.ShowInvalid; var dismissed = 0
        setSheet(onSave = { next }, onDismiss = { dismissed++ })
        rule.onNode(hasSetTextAction()).performTextInput("a\nb")
        rule.onNodeWithText("Save").performClick(); rule.waitForIdle()
        rule.onNodeWithText("That value can't be used. Remove any line breaks and keep it under 4 KB.").assertIsDisplayed()
        next = SecretEntry.Next.ShowFailed
        rule.onNodeWithText("Save").performClick(); rule.waitForIdle()
        rule.onNodeWithText("Couldn't save \"ha\". Try again.").assertIsDisplayed()
        assertEquals(0, dismissed)
        next = SecretEntry.Next.StayEmpty
        rule.onNodeWithText("Save").performClick(); rule.waitForIdle()
        rule.onAllNodes(androidx.compose.ui.test.hasText("Couldn't save \"ha\". Try again.")).assertCountEquals(0)   // an empty Save clears the old message
        rule.onNodeWithText("Not now").performClick(); rule.waitForIdle()
        assertEquals(1, dismissed)
    }

    @Test fun notNowSavesNothing() {
        var saves = 0; var dismissed = 0
        setSheet(onSave = { saves++; SecretEntry.Next.Close }, onDismiss = { dismissed++ })
        rule.onNode(hasSetTextAction()).performTextInput(marker)
        rule.onNodeWithText("Not now").performClick(); rule.waitForIdle()
        assertEquals(0, saves); assertEquals(1, dismissed)
    }

    // ---- never-reach surfaces (§6.2) ----

    /** The sheet's own window view, reached from its text field. */
    private fun sheetView(): View = rule.onNode(hasSetTextAction()).fetchSemanticsNode().root as View

    @Test fun theSheetWindowIsFlagSecure() {
        setSheet()
        val lp = sheetView().rootView.layoutParams as? WindowManager.LayoutParams
        assertNotNull("the sheet has its own window", lp)
        assertTrue("FLAG_SECURE on the sheet window: 0x${lp!!.flags.toString(16)}", lp.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
    }

    @Test fun theSheetIsExcludedFromAutofill() {
        setSheet()
        val v = sheetView()
        run { val sb = StringBuilder("${v.javaClass.name}=${v.importantForAutofill}; "); var q: android.view.ViewParent? = v.parent; while (q is View) { sb.append("${q.javaClass.name}=${q.importantForAutofill}; "); q = q.parent }; println("CHAIN $sb") }
        // The framework's own answer for the text field's view: an ancestor says "no, and nothing below".
        assertFalse("the field's view is important for autofill", v.isImportantForAutofill)
        var p: android.view.ViewParent? = v.parent; var excluded = false
        while (p is View) { if (p.importantForAutofill == View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS) excluded = true; p = p.parent }
        assertTrue("an ancestor view in the sheet window is noExcludeDescendants", excluded)
    }

    @Test fun theKeyboardIsToldNotToLearnFromTheField() {
        // An interceptor above the field sees the request the field's own interceptor passes up, as the IME would.
        var info: EditorInfo? = null
        val outer = object : PlatformTextInputInterceptor {
            override suspend fun interceptStartInputMethod(request: PlatformTextInputMethodRequest, nextHandler: PlatformTextInputSession): Nothing {
                val e = EditorInfo()
                request.createInputConnection(e)
                info = e
                awaitCancellation()
            }
        }
        rule.setContent { MaterialTheme { InterceptPlatformTextInput(outer) { SecretField(remember { TextFieldState() }, "ha") } } }
        rule.onNode(hasSetTextAction()).performClick()
        rule.waitForIdle()
        val e = info
        assertNotNull("the field started a text input session", e)
        assertTrue("IME_FLAG_NO_PERSONALIZED_LEARNING in imeOptions 0x${e!!.imeOptions.toString(16)}",
            e.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0)
        assertTrue("password input type", e.inputType and android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD != 0)
    }

    @Test fun theImeFlagIsAddedWhateverTheRequestDoes() {
        val e = EditorInfo().apply { imeOptions = EditorInfo.IME_ACTION_DONE }
        val view = View(ApplicationProvider.getApplicationContext<Application>())
        val fake = object : PlatformTextInputMethodRequest { override fun createInputConnection(outAttributes: EditorInfo): InputConnection = BaseInputConnection(view, false) }
        ImeNoLearning.wrap(fake).createInputConnection(e)
        assertTrue(e.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0)
        assertEquals(EditorInfo.IME_ACTION_DONE, e.imeOptions and EditorInfo.IME_MASK_ACTION)   // the rest is kept
    }

    @Test fun aRotationDropsTheHalfTypedValueAndSavesNothing() {
        val tester = androidx.compose.ui.test.junit4.StateRestorationTester(rule)
        tester.setContent { MaterialTheme { SecretEntrySheet(missing, { SecretEntry.Next.Close }, {}) } }
        rule.onNode(hasSetTextAction()).performTextInput(marker)
        rule.waitForIdle()
        // What the system would save for this composition: nothing holds the value.
        tester.emulateSavedInstanceStateRestore()
        rule.waitForIdle()
        val node = rule.onNode(hasSetTextAction()).fetchSemanticsNode()
        val shown = node.config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty()
        assertEquals("", shown)
    }

    @Test fun aValueOverTheByteCapIsRefusedInlineAndNothingIsStored() {
        val dir = java.nio.file.Files.createTempDirectory("secrets-ui").toFile().also { it.deleteOnExit() }
        val store = SecretStore(File(dir, "secrets"), TestCipher())
        var dismissed = 0
        setSheet(onSave = { SecretEntry.save(store, missing, it) }, onDismiss = { dismissed++ })
        rule.onNode(hasSetTextAction()).performTextInput("é".repeat(2048) + "a")   // 2049 characters, 4097 bytes
        rule.onNodeWithText("Save").performClick(); rule.waitForIdle()
        rule.onNodeWithText("That value can't be used. Remove any line breaks and keep it under 4 KB.").assertIsDisplayed()
        assertEquals(0, dismissed)
        assertTrue(store.refs().isEmpty())
        rule.onNode(hasSetTextAction()).performTextClearance()
        rule.onNode(hasSetTextAction()).performTextInput("é".repeat(2048))          // 4096 bytes: saves and closes
        rule.onNodeWithText("Save").performClick(); rule.waitForIdle()
        assertEquals(1, dismissed)
        assertEquals("é".repeat(2048), store.get("ha", "https://ha.example.com")?.reveal())
    }

    // ---- Forget secret (§6.4) ----

    @Test fun forgetAsksOnceWithCancelFocusedAndNeverShowsAValue() {
        var forgot = 0; var cancelled = 0
        rule.mainClock.autoAdvance = false
        rule.setContent { MaterialTheme { ForgetSecretDialog("ha", "https://ha.example.com:443", { forgot++ }, { cancelled++ }) } }
        repeat(4) { rule.mainClock.advanceTimeByFrame() }
        rule.waitForIdle()
        rule.onNodeWithText("Forget \"ha\" for https://ha.example.com?").assertIsDisplayed()
        rule.onNodeWithText("The value is deleted from this phone. Widgets that use it stop updating until you enter it again.").assertIsDisplayed()
        rule.onNodeWithText("Cancel").assertIsFocused()
        rule.onNodeWithContentDescription("Forget secret ha for https://ha.example.com").assertExists()
        rule.onNodeWithText("Forget").performClick()
        assertEquals(1, forgot); assertEquals(0, cancelled)
    }
}

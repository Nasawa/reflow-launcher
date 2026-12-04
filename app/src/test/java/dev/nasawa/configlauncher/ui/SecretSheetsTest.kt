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
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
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

    @Test fun talkBackReadsTheFieldAsAnEditBoxWithASingleLabel() {
        setSheet()
        rule.onNodeWithText("Value for \"ha\"", useUnmergedTree = true).assertIsDisplayed()
        val node = rule.onNode(hasSetTextAction()).fetchSemanticsNode()
        assertTrue("the field is a password Edit box", node.config.contains(SemanticsProperties.Password))
        // #427: Compose picks the node's class from its unmerged config: EditableText makes it an EditText, and a Text
        // property after it overrides that to TextView. The field sets only the masked EditableText / InputText, so the
        // accessibility node stays an editable password EditText (TalkBack's "edit box").
        val info = (node.root as android.view.View).accessibilityNodeProvider!!.createAccessibilityNodeInfo(node.id)!!
        assertEquals("android.widget.EditText", info.className?.toString())
        assertTrue("password", info.isPassword)
        assertTrue("editable", info.isEditable)
        val unmerged = node.javaClass.methods.first { it.name.startsWith("getUnmergedConfig") }.invoke(node) as androidx.compose.ui.semantics.SemanticsConfiguration
        assertFalse("no Text property on the field's own config", unmerged.contains(SemanticsProperties.Text))
        assertTrue("the masked value is the EditableText", unmerged.contains(SemanticsProperties.EditableText))
        val desc = node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString().orEmpty()
        assertFalse("no second copy of the label via contentDescription", "Value for ha, password field, hidden" in desc)
        assertFalse("contentDescription does not repeat the visible label", "Value for \"ha\"" in desc)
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

    @Test fun aFailedSaveKeepsTheSheetAndShowsASentenceThatNamesTheSecret() {
        var next = SecretEntry.Next.ShowFailed; var dismissed = 0
        setSheet(onSave = { next }, onDismiss = { dismissed++ })
        rule.onNode(hasSetTextAction()).performTextInput("a-value")
        rule.onNodeWithText("Save").performClick(); rule.waitForIdle()
        rule.onNodeWithText("Couldn't save \"ha\". Try again.").assertIsDisplayed()
        assertEquals(0, dismissed)
        next = SecretEntry.Next.Close
        rule.onNodeWithText("Save").performClick(); rule.waitForIdle()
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

    // ---- inline errors (Pragma copy; Archimedes' precedence: empty, too long, control character) ----

    private val emptyMsg = "Enter a value. Spaces alone don't count."
    private val controlMsg = "This value has a line break or another hidden character. Remove it and try again."
    private val tooLongMsg = "This value is longer than 4 KB. Use 4 KB or less."

    private class Real {
        val store = SecretStore(File(java.nio.file.Files.createTempDirectory("secrets-ui").toFile().also { it.deleteOnExit() }, "secrets"), TestCipher())
        var dismissed = 0
    }
    private fun setRealSheet(): Real = Real().also { r -> setSheet(onSave = { SecretEntry.save(r.store, missing, it) }, onDismiss = { r.dismissed++ }) }
    private fun fieldNode() = rule.onNode(hasSetTextAction())
    private fun errorSemantics(): String? = fieldNode().fetchSemanticsNode().config.getOrNull(SemanticsProperties.Error)
    private fun save() { rule.onNodeWithText("Save").performClick(); rule.waitForIdle() }
    private fun noErrorShown() {
        for (m in listOf(emptyMsg, controlMsg, tooLongMsg)) rule.onAllNodes(androidx.compose.ui.test.hasText(m)).assertCountEquals(0)
        assertNull(errorSemantics())
    }

    @Test fun anEmptyValueShowsTheEmptySentenceAndSavesNothing() {
        val r = setRealSheet()
        save()                                         // nothing typed
        rule.onNodeWithText(emptyMsg).assertIsDisplayed()
        fieldNode().performTextInput("   ")            // spaces alone
        save()
        rule.onNodeWithText(emptyMsg).assertIsDisplayed()
        assertTrue(r.store.refs().isEmpty()); assertEquals(0, r.dismissed)
    }

    @Test fun aTooLongValueShowsTheTooLongSentence() {
        val r = setRealSheet()
        fieldNode().performTextInput("é".repeat(2048) + "a")   // 2049 characters, 4097 bytes
        save()
        rule.onNodeWithText(tooLongMsg).assertIsDisplayed()
        assertTrue(r.store.refs().isEmpty()); assertEquals(0, r.dismissed)
        fieldNode().performTextClearance()
        fieldNode().performTextInput("é".repeat(2048))          // 4096 bytes passes
        save()
        assertEquals(1, r.dismissed)
        assertEquals("é".repeat(2048), r.store.get("ha", "https://ha.example.com")?.reveal())
    }

    @Test fun aControlCharacterShowsTheHiddenCharacterSentence() {
        val r = setRealSheet()
        fieldNode().performTextInput("ab\u0001cd")
        save()
        rule.onNodeWithText(controlMsg).assertIsDisplayed()
        assertTrue(r.store.refs().isEmpty()); assertEquals(0, r.dismissed)
    }

    @Test fun tooLongWinsOverAControlCharacterAndOnlyOneErrorShows() {
        val r = setRealSheet()
        fieldNode().performTextInput("a".repeat(4096) + "\u0001")   // 4097 bytes and a control character
        save()
        rule.onNodeWithText(tooLongMsg).assertIsDisplayed()
        rule.onAllNodes(androidx.compose.ui.test.hasText(controlMsg)).assertCountEquals(0)
        rule.onAllNodes(androidx.compose.ui.test.hasText(emptyMsg)).assertCountEquals(0)
        assertEquals(tooLongMsg, errorSemantics())
        assertTrue(r.store.refs().isEmpty())
    }

    @Test fun theErrorNeverEchoesTheValueOrTheBadCharacter() {
        setRealSheet()
        fieldNode().performTextInput(marker + "\u0001" + marker)
        save()
        rule.onNodeWithText(controlMsg).assertIsDisplayed()
        rule.onAllNodes(androidx.compose.ui.test.hasText(marker, substring = true)).assertCountEquals(0)
        assertFalse(errorSemantics()!!.contains(marker) || errorSemantics()!!.contains("\u0001") || errorSemantics()!!.contains("position"))
        assertEquals("", fieldNode().fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text?.filter { it != '\u2022' })
    }

    @Test fun theErrorClearsAsSoonAsTheFieldIsEdited() {
        setRealSheet()
        fieldNode().performTextInput("ab\u0001cd")
        save()
        rule.onNodeWithText(controlMsg).assertIsDisplayed()
        fieldNode().performTextInput("x"); rule.waitForIdle()
        noErrorShown()
        save()                                      // still bad: the error is back, then clears on a delete too
        rule.onNodeWithText(controlMsg).assertIsDisplayed()
        fieldNode().performTextClearance(); rule.waitForIdle()
        noErrorShown()
        save()
        rule.onNodeWithText(emptyMsg).assertIsDisplayed()
        fieldNode().performTextInput("ok"); rule.waitForIdle()
        noErrorShown()
    }

    @Test fun saveStaysEnabledAndATapWithABadValueShowsTheErrorEachTime() {
        val r = setRealSheet()
        rule.onNodeWithText("Save").assertIsEnabled()
        save()
        rule.onNodeWithText("Save").assertIsEnabled()
        rule.onNodeWithText(emptyMsg).assertIsDisplayed()
        fieldNode().performTextInput("a\u0001b")
        rule.onNodeWithText("Save").assertIsEnabled()   // typing a bad value does not disable it either
        save(); save()
        rule.onNodeWithText("Save").assertIsEnabled()
        rule.onNodeWithText(controlMsg).assertIsDisplayed()
        assertTrue(r.store.refs().isEmpty()); assertEquals(0, r.dismissed)
    }

    @Test fun theErrorIsOnTheFieldAsErrorStateAndFocusStaysThere() {
        rule.mainClock.autoAdvance = false
        val r = Real()
        rule.setContent { MaterialTheme { SecretEntrySheet(missing, { SecretEntry.save(r.store, missing, it) }, { r.dismissed++ }) } }
        repeat(6) { rule.mainClock.advanceTimeByFrame() }
        rule.waitForIdle()
        fieldNode().assertIsFocused()
        assertNull(errorSemantics())
        fieldNode().performTextInput("ab\u0001cd")
        rule.onNodeWithText("Save").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.RequestFocus)   // focus on the button, as keyboard or switch users have it
        rule.waitForIdle()
        rule.onNodeWithText("Save").assertIsFocused()
        rule.onNodeWithText("Save").performClick()
        repeat(4) { rule.mainClock.advanceTimeByFrame() }
        rule.waitForIdle()
        // TalkBack reads the Error semantic as "Error: <sentence>"; the same sentence is the field's supporting text.
        assertEquals(controlMsg, errorSemantics())
        rule.onNodeWithText(controlMsg).assertIsDisplayed()
        fieldNode().assertIsFocused()
        rule.onNodeWithText("Save").assertIsNotFocused()
        assertEquals(0, r.dismissed)
    }

    // ---- Forget secret (§6.4) ----

    @Test fun forgetAsksOnceWithCancelFocusedAndNeverShowsAValue() {
        var forgot = 0; var cancelled = 0
        rule.mainClock.autoAdvance = false
        rule.setContent { MaterialTheme { ForgetSecretDialog("ha", "https://ha.example.com:443", { forgot++ }, { cancelled++ }) } }
        repeat(4) { rule.mainClock.advanceTimeByFrame() }
        rule.waitForIdle()
        rule.onNodeWithText("Forget \"ha\"?").assertIsDisplayed()
        rule.onNodeWithText("The value is deleted from this phone. Every widget that sends it to https://ha.example.com stops updating until you enter it again.").assertIsDisplayed()
        rule.onNodeWithText("Cancel").assertIsFocused()
        rule.onNodeWithText("Forget").performClick()
        assertEquals(1, forgot); assertEquals(0, cancelled)
    }

    @Test fun forgetOverHttpAddsThatTheUnencryptedOkGoesToo() {
        rule.mainClock.autoAdvance = false
        rule.setContent { MaterialTheme { ForgetSecretDialog("ha", "http://ha.lan:80", {}, {}) } }
        repeat(4) { rule.mainClock.advanceTimeByFrame() }
        rule.waitForIdle()
        rule.onNodeWithText("The value is deleted from this phone. Every widget that sends it to http://ha.lan stops updating until you enter it again. You'll also be asked again before it's sent unencrypted.").assertIsDisplayed()
    }
}

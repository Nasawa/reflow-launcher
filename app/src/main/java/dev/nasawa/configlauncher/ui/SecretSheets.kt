package dev.nasawa.configlauncher.ui

import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.drop
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.platform.PlatformTextInputSession
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.editableText
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.inputText
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.SecureFlagPolicy
import dev.nasawa.configlauncher.R
import dev.nasawa.configlauncher.secrets.SecretEntry

/**
 * The secret entry surface (#366 RW-7, reflow-widgets.md §6.1, §6.2). A value typed here reaches the store and nothing
 * else: no saved instance state, no clipboard, no autofill, no IME learning, and the window is `FLAG_SECURE`.
 */

/** Adds `IME_FLAG_NO_PERSONALIZED_LEARNING` to the field's editor info (Compose sets no such flag, for a password field either). */
object ImeNoLearning {
    fun apply(info: EditorInfo) { info.imeOptions = info.imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING }

    /** [request] with the flag added whenever the keyboard asks for the field's input connection. */
    @OptIn(ExperimentalComposeUiApi::class)
    fun wrap(request: PlatformTextInputMethodRequest): PlatformTextInputMethodRequest = object : PlatformTextInputMethodRequest {
        override fun createInputConnection(outAttributes: EditorInfo): InputConnection =
            request.createInputConnection(outAttributes).also { apply(outAttributes) }
    }
}

private const val MASK_CHAR = '\u2022'

@OptIn(ExperimentalComposeUiApi::class)
private val noLearning = object : PlatformTextInputInterceptor {
    override suspend fun interceptStartInputMethod(request: PlatformTextInputMethodRequest, nextHandler: PlatformTextInputSession): Nothing =
        nextHandler.startInputMethod(ImeNoLearning.wrap(request))
}

/**
 * A masked value field: a password field that has no copy or cut, drops to dots as you type, is excluded from
 * autofill and password-manager prompts (the sheet marks its whole view `noExcludeDescendants`; no hints are set) and
 * asks the keyboard not to learn from it. [state] must come from `remember`, never `rememberTextFieldState`, which
 * would survive a rotation in saved instance state.
 */
@OptIn(ExperimentalComposeUiApi::class, ExperimentalMaterial3Api::class)
@Composable
fun SecretField(state: TextFieldState, name: String, modifier: Modifier = Modifier, isError: Boolean = false, supporting: String? = null) {
    // #422: no contentDescription — TalkBack would speak it and then the visible `secret_field` label, and skip "Edit box".
    // The visible label (`secret_field`) is the single name; OutlinedSecureTextField already marks it as a hidden password field.
    InterceptPlatformTextInput(noLearning) {
        OutlinedSecureTextField(
            state = state,
            modifier = modifier.fillMaxWidth().semantics {
                // The accessibility tree gets dots, never the typed text (the field's own semantics hold the real one).
                // #427: do not set SemanticsProperties.Text. Compose reports EditText only while EditableText is present
                // and Text is absent; a Text property makes the node a TextView, so TalkBack skips "edit box".
                val dots = AnnotatedString(MASK_CHAR.toString().repeat(state.text.length))
                editableText = dots; inputText = dots
                // TalkBack reads "Error: …" and the sentence is the same one the supporting text shows (never the value).
                if (isError && supporting != null) error(supporting)
            },
            label = { Text(stringResource(R.string.secret_field, name)) },
            isError = isError,
            supportingText = supporting?.let { s -> { Text(s) } },
        )
    }
}

/**
 * §6.2: no autofill dropdown, no password-manager save prompt for anything in the sheet window this is called in. Marked on the window's own decor view (an ancestor of the
 * compose view), which is what the Autofill framework checks; restored when the sheet leaves.
 */
@Composable
internal fun NoAutofill() {
    val view = LocalView.current
    DisposableEffect(view) {
        val target = (view.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window?.decorView ?: view.rootView
        val was = target.importantForAutofill
        target.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        onDispose { target.importantForAutofill = was }
    }
}

/**
 * The re-enter sheet (§6.1): `Enter "ha"`, the origin and widget, why it opened, a masked field, `Save` · `Not now`.
 * [onSave] is given the typed text and returns what to do next ([SecretEntry.Next]); the sheet closes only on [SecretEntry.Next.Close].
 * `FLAG_SECURE` on the sheet's window (no screenshot, no recents thumbnail, no screen share). Focus starts on the field.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SecretEntrySheet(req: SecretEntry.Request, onSave: (CharSequence) -> SecretEntry.Next, onDismiss: () -> Unit) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    // `remember`, not `rememberSaveable` / `rememberTextFieldState`: a half-typed value is dropped on rotation (§6.1) and never saved.
    val field = remember { TextFieldState() }
    var next by remember { mutableStateOf<SecretEntry.Next?>(null) }
    val origin = SecretEntry.displayOrigin(req.origin)
    val heading = stringResource(R.string.secret_enter_title, req.name)
    val spokenHeading = stringResource(R.string.secret_enter_a11y, req.name, origin)
    val fieldFocus = remember { FocusRequester() }
    // The error goes as soon as the field is edited (the first read is the current text, not an edit).
    LaunchedEffect(field) { snapshotFlow { field.text }.drop(1).collect { next = null } }
    ModalBottomSheet(
        onDismissRequest = { field.clearText(); onDismiss() },
        sheetState = sheet,
        properties = ModalBottomSheetProperties(securePolicy = SecureFlagPolicy.SecureOn),
        modifier = Modifier.semantics { paneTitle = spokenHeading },
    ) {
        NoAutofill()
        DisposableEffect(field) { onDispose { field.clearText() } }
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
            Text(heading, style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
            Text(stringResource(R.string.secret_enter_for, origin, req.widgetTitle), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(12.dp))
            Text(when (req.reason) {
                SecretEntry.Reason.Missing -> stringResource(R.string.secret_enter_missing, req.widgetTitle)
                SecretEntry.Reason.Rejected -> stringResource(R.string.secret_enter_rejected, origin, req.name)
            }, style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(16.dp))
            val message = when (next) {
                SecretEntry.Next.ShowEmpty -> stringResource(R.string.secret_value_empty)
                SecretEntry.Next.ShowTooLong -> stringResource(R.string.secret_value_too_long)
                SecretEntry.Next.ShowControl -> stringResource(R.string.secret_value_control)
                SecretEntry.Next.ShowFailed -> stringResource(R.string.secret_save_failed, req.name)
                else -> null
            }
            SecretField(field, req.name, Modifier.focusRequester(fieldFocus), isError = message != null, supporting = message)
            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, androidx.compose.ui.Alignment.End)) {
                TextButton({ field.clearText(); onDismiss() }) { Text(stringResource(R.string.secret_not_now)) }
                Button({
                    val n = onSave(field.text)
                    next = n
                    if (n == SecretEntry.Next.Close) { field.clearText(); onDismiss() }
                    // A tap on a button doesn't move focus in touch mode, but say so: the error is on the field, and typing continues there.
                    else runCatching { fieldFocus.requestFocus() }
                }) { Text(stringResource(R.string.secret_save)) }
            }
        }
    }
    // After the first frame so the requester is attached; a timed delay fails in touch mode (#380).
    LaunchedEffect(Unit) { androidx.compose.runtime.withFrameNanos { }; runCatching { fieldFocus.requestFocus() } }
}

/**
 * `Forget secret` (RW-10, Pragma's final copy): can't be undone, so it confirms, as `Forget approval`. `Cancel` has initial focus and `Forget` is in the error colour. The body
 * says which origin stops updating, plus (for an http origin) that the unencrypted OK goes too. The dialog shows the name and origin, never the value.
 */
@Composable
fun ForgetSecretDialog(name: String, origin: String, onForget: () -> Unit, onCancel: () -> Unit) {
    val cancelFocus = remember { FocusRequester() }
    val shown = SecretEntry.displayOrigin(origin)
    val body = stringResource(R.string.secret_forget_body, shown) +
        if (origin.startsWith("http://")) " " + stringResource(R.string.secret_forget_body_http) else ""
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(stringResource(R.string.secret_forget_title, name)) },
        text = { Text(body) },
        dismissButton = { TextButton(onCancel, Modifier.focusRequester(cancelFocus)) { Text(stringResource(R.string.forget_cancel)) } },
        confirmButton = { TextButton(onForget) { Text(stringResource(R.string.forget_confirm), color = MaterialTheme.colorScheme.error) } },
    )
    LaunchedEffect(Unit) { androidx.compose.runtime.withFrameNanos { }; runCatching { cancelFocus.requestFocus() } }
}

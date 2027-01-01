package dev.nasawa.configlauncher.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import dev.nasawa.configlauncher.R
import dev.nasawa.configlauncher.fetch.CertFingerprint
import dev.nasawa.configlauncher.fetch.CertPinPrompts
import dev.nasawa.configlauncher.secrets.SecretEntry

/**
 * #371 TOFU M4 (docs/design/tofu-https.md §6, §8.1, §8.6; ux.md §17.13): first-pin (`Trust this certificate?`) and
 * re-pin (`Certificate changed for %1$s`) sheets. `Don't trust` has the initial focus on both and swiping the sheet
 * away counts as `Don't trust`. `Trust certificate` / `Trust new certificate` is the primary button.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CertPinSheet(
    prompt: CertPinPrompts.Prompt,
    onTrust: () -> Unit,
    onDontTrust: () -> Unit,
    onCopy: ((String) -> Unit)? = null,
) {
    val ctx = LocalContext.current
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val shown = SecretEntry.displayOrigin(prompt.origin)
    val spokenFp = CertFingerprint.spoken(prompt.fingerprint).orEmpty()
    val copyFn: (String) -> Unit = onCopy ?: { text ->
        ctx.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("SHA-256", text))
    }
    val title = when (prompt.mode) {
        CertPinPrompts.Mode.FirstPin -> stringResource(R.string.pin_title)
        CertPinPrompts.Mode.RePin -> stringResource(R.string.tofu_changed_title, shown)
    }
    val pane = when (prompt.mode) {
        CertPinPrompts.Mode.FirstPin -> stringResource(R.string.pin_a11y, shown, spokenFp)
        CertPinPrompts.Mode.RePin -> title
    }
    val dontTrustFocus = rememberSafeInitialFocus()
    // Recheck 23 group 1 (Claw 431): while a key held before this sheet opened is still down, every key is ignored.
    val certGate = rememberPreHeldKeyGate(dontTrustFocus)
    ModalBottomSheet(
        onDismissRequest = onDontTrust, sheetState = sheet, modifier = Modifier.semantics { paneTitle = pane },
        // Recheck 23 group 2 (Claw 457): TalkBack landed on the sheet's Drag handle first.
        // Recheck 24 group 2 (L): the sheet wraps its drag handle slot in a clickable that is a nameless keyboard Tab stop.
        // The slot is left empty (null), and the same handle is drawn at the top of the content instead, hidden from
        // accessibility and not focusable. Dragging the sheet still works through the sheet's own gestures.
        dragHandle = null,
    ) {
        Column(
            Modifier
                // Recheck 22 slice 5: a key held before this sheet opened is ignored even if it reaches the sheet's views
                // without passing the window callback, and after focus has moved off the safe button.
                .onPreviewKeyEvent { e -> certGate.consume(e.nativeKeyEvent) || HeldActivationKeys.beganBefore(dontTrustFocus.composedAtUptime, e.nativeKeyEvent) }
                .verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp),
        ) {
            Box(Modifier.align(Alignment.CenterHorizontally).clearAndSetSemantics { }) {
                androidx.compose.material3.BottomSheetDefaults.DragHandle()
            }
            // Inside the sheet's own window, so it sees that window's input mode (touch mode on a phone).
            SafeInitialFocusEffect(dontTrustFocus)
            Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
            Spacer(Modifier.height(8.dp))
            Text(
                when (prompt.mode) {
                    CertPinPrompts.Mode.FirstPin -> stringResource(R.string.pin_body, shown)
                    CertPinPrompts.Mode.RePin -> stringResource(R.string.tofu_changed_body)
                },
                style = MaterialTheme.typography.bodyMedium,
            )
            Spacer(Modifier.height(16.dp))
            when (prompt.mode) {
                CertPinPrompts.Mode.FirstPin -> {
                    FingerprintBlock(
                        label = stringResource(R.string.pin_sha_label),
                        sha256 = prompt.fingerprint,
                        onCopy = copyFn,
                    )
                }
                CertPinPrompts.Mode.RePin -> {
                    FingerprintBlock(
                        label = stringResource(R.string.pin_new_sha_label),
                        sha256 = prompt.fingerprint,
                        onCopy = copyFn,
                    )
                    prompt.previousFingerprint?.let { prev ->
                        Spacer(Modifier.height(12.dp))
                        FingerprintBlock(
                            label = stringResource(R.string.pin_prev_sha_label),
                            sha256 = prev,
                            secondary = true,
                            onCopy = null,
                        )
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            val trustLabel = when (prompt.mode) {
                CertPinPrompts.Mode.FirstPin -> stringResource(R.string.pin_trust)
                CertPinPrompts.Mode.RePin -> stringResource(R.string.tofu_trust)
            }
            val dontTrustLabel = when (prompt.mode) {
                CertPinPrompts.Mode.FirstPin -> stringResource(R.string.pin_dont_trust)
                CertPinPrompts.Mode.RePin -> stringResource(R.string.tofu_dont_trust)
            }
            ImportButtons(listOf(
                // Recheck 24 group 2 (Claw 457, L): Don't trust is the first TalkBack stop; Close sheet, the title and the
                // body stay reachable after it.
                ImportButton(dontTrustLabel, onDontTrust, safe = dontTrustFocus, modifier = Modifier.semantics { traversalIndex = -1f }),
                ImportButton(trustLabel, onTrust, primary = true),
            ))
        }
    }
}

/**
 * #371 TOFU M4 (§8.6): visual SHA-256 fingerprint block. Colon-separated uppercase hex pairs in [FontFamily.Monospace]
 * inside a `surfaceVariant` rounded box, wrapping **between pairs** via [FlowRow] so a 2-character pair is never split
 * even at 200 % font scale. TalkBack reads the fingerprint in pairs via [CertFingerprint.spoken] (`"A 1, B 2, …"`).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FingerprintBlock(
    label: String,
    sha256: String,
    secondary: Boolean = false,
    onCopy: ((String) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val display = CertFingerprint.display(sha256) ?: sha256
    val spoken = CertFingerprint.spoken(sha256) ?: sha256
    val pairs = display.split(':')
    val textColor = if (secondary) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface
    val labelStyle = if (secondary) MaterialTheme.typography.labelMedium else MaterialTheme.typography.labelLarge
    val fpStyle = (if (secondary) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyMedium)
        .copy(fontFamily = FontFamily.Monospace, color = textColor)
    Column(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, style = labelStyle, color = textColor, modifier = Modifier.weight(1f))
            if (onCopy != null) {
                TextButton({ onCopy(display) }) { Text(stringResource(R.string.pin_copy)) }
            }
        }
        Box(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .padding(horizontal = 12.dp, vertical = 10.dp)
                .clearAndSetSemantics { contentDescription = "$label: $spoken" },
        ) {
            FlowRow {
                pairs.forEachIndexed { i, pair ->
                    val token = if (i < pairs.lastIndex) "$pair:" else pair
                    Text(token, style = fpStyle, softWrap = false, maxLines = 1)
                }
            }
        }
    }
}

/**
 * #371 TOFU M4 (§8.5): `Forget certificate` confirm dialog. Initial focus on `Cancel`, `Forget` in error colour,
 * no Undo, no History row.
 */
@Composable
fun ForgetCertDialog(origin: String, onForget: () -> Unit, onCancel: () -> Unit) {
    val cancelFocus = rememberSafeInitialFocus()
    // Recheck 23 group 1 (Claw 431): while a key held before this dialog opened is still down, every key is ignored.
    val forgetGate = rememberPreHeldKeyGate(cancelFocus)
    val forgetFocus = remember { FocusRequester() }
    var cancelFocused by remember { mutableStateOf(false) }
    var forgetFocused by remember { mutableStateOf(false) }
    val shown = SecretEntry.displayOrigin(origin)
    AlertDialog(
        onDismissRequest = onCancel,
        // `Cancel` first in Tab order even when the buttons stack (Material stacks `Forget` above `Cancel`): with nothing
        // focused, the first Tab would otherwise land on `Forget`, and Enter would forget the pin.
        modifier = Modifier.onPreviewKeyEvent { e ->
            // Recheck 22 slice 5: Enter held before the dialog opened, then Tab, then release: the up must not press
            // whichever button Tab moved focus to.
            if (forgetGate.consume(e.nativeKeyEvent) || HeldActivationKeys.beganBefore(cancelFocus.composedAtUptime, e.nativeKeyEvent)) return@onPreviewKeyEvent true
            if (e.key == Key.Tab && !(cancelFocused || forgetFocused)) {
                if (e.type == KeyEventType.KeyDown) runCatching { cancelFocus.requester.requestFocus() }
                true
            } else false
        },
        // Inside the dialog's own window, so it sees that window's input mode (touch mode on a phone).
        title = { SafeInitialFocusEffect(cancelFocus); Text(stringResource(R.string.cert_forget_title, shown)) },
        text = { Text(stringResource(R.string.cert_forget_body, shown)) },
        dismissButton = {
            // Recheck 24 group 2 (L): Cancel is the first TalkBack stop of the Forget dialog.
            TextButton(onCancel, Modifier.semantics { traversalIndex = -1f }.safeInitialFocus(cancelFocus, onCancel).onFocusChanged { cancelFocused = it.hasFocus }
                    .focusProperties { next = forgetFocus }) {
                Text(stringResource(R.string.forget_cancel))
            }
        },
        confirmButton = {
            TextButton(onForget, Modifier.focusRequester(forgetFocus).onFocusChanged { forgetFocused = it.hasFocus }.focusProperties { previous = cancelFocus.requester }) {
                Text(stringResource(R.string.forget_confirm), color = MaterialTheme.colorScheme.error)
            }
        },
    )
}

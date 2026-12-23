package dev.nasawa.configlauncher.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.nasawa.configlauncher.R
import dev.nasawa.configlauncher.fetch.HttpSecretPrompts
import dev.nasawa.configlauncher.secrets.SecretEntry

/**
 * `Send "ha" unencrypted?` (#368 RW-8, reflow-widgets.md §6.5, ux.md §17.13 `http_secret_*`): the one-time acknowledgement before a
 * secret goes over plain http. Names and the `http://` origin only, never a value. `Cancel` has the initial focus (as on the link
 * confirm sheet) and swiping the sheet away is `Cancel`; `Send unencrypted` is the primary button. TalkBack starts on the title and then
 * reads the body and the buttons. Layout: [ImportButtons] (one row if it fits, else stacked full width with `Send unencrypted` first).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HttpSecretSheet(prompt: HttpSecretPrompts.Prompt, onSend: () -> Unit, onCancel: () -> Unit) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val title = stringResource(R.string.http_secret_title, prompt.secret)
    val cancelFocus = remember { FocusRequester() }
    ModalBottomSheet(onDismissRequest = onCancel, sheetState = sheet, modifier = Modifier.semantics { paneTitle = title }) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
            Spacer(Modifier.height(8.dp))
            // #535 item 2: a loopback origin stays on this phone, so the body doesn't talk about "your network".
            val body = if (dev.nasawa.configlauncher.consent.ConsentUi.loopbackOrigin(prompt.origin)) R.string.http_secret_body_loopback else R.string.http_secret_body
            Text(stringResource(body, prompt.widget, prompt.secret, SecretEntry.displayOrigin(prompt.origin)), style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(16.dp))
            ImportButtons(listOf(
                ImportButton(stringResource(R.string.http_secret_cancel), onCancel, focus = cancelFocus),
                ImportButton(stringResource(R.string.http_secret_send), onSend, primary = true),
            ))
        }
    }
    FocusNotNow(cancelFocus)
}

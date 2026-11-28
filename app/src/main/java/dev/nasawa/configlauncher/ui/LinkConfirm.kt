package dev.nasawa.configlauncher.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.nasawa.configlauncher.R
import dev.nasawa.configlauncher.card.CardLinks

/**
 * #362 RW-2 (ux.md §17.9 step 4): the link confirm sheet, shown every time a card sends a tap anywhere but its approved
 * `source` or an Always-allow site. The title and URL show the real resolved address: the host in punycode, the URL
 * middle-truncated (scheme and host never cut; long-press shows it whole; TalkBack reads it all). `Cancel` has initial
 * focus; Back or a swipe down is `Cancel`. `Always allow <host>` is unticked every time. http gets the not-private note.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun LinkConfirmSheet(ask: LinkAsk, onOpen: (always: Boolean) -> Unit, onCancel: () -> Unit) {
    MenuOpenHaptic()
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var always by remember(ask) { mutableStateOf(false) }
    var whole by remember(ask) { mutableStateOf(false) }
    val title = stringResource(R.string.open_confirm_title, ask.ask.host)
    val cancelFocus = remember { FocusRequester() }
    // After the first frame so the requester is attached; a timed delay fails in touch mode (Grace #377).
    LaunchedEffect(ask) { androidx.compose.runtime.withFrameNanos { }; runCatching { cancelFocus.requestFocus() } }
    ModalBottomSheet(onCancel, sheetState = sheet) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp).semantics { paneTitle = title }) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.open_confirm_from, ask.cardName), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(8.dp))
            val a11y = stringResource(R.string.open_confirm_url_a11y, ask.ask.url)
            Text(if (whole) ask.ask.url else CardLinks.truncate(ask.ask.url, 60), style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.fillMaxWidth().combinedClickable(onClick = {}, onLongClick = { whole = !whole }).clearAndSetSemantics { contentDescription = a11y })
            if (ask.ask.http) {
                Spacer(Modifier.height(8.dp))
                Text(stringResource(R.string.cap_http_note_link, ask.ask.host), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.height(8.dp))
            val label = stringResource(R.string.open_confirm_always, ask.ask.alwaysLabel)
            Row(Modifier.fillMaxWidth().toggleable(always, role = Role.Checkbox, onValueChange = { always = it }), verticalAlignment = Alignment.CenterVertically) {
                Checkbox(always, onCheckedChange = null)
                Text(label, Modifier.padding(start = 8.dp), style = MaterialTheme.typography.bodyMedium)
            }
            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                OutlinedButton(onCancel, Modifier.focusRequester(cancelFocus)) { Text(stringResource(R.string.open_confirm_cancel)) }
                Button({ onOpen(always) }) { Text(stringResource(R.string.open_confirm_open)) }
            }
        }
    }
}

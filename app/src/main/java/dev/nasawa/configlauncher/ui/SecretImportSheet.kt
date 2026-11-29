package dev.nasawa.configlauncher.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.nasawa.configlauncher.R
import dev.nasawa.configlauncher.secrets.SecretEntry
import dev.nasawa.configlauncher.secrets.SecretImport

/**
 * The `secrets.import.json` prompt (#367 RW-7b, reflow-widgets.md §6.6). It lists names and origins, never values (the
 * [rows] hold none), and marks a row that would replace a stored secret. `Import and delete file` is the primary
 * button. The three buttons wrap onto more lines on a narrow screen or a large font instead of being cut.
 * Swiping the sheet away is `Not now`: the file stays and the prompt returns on the next load.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SecretImportSheet(rows: List<SecretImport.Row>, onImport: () -> Unit, onDelete: () -> Unit, onNotNow: () -> Unit) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val title = stringResource(R.string.import_title)
    ModalBottomSheet(onDismissRequest = onNotNow, sheetState = sheet, modifier = Modifier.semantics { paneTitle = title }) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
            Spacer(Modifier.height(8.dp))
            Text(stringResource(R.string.import_body), style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(12.dp))
            for (r in rows) ImportRow(r)
            Spacer(Modifier.height(8.dp))
            Text(stringResource(R.string.import_footnote), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(16.dp))
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onNotNow) { Text(stringResource(R.string.import_not_now)) }
                TextButton(onDelete) { Text(stringResource(R.string.import_delete)) }
                Button(onImport) { Text(stringResource(R.string.import_ok)) }
            }
        }
    }
}

@Composable
private fun ImportRow(r: SecretImport.Row) {
    val origin = SecretEntry.displayOrigin(r.origin)
    val old = r.oldOrigin?.let(SecretEntry::displayOrigin)
    val spoken = when (r.kind) {
        SecretImport.Kind.New -> stringResource(R.string.import_row_a11y, r.name, origin)
        SecretImport.Kind.Replace -> stringResource(R.string.import_row_replace_a11y, r.name, origin)
        SecretImport.Kind.Rebind -> stringResource(R.string.import_row_rebind_a11y, old ?: "", origin)
    }
    // One TalkBack stop per row, read as the spec writes it (a rebind row is read as its sentence alone).
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp).clearAndSetSemantics { contentDescription = spoken }) {
        Text(stringResource(R.string.import_row, r.name, origin), style = MaterialTheme.typography.bodyLarge)
        when (r.kind) {
            SecretImport.Kind.New -> {}
            SecretImport.Kind.Replace -> Text(stringResource(R.string.import_row_replace), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            SecretImport.Kind.Rebind -> Text(stringResource(R.string.import_row_rebind, old ?: "", origin), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

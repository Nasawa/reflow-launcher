package dev.nasawa.configlauncher.ui

import androidx.compose.foundation.layout.Column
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
import androidx.compose.material3.ButtonDefaults
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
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
 * button. Swiping the sheet away is `Not now`: the file stays and the prompt returns on the next load.
 * Buttons: [ImportButtons]. Keyboard or D-pad focus starts on `Not now` (the safe choice, as Cancel on the Forget
 * sheet); TalkBack starts on the title, the first thing in the sheet.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SecretImportSheet(rows: List<SecretImport.Row>, onImport: () -> Unit, onDelete: () -> Unit, onNotNow: () -> Unit) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val title = stringResource(R.string.import_title)
    val notNowFocus = remember { FocusRequester() }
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
            ImportButtons(listOf(
                ImportButton(stringResource(R.string.import_not_now), onNotNow, focus = notNowFocus),
                ImportButton(stringResource(R.string.import_delete), onDelete),
                ImportButton(stringResource(R.string.import_ok), onImport, primary = true),
            ))
        }
    }
    FocusNotNow(notNowFocus)
}

/**
 * The same sheet with no rows, for a file that can't be used (`import_unreadable_title` and `_body`, the synced-copy
 * footnote, `Delete file` in the error colour and `Not now`). `Delete file` removes it without reading it; `Not now`
 * leaves it (the can't-be-read warning stays in the Warnings list). Same buttons layout and initial focus as [SecretImportSheet].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SecretImportUnreadableSheet(onDelete: () -> Unit, onNotNow: () -> Unit) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val title = stringResource(R.string.import_unreadable_title)
    val notNowFocus = remember { FocusRequester() }
    ModalBottomSheet(onDismissRequest = onNotNow, sheetState = sheet, modifier = Modifier.semantics { paneTitle = title }) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
            Spacer(Modifier.height(8.dp))
            Text(stringResource(R.string.import_unreadable_body), style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(8.dp))
            Text(stringResource(R.string.import_footnote), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(16.dp))
            ImportButtons(listOf(
                ImportButton(stringResource(R.string.import_not_now), onNotNow, focus = notNowFocus),
                ImportButton(stringResource(R.string.import_delete_unreadable), onDelete, destructive = true),
            ))
        }
    }
    FocusNotNow(notNowFocus)
}

/** Once the requester is attached, a frame at a time (a timed delay fails in touch mode, #380). */
@Composable
internal fun FocusNotNow(f: FocusRequester) {
    LaunchedEffect(Unit) {
        // The sheet's content joins the tree a frame or two after this runs, and requesting focus before the button is attached throws, so retry per frame.
        repeat(20) {
            androidx.compose.runtime.withFrameNanos { }
            if (runCatching { f.requestFocus() }.getOrDefault(false)) return@LaunchedEffect
        }
    }
}

/** One button: [primary] is the filled one, [destructive] has the error colour, [focus] the one that starts focused. */
class ImportButton(val label: String, val onClick: () -> Unit, val primary: Boolean = false, val destructive: Boolean = false, val focus: FocusRequester? = null, val safe: SafeInitialFocusState? = null, val modifier: Modifier = Modifier)

/**
 * The buttons, given in row order (`Not now` first). They never wrap a label: each is one line. If they all fit on one
 * row they sit on it, right-aligned, in that order. If not, they are **stacked full width, one per line, in the
 * reverse order**: the primary action first and `Not now` last (`Import and delete file`, `Delete file without
 * importing`, `Not now`; `Delete file`, `Not now` on the two-button sheet). Never part on a row and part stacked.
 */
@Composable
fun ImportButtons(buttons: List<ImportButton>, modifier: Modifier = Modifier) {
    val gap = 8.dp
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val style = MaterialTheme.typography.labelLarge
    // Each label's width on one line, plus the button's own padding: what that button needs to show it unbroken.
    val natural = buttons.map { b ->
        val text = measurer.measure(b.label, style, softWrap = false, maxLines = 1).size.width
        val pad = with(density) { (if (b.primary) ButtonDefaults.ContentPadding else ButtonDefaults.TextButtonContentPadding).let { it.calculateLeftPadding(LayoutDirection.Ltr) + it.calculateRightPadding(LayoutDirection.Ltr) }.roundToPx() }
        maxOf(text + pad + 2, with(density) { ButtonDefaults.MinWidth.roundToPx() })
    }
    Layout(content = {
        for (b in buttons) {
            val m = b.modifier.then(if (b.safe != null) Modifier.safeInitialFocus(b.safe, b.onClick) else if (b.focus != null) Modifier.focusRequester(b.focus) else Modifier)
            val label: @Composable () -> Unit = { Text(b.label, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) }
            when {
                b.primary -> Button(b.onClick, m, content = { label() })
                b.destructive -> TextButton(b.onClick, m, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error), content = { label() })
                else -> TextButton(b.onClick, m, content = { label() })
            }
        }
    }, modifier = modifier.fillMaxWidth()) { measurables, c ->
        val g = gap.roundToPx()
        val width = c.maxWidth
        val rowWidth = natural.sum() + g * (natural.size - 1)
        if (rowWidth <= width) {
            val ps = measurables.mapIndexed { i, m -> m.measure(Constraints(minWidth = natural[i], maxWidth = natural[i])) }
            val h = ps.maxOf { it.height }
            layout(width, h) {
                var x = width - rowWidth
                for (p in ps) { p.placeRelative(x, (h - p.height) / 2); x += p.width + g }
            }
        } else {
            val ps = measurables.map { it.measure(Constraints(minWidth = width, maxWidth = width)) }
            val order = ps.asReversed()
            val h = order.sumOf { it.height } + g / 2 * (order.size - 1)
            layout(width, h) {
                var y = 0
                for (p in order) { p.placeRelative(0, y); y += p.height + g / 2 }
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
        SecretImport.Kind.OtherOrigin -> stringResource(R.string.import_row_other_origin_a11y, r.name, origin, old ?: "")
    }
    // One TalkBack stop per row, read as the spec writes it (a row whose name is stored for another origin is read as the name, the new origin, will be added, and which one stays).
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp).clearAndSetSemantics { contentDescription = spoken }) {
        Text(stringResource(R.string.import_row, r.name, origin), style = MaterialTheme.typography.bodyLarge)
        when (r.kind) {
            SecretImport.Kind.New -> {}
            SecretImport.Kind.Replace -> Text(stringResource(R.string.import_row_replace), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            SecretImport.Kind.OtherOrigin -> Text(stringResource(R.string.import_row_other_origin, old ?: "", origin), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

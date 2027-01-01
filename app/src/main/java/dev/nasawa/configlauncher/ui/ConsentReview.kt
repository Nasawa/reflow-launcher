package dev.nasawa.configlauncher.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.nasawa.configlauncher.R
import dev.nasawa.configlauncher.consent.Consent
import dev.nasawa.configlauncher.consent.ConsentUi
import dev.nasawa.configlauncher.consent.ConsentUi.Line
import dev.nasawa.configlauncher.consent.SecretActions
import dev.nasawa.configlauncher.consent.SecretStates
import dev.nasawa.configlauncher.secrets.SecretEntry

/**
 * `10:42` today, a date otherwise (§17.13 time placeholders), in [locale]'s digits (#456: Latin when the sentence around it is
 * the English fallback, as #431 does for counts). The same rule as `DateUtils.formatSameDayTime`, with the locale given.
 */
fun consentTime(t: Long, locale: java.util.Locale = java.util.Locale.getDefault(), now: Long = System.currentTimeMillis()): String {
    val day = { ms: Long -> java.util.Calendar.getInstance().apply { timeInMillis = ms }.let { it.get(java.util.Calendar.YEAR) * 1000 + it.get(java.util.Calendar.DAY_OF_YEAR) } }
    val f = if (day(t) == day(now)) java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT, locale) else java.text.DateFormat.getDateInstance(java.text.DateFormat.SHORT, locale)
    return f.format(java.util.Date(t))
}

/**
 * #456: a review or detail source line (`in launcher.json · 10:42`, plus ` · says "Alex"`). The time is in the digits of the
 * resource that was used, and the whole line is one LTR run when it is the English fallback in an RTL layout, so the time
 * and the punctuation around it keep their order.
 */
@Composable
internal fun sourceLine(@androidx.annotation.StringRes id: Int, at: Long, author: String?, now: Long = System.currentTimeMillis()): String {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val resolved = ctx.resources.getString(id)
    val english = ResourceLocale.englishResources(ctx).getString(id)
    val locale = ResourceLocale.digitsLocale(resolved, english, ResourceLocale.locale(ctx.resources))
    val line = withAuthor(stringResource(id, consentTime(at, locale, now)), author)
    return ResourceLocale.wrapEnglishFallback(line, resolved, english, androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl)
}

/**
 * #467: one permissions-history line (`10:42 · Allowed`): the time in the digits of the resource used, the whole line one LTR
 * run when it is the English fallback in an RTL layout (the same rule as [sourceLine]).
 */
@Composable
internal fun historyLine(at: Long, what: String): String {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val id = R.string.history_entry
    val resolved = ctx.resources.getString(id)
    val english = ResourceLocale.englishResources(ctx).getString(id)
    val locale = ResourceLocale.digitsLocale(resolved, english, ResourceLocale.locale(ctx.resources))
    val line = stringResource(id, consentTime(at, locale), what)
    return ResourceLocale.wrapEnglishFallback(line, resolved, english, androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl)
}

/** The locale's list format (`a, b and c`). */
internal fun joinList(items: List<String>): String = android.icu.text.ListFormatter.getInstance().format(items)

/** Host or secret line, then the secret state if there is one, joined with a comma. A saved secret has no state and no trailing punctuation. */
internal fun joinHostAndState(line: String, state: String?): String = if (state == null) line else "$line, $state"

@Composable
private fun secondary() = MaterialTheme.colorScheme.onSurfaceVariant

@Composable
private fun whereText(w: ConsentUi.Where?) = w?.let { ResourceLocale.string(androidx.compose.ui.platform.LocalContext.current, R.string.review_row_where, it.page, it.w, it.h) }

/** `in launcher.json · 10:42`, plus ` · says "Alex"` only when `author` is present (Q-C4). */
@Composable
private fun withAuthor(source: String, author: String?) = consentText(author)?.let { stringResource(R.string.author_inline, source, it) } ?: source

// ---- B9, count chip (§17.4) ----

/**
 * B9's colours are fixed, not themed: a #263238 banner with white text. `Review` is the dark-scheme primary #D0BCFF
 * in both themes (7.7:1), since the light primary #6750A4 is only 2.0:1 on it (#182, Grace).
 */
object B9Colors {
    val background = Color(0xFF263238)
    val review = Color(0xFFD0BCFF)
}

/**
 * B9: lowest-priority notice, `Review` · `×` (collapses to the chip). Polite live region, announced once.
 *
 * #469: with [tab], `Review` then `×` are Tab stops in the page walk (after the top bar, before the page). The row is its
 * own TalkBack traversal group read in order: the text, `Review`, then `×`. Without it TalkBack sorts the row by screen
 * position, which in a right-to-left locale read `×`, `Review`, then the text.
 */
@Composable
internal fun B9Banner(count: Int, onReview: () -> Unit, onDismiss: () -> Unit, tab: HomeTab? = null) {
    if (tab != null) androidx.compose.runtime.DisposableEffect(tab) {
        tab.bannerShown = true
        onDispose { tab.bannerLeft() }
    }
    Row(
        Modifier.fillMaxWidth().padding(8.dp).background(B9Colors.background, RoundedCornerShape(8.dp)).padding(horizontal = 10.dp)
            .semantics { liveRegion = LiveRegionMode.Polite; isTraversalGroup = true },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Shield(Color.White, 18.dp)
        Spacer(Modifier.width(8.dp))
        Text(localQuantityBidi(R.plurals.b9_widgets_review, count), color = Color.White,
            modifier = Modifier.weight(1f).semantics { traversalIndex = B9_TEXT_TRAVERSAL }, style = MaterialTheme.typography.bodySmall)
        TextButton(onReview, (tab?.bannerReviewStop() ?: Modifier).semantics { traversalIndex = B9_REVIEW_TRAVERSAL },
            colors = androidx.compose.material3.ButtonDefaults.textButtonColors(contentColor = B9Colors.review)) { Text(stringResource(R.string.b9_review)) }
        val dismiss = stringResource(R.string.b9_dismiss_a11y)
        // #492 item 6a: the glyph is cleared from the merged node, so TalkBack says "Dismiss" and not "Dismiss, Multiplication sign". The
        // button keeps its role and its click action.
        TextButton(onDismiss, (tab?.bannerDismissStop() ?: Modifier).semantics { contentDescription = dismiss; traversalIndex = B9_DISMISS_TRAVERSAL }) {
            Text("×", Modifier.clearAndSetSemantics { }, color = Color.White)
        }
    }
}

/** #469: the banner's TalkBack order inside its row, whatever the layout direction. */
internal const val B9_TEXT_TRAVERSAL = 0f
internal const val B9_REVIEW_TRAVERSAL = 1f
internal const val B9_DISMISS_TRAVERSAL = 2f

/**
 * Count chip: 20 dp pill at the top end of the banner slot, shield + number, tap → review list. The tap target is the
 * clickable box itself, at least 48 × 48 dp (ux.md §12), with the pill centred in it; nothing outside it is padding.
 */
@Composable
fun ReviewCountChip(count: Int, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val said = localQuantity(R.plurals.chip_review_a11y, count)
    Box(
        modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).clickable(onClick = onClick).clearAndSetSemantics {
            contentDescription = said; liveRegion = LiveRegionMode.Polite; onClick { onClick(); true }
        }.padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(Modifier.height(20.dp).background(Color(0xCC263238), RoundedCornerShape(10.dp)).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Shield(Color.White, 12.dp)
            Spacer(Modifier.width(4.dp))
            Text("$count", color = Color.White, style = MaterialTheme.typography.labelSmall)
        }
    }
}

// ---- Review list `Widget permissions` (§17.4) ----

@Composable
private fun FullScreen(title: String, onDismiss: () -> Unit, snack: @Composable () -> Unit = {}, dialogViewSink: Array<android.view.View?>? = null, content: @Composable ColumnScope.() -> Unit) {
    Dialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false)) {
        dialogViewSink?.let { sink -> sink[0] = LocalView.current }
        RecordWindowTouches()
        Surface(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().systemBarsPadding()) {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    val back = stringResource(R.string.back_a11y)
                    TextButton(onDismiss, Modifier.clearAndSetSemantics {
                        contentDescription = back
                        role = Role.Button
                        onClick { onDismiss(); true }
                    }) { Text("←") }
                    Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading(); paneTitle = title })
                }
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp), content = content)
            }
            // Pinned to the bottom of the screen, outside the scroll, so it's on-screen at 320 dp, large font or a long page.
            Box(Modifier.align(Alignment.BottomCenter).padding(8.dp)) { snack() }
            }
        }
    }
}

@Composable
private fun Section(header: String, modifier: Modifier = Modifier) {
    Text(header, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 16.dp, bottom = 4.dp).then(modifier).semantics { heading() })
}

/** No `Allow all` (Q-D2): each widget gets its own decision. Needs-OK rows open the prompt, the others the detail. */
@Composable
fun ReviewScreen(review: ConsentUi.Review, onNeeds: (String) -> Unit, onOpen: (String) -> Unit, onDismiss: () -> Unit,
                 notice: String? = null, snack: ConsentSnack? = null, onUndo: () -> Unit = {}) {
    // [snack]: a detail page's Undo, still live after that page closed (§17.6).
    FullScreen(stringResource(R.string.review_title), onDismiss, snack = { snack?.let { ConsentSnackbar(it, onUndo) } ?: notice?.let { NoticeSnack(it) } }) {
        if (review.empty) Text(localStringBidi(R.string.review_empty), color = secondary(), modifier = Modifier.padding(top = 24.dp))
        if (review.needs.isNotEmpty()) {
            Section(localStringBidi(R.string.review_section_needs, review.needs.size))
            review.needs.forEach { r -> ReviewRow(r) { onNeeds(r.id) } }
        }
        if (review.allowed.isNotEmpty()) {
            Section(localStringBidi(R.string.review_section_allowed, review.allowed.size))
            review.allowed.forEach { r -> ReviewRow(r) { onOpen(r.id) } }
        }
        if (review.off.isNotEmpty()) {
            Section(localStringBidi(R.string.review_section_off, review.off.size))
            review.off.forEach { r -> ReviewRow(r) { onOpen(r.id) } }
        }
    }
}

@Composable
private fun ReviewRow(r: ConsentUi.Row, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClick = onClick).padding(vertical = 8.dp).semantics(mergeDescendants = true) {}) {
        Text(consentText(r.title) ?: r.id, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        whereText(r.where)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = secondary()) }
        if (r.secretStates.isNotEmpty()) {
            // One spoken/visible line per secret: cap_secret, then the state if any, comma-joined. A saved secret has no trailing comma.
            r.secretStates.forEach { (name, origin, state) ->
                val line = stringResource(R.string.cap_secret, name, ConsentUi.netHost(origin))
                Text(joinHostAndState(line, secretStateLabel(state, origin)), style = MaterialTheme.typography.bodySmall, color = secondary())
            }
        } else if (r.hosts.isNotEmpty()) Text(joinList(r.hosts), style = MaterialTheme.typography.bodySmall, color = secondary())
        when (r.state) {
            Consent.State.NeedsApproval, Consent.State.NeedsApprovalAgain -> {
                if (r.news.isNotEmpty()) Text(stringResource(R.string.review_row_new, joinList(r.news.map { nounText(it) })), style = MaterialTheme.typography.bodySmall)
                r.changed?.let { Text(sourceLine(R.string.review_source_file, it, r.author), style = MaterialTheme.typography.bodySmall, color = secondary()) }
            }
            Consent.State.Allowed -> if (r.chips.isNotEmpty()) Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                r.chips.forEach { c ->
                    Text(stringResource(when (c) { ConsentUi.Chip.Show -> R.string.chip_show; ConsentUi.Chip.Open -> R.string.chip_open; ConsentUi.Chip.Internet -> R.string.chip_internet }), style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 2.dp))
                }
            }
            Consent.State.Off -> {}
        }
    }
}

@Composable
private fun nounText(n: ConsentUi.Noun) = stringResource(when (n) {
    ConsentUi.Noun.Data -> R.string.review_noun_data
    ConsentUi.Noun.Apps -> R.string.review_noun_apps
    ConsentUi.Noun.Links -> R.string.review_noun_links
    ConsentUi.Noun.Internet -> R.string.review_noun_internet
})

// ---- Widget detail (§17.6) ----

/**
 * A consent snackbar (§17.6): text, optional Undo, and how long it stays. HomeScreen holds and times it, so its Undo
 * outlives the detail page: it moves to the review list or home when the page closes (Grace #164 recheck (5)).
 */
data class ConsentSnack(val text: String, val undo: (() -> Unit)?, val ms: Long, val widgetId: String? = null)

/**
 * HomeScreen's [ConsentSnack] state. It's held here, above the detail page and review list, so leaving them keeps
 * the Undo. It shows on its own widget's detail page (#173: never on another widget's), else over the review list,
 * else at home. [rememberConsentSnackHost] times it out.
 */
@Stable
class ConsentSnackHost {
    var snack by mutableStateOf<ConsentSnack?>(null)
        private set
    fun show(s: ConsentSnack) { snack = s }
    /** `Undo`: clears the snack, then puts things back. */
    fun undo() { snack?.let { s -> snack = null; s.undo?.invoke() } }
    fun expire(s: ConsentSnack) { if (snack == s) snack = null }
    fun forDetail(id: String) = snack?.takeIf { it.widgetId == null || it.widgetId == id }
    fun forReview(detailFor: String?) = snack.takeIf { detailFor == null }
    fun forHome(detailFor: String?, reviewOpen: Boolean) = snack.takeIf { detailFor == null && !reviewOpen }
}

@Composable
fun rememberConsentSnackHost(): ConsentSnackHost {
    val host = remember { ConsentSnackHost() }
    host.snack?.let { s -> LaunchedEffect(s) { kotlinx.coroutines.delay(s.ms); host.expire(s) } }
    return host
}

/** Shows a [ConsentSnack]; `Undo` calls [onUndo], which clears the snack and runs its undo. Polite live region. */
@Composable
fun ConsentSnackbar(s: ConsentSnack, onUndo: () -> Unit, modifier: Modifier = Modifier) =
    Snackbar(modifier.semantics { liveRegion = LiveRegionMode.Polite },
        action = s.undo?.let { { TextButton(onUndo, colors = snackbarActionColors()) { Text(stringResource(R.string.merge_undo)) } } },
    ) { Text(s.text) }

/** #414: the http privacy note under a detail-page line. A link uses `cap_http_note_link`; a Connect or Secret line uses `cap_http_note` with the origin as the host. */
@Composable
private fun httpNotes(l: Line) {
    // #417 / Grace #416: Connect lines also get `cap_private_note` for a literal LAN http origin or localhost, same helper as the Allow sheet.
    val notes = when (l.kind) {
        Line.Kind.OpenSource -> listOf(stringResource(R.string.cap_http_note_link, l.arg ?: "")).takeIf { l.http }.orEmpty()
        Line.Kind.Net -> l.origins.filter { it.startsWith("http://") }.flatMap { o ->
            listOf(stringResource(if (ConsentUi.loopbackOrigin(o)) R.string.cap_http_note_loopback else R.string.cap_http_note, ConsentUi.netHost(o))) +
                if (ConsentUi.privateNote(o)) listOf(stringResource(R.string.cap_private_note, ConsentUi.netHost(o))) else emptyList()
        }
        Line.Kind.Secret -> listOf(stringResource(if (ConsentUi.loopbackOrigin(l.origin ?: "")) R.string.cap_http_note_loopback else R.string.cap_http_note, ConsentUi.netHost(l.origin ?: ""))).takeIf { l.http }.orEmpty()
        else -> emptyList()
    }
    notes.forEach { note ->
        Text("▲ $note", style = MaterialTheme.typography.bodySmall, color = secondary(),
            modifier = Modifier.padding(start = 10.dp).clearAndSetSemantics { contentDescription = note })
    }
}

/**
 * Header, `This widget can:`, history, `Approved on this phone:`, `Always allowed sites`, then Turn off / Allow and
 * `Forget approval`. Nothing here writes launcher.json: consent is device-local. [onTurnOff] and [onRemoveSite]
 * return their Undo, or null when there's nothing to put back. [notice] is the home's changed-card snackbar.
 * [snack] is the caller's: the page sets it with [onSnack] and shows it, `Undo` calls [onUndo].
 */
@Composable
fun DetailScreen(d: ConsentUi.Detail, appLabel: (String) -> String, onTurnOff: () -> (() -> Unit)?, onAllow: () -> Unit,
                 onForget: () -> Unit, onRemoveSite: (String) -> (() -> Unit)?, onDismiss: () -> Unit,
                 snack: ConsentSnack?, onSnack: (ConsentSnack) -> Unit, onUndo: () -> Unit, notice: String? = null,
                 /** RW-10: the secret rows' actions. Null (or below level 7): a secret line is plain text, as any other. */
                 secrets: SecretActions? = null,
                 /** #371 TOFU M4: reopen the first-pin / re-pin sheet for a waiting `https://` origin. */
                 onReviewCert: (String) -> Unit = {},
                 /** #371 TOFU M4: forget a pinned certificate for an `https://` origin. */
                 onForgetCert: (String) -> Unit = {},
                 /** Optional override for copying a pinned fingerprint (defaults to ClipboardManager). */
                 onCopyCert: ((String) -> Unit)? = null,
                 /** Recheck 24 group 2 (L): a first-pin or changed-certificate sheet is showing. */
                 certPromptShowing: Boolean = false) {
    val title = consentText(d.title) ?: d.id
    val res = androidx.compose.ui.platform.LocalResources.current
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val rtl = androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl
    var confirmForget by remember { mutableStateOf(false) }
    // RW-10: one re-enter sheet and one Forget confirm at a time, for the one row that was tapped (no picker, no queue).
    var entering by remember { mutableStateOf<SecretEntry.Request?>(null) }
    var forgetting by remember { mutableStateOf<Pair<String, String>?>(null) }
    var forgettingCert by remember { mutableStateOf<String?>(null) }
    /** Recheck 24 group 2 (L): origin whose Review certificate row opened the cert prompt now showing, if any. */
    var certPromptRow by remember { mutableStateOf<String?>(null) }
    var restoreFocus by remember { mutableStateOf<Pair<String, String>?>(null) }
    // Index of the forgotten unused Approved secret in that section, captured before the value is removed.
    var restoreIndex by remember { mutableStateOf(-1) }
    // Bumped on each Forget/Cancel so the restore effect is not cancelled by clearing its own key.
    var restoreTick by remember { mutableStateOf(0) }
    val rowFocus = remember { mutableMapOf<Pair<String, String>, FocusRequester>() }
    val rowSemantics = remember { mutableMapOf<Pair<String, String>, SemanticsIdHolder>() }
    fun focusOf(key: Pair<String, String>) = rowFocus.getOrPut(key) { FocusRequester() }
    fun semanticsOf(key: Pair<String, String>) = rowSemantics.getOrPut(key) { SemanticsIdHolder() }
    val certPromptOpen = certPromptShowing
    var certPromptWasOpen by remember { mutableStateOf(false) }
    LaunchedEffect(certPromptOpen) {
        val row = certPromptRow
        if (certPromptWasOpen && !certPromptOpen && row != null) {
            certPromptRow = null
            // The prompt's window dismissal moves focus to Back; put it back on the row over a few frames.
            repeat(6) {
                androidx.compose.runtime.withFrameNanos { }
                runCatching { focusOf("cert-review" to row).requestFocus() }
                val holder = semanticsOf("cert-review" to row)
                if (holder.attached) requestAccessibilityFocus(holder)
            }
        }
        certPromptWasOpen = certPromptOpen
    }
    /** Unused Approved-section secrets that still have a stored value, in section order. */
    fun unusedStoredApprovedKeys(): List<Pair<String, String>> = d.approved.mapNotNull { (l, notUsed) ->
        val k = if (l.kind == Line.Kind.Secret) l.arg.orEmpty() to l.origin.orEmpty() else null
        k?.takeIf { notUsed && (d.secrets[it] ?: SecretStates.State.Missing) != SecretStates.State.Missing }
    }
    fun askForget(key: Pair<String, String>) {
        // Focus the row first so closing the confirm (Cancel or Forget) lands back here, not on Back.
        runCatching { focusOf(key).requestFocus() }
        forgetting = key
    }
    val rows = secrets?.takeIf { it.enabled }
    val dialogView = remember { arrayOfNulls<android.view.View>(1) }
    val certBlock: @Composable (String) -> Unit = { certOrigin ->
                // #371 TOFU M4 (§8.3, §8.5): waiting state + reopen button, and pinned fingerprint block + Forget certificate.
                val certWait = certOrigin?.let { d.certWaits[it] }
                val certPin = certOrigin?.let { d.certPins[it] }
                if (certOrigin != null && certWait != null) {
                    val shown = SecretEntry.displayOrigin(certOrigin)
                    val statusRes = when (certWait) {
                        dev.nasawa.configlauncher.fetch.CertWaits.Why.NeedsPin -> R.string.cert_needs_pin_status
                        dev.nasawa.configlauncher.fetch.CertWaits.Why.CertChanged -> R.string.cert_paused_status
                    }
                    val btnRes = when (certWait) {
                        dev.nasawa.configlauncher.fetch.CertWaits.Why.NeedsPin -> R.string.cert_trust_review
                        dev.nasawa.configlauncher.fetch.CertWaits.Why.CertChanged -> R.string.cert_changed_review
                    }
                    val btnA11y = when (certWait) {
                        dev.nasawa.configlauncher.fetch.CertWaits.Why.NeedsPin -> stringResource(R.string.cert_trust_review_a11y, shown)
                        dev.nasawa.configlauncher.fetch.CertWaits.Why.CertChanged -> stringResource(R.string.cert_changed_review_a11y, shown)
                    }
                    Text(stringResource(statusRes), style = MaterialTheme.typography.bodySmall, color = secondary(), modifier = Modifier.padding(start = 10.dp))
                    // Recheck 24 group 2 (L): the row the first-pin or changed sheet was opened from, to return focus to it.
                    // Grace #571 B3: the focus requester sits on this row's own clickable, so the row is one Tab stop,
                    // Enter on it opens the prompt, and focus return lands on that same stop.
                    androidx.compose.foundation.layout.Box(
                        Modifier.padding(start = 4.dp)
                            .focusRequester(focusOf("cert-review" to certOrigin))
                            .clickable { certPromptRow = certOrigin; onReviewCert(certOrigin) }
                            .semanticsId(semanticsOf("cert-review" to certOrigin)).clearAndSetSemantics {
                        contentDescription = btnA11y; role = Role.Button
                        // Grace #571 B2: an accessibility click (TalkBack, Switch Access) runs this action, not the button's onClick,
                        // so the row is recorded here too.
                        onClick { certPromptRow = certOrigin; onReviewCert(certOrigin); true }
                    },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            stringResource(btnRes),
                            color = MaterialTheme.colorScheme.primary,
                            style = MaterialTheme.typography.labelLarge,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        )
                    }
                }
                if (certOrigin != null && certPin != null) {
                    val shown = SecretEntry.displayOrigin(certOrigin)
                    val copyFn: (String) -> Unit = onCopyCert ?: { text ->
                        ctx.getSystemService(android.content.ClipboardManager::class.java)
                            ?.setPrimaryClip(android.content.ClipData.newPlainText("SHA-256", text))
                    }
                    Column(Modifier.padding(start = 10.dp, top = 4.dp, bottom = 4.dp)) {
                        FingerprintBlock(
                            // Recheck 22 slice 8 (row 462): a still-pinned origin whose certificate changed shows the pinned
                            // fingerprint as the previously trusted one, under the waiting row.
                            label = stringResource(if (certWait == dev.nasawa.configlauncher.fetch.CertWaits.Why.CertChanged) R.string.pin_prev_sha_label else R.string.pin_sha_label),
                            sha256 = certPin,
                            onCopy = copyFn,
                        )
                        val forgetA11y = stringResource(R.string.cert_forget_a11y, shown)
                        TextButton({ forgettingCert = certOrigin }, Modifier.clearAndSetSemantics {
                            contentDescription = forgetA11y; role = Role.Button; onClick { forgettingCert = certOrigin; true }
                        }) { Text(stringResource(R.string.cert_forget), color = MaterialTheme.colorScheme.error) }
                    }
                }
    }
    FullScreen(title, onDismiss, snack = {
        snack?.let { ConsentSnackbar(it, onUndo) } ?: notice?.let { NoticeSnack(it) }
    }, dialogViewSink = dialogView) {
        whereText(d.where)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = secondary()) }
        d.changed?.let { Text(sourceLine(R.string.detail_changed_file, it, d.author), style = MaterialTheme.typography.bodySmall, color = secondary()) }

        Section(stringResource(R.string.consent_can))
        d.lines.forEach { (l, allowed) ->
            val key = if (l.kind == Line.Kind.Secret) l.arg.orEmpty() to l.origin.orEmpty() else null
            val state = key?.let { d.secrets[it] }
            Column(Modifier.padding(vertical = 4.dp).then(if (key != null) Modifier.focusRequester(focusOf(key)).focusable() else Modifier)) {
                Column(Modifier.semantics(mergeDescendants = true) {}.then(if (key != null) Modifier.semanticsId(semanticsOf(key)) else Modifier)) {
                    val spoken = lineText(l, appLabel)
                    Row {
                        Text("· ", Modifier.clearAndSetSemantics { })
                        Text(spoken)
                    }
                    if (allowed) Text(stringResource(R.string.detail_status_allowed), style = MaterialTheme.typography.bodySmall, color = secondary(), modifier = Modifier.padding(start = 10.dp))
                    // #414: only a link-tap line uses `cap_http_note_link`. Connect and Secret use `cap_http_note` with the origin, as the Allow sheet does.
                    httpNotes(l)
                    if (rows != null && state != null) SecretStateText(state, key!!.second)
                }
                if (rows != null && state != null) SecretButtons(state, key!!.first, key.second,
                    onEnter = { entering = rows.request(key.first, key.second, title) },
                    onSend = { rows.askHttp(title, key.first, key.second) },
                    onForget = { askForget(key) })
                // Recheck 21 slice 6: after `Forget approval` the origin is no longer under "Approved on this phone"; keep its
                // waiting state and pinned block (Copy, Forget certificate) here, under the origin the card still declares.
                if (d.approved.isEmpty()) l.origins.filter { it.startsWith("https://") }.forEach { certBlock(it) }
            }
        }

        if (d.history.isNotEmpty()) {
            // Quiet: never a badge or dot.
            Section(stringResource(R.string.detail_history))
            d.history.forEach { e -> Text(historyLine(e.at, historyText(d.id, e, appLabel)), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 2.dp)) }
        }

        val approvedHeading = "approved-heading" to ""
        if (d.approved.isNotEmpty()) {
            Section(
                stringResource(R.string.detail_approved),
                Modifier.focusRequester(focusOf(approvedHeading)).focusable().semanticsId(semanticsOf(approvedHeading)),
            )
            d.approved.forEach { (l, notUsed) ->
                val key = if (l.kind == Line.Kind.Secret) l.arg.orEmpty() to l.origin.orEmpty() else null
                // #428: a secret the file still declares is restored to its row under "This widget can"; only a stored secret
                // the file no longer declares (forgotten from this section) gets the restore target here, so one key never
                // has two holders.
                val approvedKey = key?.takeIf { notUsed && (d.secrets[it] ?: SecretStates.State.Missing) != SecretStates.State.Missing }
                Column(Modifier.padding(vertical = 2.dp).then(if (approvedKey != null) Modifier.focusRequester(focusOf(approvedKey)).focusable() else Modifier)) {
                    Column(Modifier.semantics(mergeDescendants = true) {}.then(if (approvedKey != null) Modifier.semanticsId(semanticsOf(approvedKey)) else Modifier)) {
                        val spoken = lineText(l, appLabel)
                        Row {
                            Text("· ", style = MaterialTheme.typography.bodySmall, modifier = Modifier.clearAndSetSemantics { })
                            Text(spoken, style = MaterialTheme.typography.bodySmall)
                        }
                        if (notUsed) Text(stringResource(if (key != null) R.string.secret_state_unused else R.string.detail_not_used), style = MaterialTheme.typography.bodySmall, color = secondary(), modifier = Modifier.padding(start = 10.dp))
                    }
                    // A secret the file no longer declares keeps its row while its value is stored, so it can still be forgotten.
                    if (rows != null && notUsed && key != null && (d.secrets[key] ?: SecretStates.State.Missing) != SecretStates.State.Missing)
                        ForgetSecretButton(key.first, key.second) { askForget(key) }
                    if (l.kind == Line.Kind.Net) l.origins.filter { it.startsWith("https://") }.forEach { certBlock(it) }
                }
            }
        }

        if (d.always.isNotEmpty()) {
            Section(stringResource(R.string.detail_always_header))
            d.always.forEach { o ->
                val host = ConsentUi.host(o)
                val a11y = stringResource(R.string.detail_site_remove_a11y, host)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(host, modifier = Modifier.weight(1f))
                    TextButton({
                        val undo = onRemoveSite(o)
                        onSnack(ConsentSnack(ResourceLocale.stringBidi(ctx, R.string.site_removed_snack, rtl, host), undo, UndoSnack.DURATION_MS, d.id))
                    }, Modifier.clearAndSetSemantics { contentDescription = a11y; role = Role.Button; onClick {
                        val undo = onRemoveSite(o)
                        onSnack(ConsentSnack(ResourceLocale.stringBidi(ctx, R.string.site_removed_snack, rtl, host), undo, UndoSnack.DURATION_MS, d.id))
                        true
                    } }) { Text(stringResource(R.string.detail_site_remove)) }
                }
            }
        }

        Spacer(Modifier.height(24.dp))
        if (d.state == Consent.State.Off) Button(onAllow) { Text(stringResource(R.string.detail_allow)) }
        else if (d.state == Consent.State.Allowed) Button({
            val undo = onTurnOff()
            onSnack(ConsentSnack(ResourceLocale.stringBidi(ctx, R.string.turned_off_snack, rtl, title), undo, UndoSnack.DURATION_MS, d.id))
        }) { Text(stringResource(R.string.detail_turn_off)) }
        if (d.canForget) {
            val a11y = stringResource(R.string.detail_forget_a11y, title)
            TextButton({ confirmForget = true }, Modifier.clearAndSetSemantics { contentDescription = a11y; role = Role.Button; onClick { confirmForget = true; true } }) {
                Text(stringResource(R.string.detail_forget), color = MaterialTheme.colorScheme.error)
            }
        }
        // Room to scroll the last button clear of a snackbar pinned over the bottom.
        if (snack != null || notice != null) Spacer(Modifier.height(72.dp))
    }
    entering?.let { req ->
        SecretEntrySheet(req, onSave = { typed -> rows?.save(req, typed) ?: SecretEntry.Next.ShowFailed }, onDismiss = { entering = null })
    }
    forgettingCert?.let { origin ->
        ForgetCertDialog(origin, onForget = {
            forgettingCert = null
            onForgetCert(origin)
            // §8.5: 4 s snackbar, no Undo, no History row.
            onSnack(ConsentSnack(ResourceLocale.stringBidi(ctx, R.string.cert_forget_snack, rtl), null, SHORT_SNACK_MS, d.id))
        }, onCancel = { forgettingCert = null })
    }
    forgetting?.let { (name, origin) ->
        ForgetSecretDialog(name, origin, onForget = {
            forgetting = null
            // Capture the index in the still-complete unused-stored list before forget drops the row.
            restoreIndex = unusedStoredApprovedKeys().indexOf(name to origin)
            rows?.forget(name, origin)
            // No Undo (the value is gone) and no History row (the value is shared across widgets).
            onSnack(ConsentSnack(ResourceLocale.stringBidi(ctx, R.string.secret_forget_snack, rtl), null, SHORT_SNACK_MS, d.id))
            restoreFocus = name to origin
            restoreTick++
        }, onCancel = {
            forgetting = null
            restoreFocus = name to origin
            restoreTick++
        })
    }
    // Captured inside FullScreen's Dialog so accessibility focus is requested on the dialog window, not the activity.
    LaunchedEffect(restoreTick) {
        if (restoreTick == 0) return@LaunchedEffect
        val key = restoreFocus ?: return@LaunchedEffect
        // #428: the confirm dialog's dismissal moves TalkBack to FullScreen's Back. Input focus (FocusRequester)
        // does not move TalkBack, and clearing this effect's key would cancel it before it ran. Request
        // accessibility focus on the secret row for a few frames so a later window-dismiss reset cannot win.
        // An unused Approved-section secret drops its row target when the value is gone; fall back to the next
        // still-attached approved secret row (the one after the forgotten row's old position, or the previous
        // row if it was last), or the Approved section heading.
        val approvedHeading = "approved-heading" to ""
        fun liveHolder(k: Pair<String, String>): SemanticsIdHolder? = semanticsOf(k).takeIf { it.attached }
        fun fallback(): Pair<String, String> {
            if (liveHolder(key) != null) return key
            val remaining = unusedStoredApprovedKeys().filter { liveHolder(it) != null }
            // restoreIndex was captured before the forgotten key left the list; after removal, that
            // index is the old next row, or past the end when the forgotten row was last.
            val i = restoreIndex
            return remaining.getOrNull(i) ?: remaining.getOrNull(i - 1) ?: approvedHeading
        }
        repeat(6) {
            androidx.compose.runtime.withFrameNanos { }
            val targetKey = fallback()
            runCatching { focusOf(targetKey).requestFocus() }
            val holder = semanticsOf(targetKey)
            val targetView = holder.view ?: dialogView[0]
            if (targetView != null && holder.attached) {
                requestAccessibilityFocus(holder)
            }
        }
    }
    if (confirmForget) ForgetDialog(title, onForget = {
        confirmForget = false
        onForget()
        onSnack(ConsentSnack(res.getString(R.string.forget_snack), null, SHORT_SNACK_MS, d.id))
    }, onCancel = { confirmForget = false })
}

/** Status wording under a secret line; `null` when the value is saved (`Replace` implies it). */
@Composable
private fun secretStateLabel(state: SecretStates.State, origin: String): String? = when (state) {
    SecretStates.State.Saved -> null
    SecretStates.State.Missing -> stringResource(R.string.secret_state_missing)
    SecretStates.State.Rejected -> stringResource(R.string.secret_state_rejected, SecretEntry.displayOrigin(origin))
    SecretStates.State.Waiting -> stringResource(R.string.secret_state_waiting)
}

/** What a secret row says under its line (§6.1 Secret rows): a saved value says nothing, `Replace` implies it. */
@Composable
private fun SecretStateText(state: SecretStates.State, origin: String) {
    val text = secretStateLabel(state, origin) ?: return
    Text(text, style = MaterialTheme.typography.bodySmall, color = secondary(), modifier = Modifier.padding(start = 10.dp))
}

/** Main action first, then `Forget secret` on every row with a stored value: `Replace` (saved), `Enter` (rejected), `Send unencrypted…` (waiting for the http OK); a missing row has `Enter` only. Each says its name and origin to TalkBack. */
@Composable
private fun SecretButtons(state: SecretStates.State, name: String, origin: String, onEnter: () -> Unit, onSend: () -> Unit, onForget: () -> Unit) {
    val shown = SecretEntry.displayOrigin(origin)
    Row(Modifier.padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        when (state) {
            SecretStates.State.Saved -> {
                val a11y = stringResource(R.string.secret_replace_a11y, name, shown)
                TextButton(onEnter, Modifier.clearAndSetSemantics { contentDescription = a11y; role = Role.Button; onClick { onEnter(); true } }) { Text(stringResource(R.string.secret_replace)) }
                ForgetSecretButton(name, origin, onForget)
            }
            // No stored value (Missing): `Enter` only. A Rejected or Waiting row has a stored value, so `Forget secret` follows its main action (Pragma's ruling).
            SecretStates.State.Missing, SecretStates.State.Rejected -> {
                val a11y = stringResource(R.string.secret_row_enter_a11y, name, shown)
                TextButton(onEnter, Modifier.clearAndSetSemantics { contentDescription = a11y; role = Role.Button; onClick { onEnter(); true } }) { Text(stringResource(R.string.secret_enter)) }
                if (state == SecretStates.State.Rejected) ForgetSecretButton(name, origin, onForget)
            }
            SecretStates.State.Waiting -> {
                val a11y = stringResource(R.string.http_secret_review_a11y, name, shown)
                TextButton(onSend, Modifier.clearAndSetSemantics { contentDescription = a11y; role = Role.Button; onClick { onSend(); true } }) { Text(stringResource(R.string.http_secret_review)) }
                ForgetSecretButton(name, origin, onForget)
            }
        }
    }
}

@Composable
private fun ForgetSecretButton(name: String, origin: String, onForget: () -> Unit) {
    val a11y = stringResource(R.string.secret_forget_a11y, name, SecretEntry.displayOrigin(origin))
    TextButton(onForget, Modifier.clearAndSetSemantics { contentDescription = a11y; role = Role.Button; onClick { onForget(); true } }) { Text(stringResource(R.string.secret_forget), color = MaterialTheme.colorScheme.error) }
}

/** The changed-card notice (consent_changed_snack) shown over a consent screen; HomeScreen times it out. */
@Composable
private fun NoticeSnack(text: String) = Snackbar(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) { Text(text) }

/** 4 s snackbars with no Undo: `Approval forgotten.` (§17.6) and the changed-card notice. */
const val SHORT_SNACK_MS = 4_000L

@Composable
private fun historyText(id: String, e: Consent.Event, appLabel: (String) -> String): String = when (e.kind) {
    Consent.Event.Kind.Allowed -> stringResource(R.string.history_allowed)
    Consent.Event.Kind.TurnedOff -> stringResource(R.string.history_turned_off)
    Consent.Event.Kind.TurnedOn -> stringResource(R.string.history_turned_on)
    Consent.Event.Kind.Forgotten -> stringResource(R.string.history_forgotten)
    Consent.Event.Kind.Always -> stringResource(R.string.history_always, ConsentUi.host(e.arg ?: ""))
    Consent.Event.Kind.SiteRemoved -> stringResource(R.string.history_site_removed, ConsentUi.host(e.arg ?: ""))
    Consent.Event.Kind.NoLonger -> stringResource(R.string.history_no_longer, ConsentUi.line(id, e.arg ?: "")?.let { lineText(it, appLabel) } ?: (e.arg ?: ""))
    Consent.Event.Kind.Layout -> stringResource(R.string.history_layout)
}

/** Can't be undone, so it confirms; `Cancel` has initial focus, `Forget` is in the error colour. */
@Composable
fun ForgetDialog(title: String, onForget: () -> Unit, onCancel: () -> Unit) {
    val cancelFocus = remember { FocusRequester() }
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(stringResource(R.string.forget_title, title)) },
        text = { Text(stringResource(R.string.forget_body)) },
        dismissButton = { TextButton(onCancel, Modifier.focusRequester(cancelFocus)) { Text(stringResource(R.string.forget_cancel)) } },
        confirmButton = { TextButton(onForget) { Text(stringResource(R.string.forget_confirm), color = MaterialTheme.colorScheme.error) } },
    )
    // After the first frame so the requester is attached; a timed delay fails in touch mode (#380, as LinkConfirmSheet).
    LaunchedEffect(Unit) { androidx.compose.runtime.withFrameNanos { }; runCatching { cancelFocus.requestFocus() } }
}

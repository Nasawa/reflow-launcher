package dev.nasawa.configlauncher.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.indication
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.nasawa.configlauncher.R
import dev.nasawa.configlauncher.consent.ConsentUi
import dev.nasawa.configlauncher.consent.ConsentUi.Line
import dev.nasawa.configlauncher.consent.SecretActions
import dev.nasawa.configlauncher.secrets.SecretEntry
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.ui.window.SecureFlagPolicy
import kotlinx.coroutines.flow.drop

/** Title or author for display: bidi and zero-width characters stripped (§13); null when nothing is left. */
fun consentText(s: String?): String? = s?.let { Labels.clean(it) }?.takeIf { it != "?" || s.trim() == "?" }

@Composable
internal fun reasonText(r: ConsentUi.Reason) = stringResource(when (r) {
    ConsentUi.Reason.NeedsOk -> R.string.tile_needs_ok
    ConsentUi.Reason.NeedsOkAgain -> R.string.tile_needs_ok_again
    ConsentUi.Reason.Off -> R.string.tile_off
    ConsentUi.Reason.Update -> R.string.tile_update
})

/** 24 dp shield outline (§17.3); no icon library in the app, so it's drawn. */
@Composable
internal fun Shield(color: Color, iconSize: androidx.compose.ui.unit.Dp = 24.dp, shadow: Boolean = false) = Canvas(Modifier.size(iconSize)) {
    val w = size.width; val h = size.height
    val p = Path().apply {
        moveTo(w * 0.5f, h * 0.08f); lineTo(w * 0.85f, h * 0.22f); lineTo(w * 0.85f, h * 0.48f)
        cubicTo(w * 0.85f, h * 0.72f, w * 0.68f, h * 0.86f, w * 0.5f, h * 0.94f)
        cubicTo(w * 0.32f, h * 0.86f, w * 0.15f, h * 0.72f, w * 0.15f, h * 0.48f)
        lineTo(w * 0.15f, h * 0.22f); close()
    }
    // Over the wallpaper it gets the home-label shadow (0x80 black, 1 px down), so it reads on a light wallpaper too.
    if (shadow) translate(0f, 1f) { drawPath(p, LabelShadow.color, style = Stroke(width = 2.dp.toPx())) }
    drawPath(p, color, style = Stroke(width = 2.dp.toPx()))
}

/**
 * #142 consent tile (ux.md §17.3): in a non-live widget's cells, never its content. 12 dp frame, white 12 % fill,
 * 1 dp dashed white 40 % outline; shield, title (not at 1×1 or 2×1), reason (not at 1×1). One TalkBack node.
 */
@Composable
fun ConsentTile(tile: ConsentUi.Tile, onReview: () -> Unit, modifier: Modifier = Modifier, onLongPress: () -> Unit = {},
                actions: List<CustomAccessibilityAction> = emptyList(),
                /** #469: where the touch press / release / cancel goes; the tile's ripple is drawn from it. Tests pass their own to watch it. */
                pressSource: MutableInteractionSource = remember { MutableInteractionSource() },
                /** #469: what draws the pressed state ([consentRipple]); tests pass a probe to read where it is clipped. */
                pressIndication: androidx.compose.foundation.Indication = remember { consentRipple() },
                /** Recheck 21 slice 5: inside a widget stack, the stack description this tile's TalkBack node carries. */
                stackA11y: String? = null) {
    val reason = reasonText(tile.reason)
    // title is optional (#160): an untitled card is named by its id, on screen and in TalkBack.
    val title = consentText(tile.title) ?: tile.id
    val lower = reason.replaceFirstChar { it.lowercase() }
    // Grace #553 N1: inside a stack the consent placeholder keeps its reason after the stack description.
    val said = if (stackA11y != null) "$stackA11y, $lower" else stringResource(R.string.tile_a11y, title ?: "", lower)
    val review = stringResource(R.string.widget_action_review)
    val outline = Color(0x66FFFFFF)
    // #460: the same short/long split as every other home item (CenterKey). A short Enter opens Review on
    // key-up; a held Enter or the menu key opens the item sheet, so keyboard Resize and Move to… work without TalkBack.
    val focus = remember { MutableInteractionSource() }
    val focused by focus.collectIsFocusedAsState()
    val reviewClick by rememberUpdatedState(onReview)
    val long by rememberUpdatedState(onLongPress)
    val keys = remember { CenterKey(onTap = { reviewClick() }, onLong = { long() }) }
    Box(
        modifier.fillMaxSize().padding(2.dp)
            .background(Color(0x1FFFFFFF), RoundedCornerShape(12.dp))
            .drawBehind {
                val r = 12.dp.toPx()
                drawRoundRect(outline, cornerRadius = CornerRadius(r, r),
                    style = Stroke(width = 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx()))))
            }
            .pointerInput(Unit) {
                detectTapGestures(
                    // #469: pressed feedback from finger-down until up or cancel, for a short tap and a long-press hold alike.
                    onPress = { offset ->
                        val press = PressInteraction.Press(offset)
                        pressSource.emit(press)
                        pressSource.emit(if (tryAwaitRelease()) PressInteraction.Release(press) else PressInteraction.Cancel(press))
                    },
                    onTap = { reviewClick() }, onLongPress = { long() })
            }
            .then(if (focused) Modifier.focusRing() else Modifier)
            .onKeyEvent(keys::onKey)
            .focusable(interactionSource = focus)
            .clearAndSetSemantics {
                contentDescription = said
                onClick(label = review) { onReview(); true }
                onLongClick { onLongPress(); true }
                // #303 §16.7.3: Review, then Move to…, Remove from home.
                customActions = listOf(CustomAccessibilityAction(review) { onReview(); true }) + actions
            },
        contentAlignment = Alignment.Center,
    ) {
        // #469 (Pragma): a bounded white ripple clipped to the 12 dp frame, inside the 2 dp outer padding so it stays inside the
        // dashed outline. Its own layer under the content: the focus ring and the dashed outline are drawn outside the clip.
        Box(Modifier.matchParentSize().clip(ConsentTileShape).indication(pressSource, pressIndication))
        ConsentTileContent(tile, title, reason)
    }
}

/** #469: the consent tile's frame. */
internal val ConsentTileShape = RoundedCornerShape(12.dp)

/** #469: the pressed state of a consent tile: white (the tile frame is always translucent white over the wallpaper), bounded to the tile. */
internal fun consentRipple() = ripple(bounded = true, color = Color.White)

/**
 * #492 item 6b (Pragma, ux.md section 17.3): the tile's content fits the height it is given. The inner height is the tile's
 * height (inside its 2 dp frame padding) less the content padding of the layout in question ([consentFit]).
 *  - [CONSENT_STACKED_MIN] or more inside 6 dp: the stacked column (24 dp shield, title except 1x1 and 2x1, reason except 1x1).
 *  - Short but at least [CONSENT_ROW_MIN] inside the row's own 4 dp, two cells wide or more (a landscape 2x1 or 3x1): one centred row, an 18 dp shield, a
 *    6 dp gap and one ellipsised line (the reason alone at 2x1; title, a dot and the reason from 3 wide), vertical padding 4 dp.
 *  - Anything shorter, or one cell wide: the shield alone. TalkBack and the long-press sheet still say it all.
 */
internal enum class ConsentFit { Stacked, Row, ShieldOnly }

internal val CONSENT_STACKED_MIN = 56.dp
internal val CONSENT_ROW_MIN = 36.dp
/** #498: a pixel-rounded tile a hair short of its dp height (the A51's 48 dp 2x1 is 126 px) must not fall to the next fit. */
internal val CONSENT_FIT_TOLERANCE = 0.5.dp
/** The tile's content padding above and below: 6 dp for the stacked column and the shield, 4 dp for the row. */
internal val CONSENT_PAD = 6.dp
internal val CONSENT_ROW_PAD = 4.dp

/**
 * [tileHeight] is the tile's height inside its 2 dp frame padding. Each fit is measured inside its own content padding, so the
 * row's 4 dp (not the column's 6 dp) is what its 36 dp is measured inside: a 48 dp tile (2 dp frame padding either side) is 36 dp inside its 4 dp, and gets
 * the row (#498; the A51's landscape 2x1 measured 32 dp inside 6 dp and fell to the shield). Both limits are inclusive, with a
 * half-dp tolerance.
 */
internal fun consentFit(tileHeight: androidx.compose.ui.unit.Dp, widthCells: Int): ConsentFit = when {
    tileHeight - CONSENT_PAD * 2 >= CONSENT_STACKED_MIN - CONSENT_FIT_TOLERANCE -> ConsentFit.Stacked
    tileHeight - CONSENT_ROW_PAD * 2 >= CONSENT_ROW_MIN - CONSENT_FIT_TOLERANCE && widthCells >= 2 -> ConsentFit.Row
    else -> ConsentFit.ShieldOnly
}

/** The single line of the short row: the reason alone up to 2 cells wide, else "title · reason". */
internal fun consentRowText(title: String?, reason: String, widthCells: Int): String =
    if (widthCells <= 2 || title == null) reason else title + " · " + reason

@Composable
private fun ConsentTileContent(tile: ConsentUi.Tile, title: String?, reason: String) {
    val p = tile.placement
    // #158 (Pragma): security UI must read on any wallpaper: home-label shadow, plus the 60 % scrim with Label backdrop on.
    val shadowed = androidx.compose.ui.text.TextStyle(shadow = LabelShadow.shadow)
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        // maxHeight is the tile inside its 2 dp frame padding (#498: the fit is asked of that height, see [consentFit]).
        val inner = maxHeight - CONSENT_PAD * 2
        val fit = consentFit(maxHeight, p.w)
        Box(Modifier.fillMaxSize().padding(horizontal = 6.dp, vertical = if (fit == ConsentFit.Row) CONSENT_ROW_PAD else CONSENT_PAD), contentAlignment = Alignment.Center) {
            when (fit) {
                ConsentFit.Stacked -> Column(LabelBackdrop.modifier(LocalLabelBackdrop.current), horizontalAlignment = Alignment.CenterHorizontally) {
                    Shield(Color.White, shadow = true)
                    if (title != null && !(p.h == 1 && p.w <= 2)) Text(title, color = Color.White, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, style = shadowed)
                    if (!(p.w == 1 && p.h == 1)) Text(reason, color = Color(0xB3FFFFFF), fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, style = shadowed)
                }
                ConsentFit.Row -> Row(LabelBackdrop.modifier(LocalLabelBackdrop.current), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                    Shield(Color.White, 18.dp, shadow = true)
                    Spacer(Modifier.width(6.dp))
                    Text(consentRowText(title, reason, p.w), color = Color.White, fontSize = 12.sp, lineHeight = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false), style = shadowed)
                }
                ConsentFit.ShieldOnly -> Column(LabelBackdrop.modifier(LocalLabelBackdrop.current), horizontalAlignment = Alignment.CenterHorizontally) {
                    Shield(Color.White, if (inner >= 24.dp) 24.dp else 18.dp, shadow = true)
                }
            }
        }
    }
}

/**
 * The shared placeholder frame (ux.md §16.2, §17.3): 2 dp inset, rounded 12 dp, white 12 % fill, dashed outline.
 * Used by hosted-widget placeholders (#300).
 */
internal fun Modifier.placeholderFrame(outline: Color = Color(0x66FFFFFF)): Modifier = padding(2.dp)
    .background(Color(0x1FFFFFFF), RoundedCornerShape(12.dp))
    .drawBehind {
        val r = 12.dp.toPx()
        drawRoundRect(outline, cornerRadius = CornerRadius(r, r),
            style = Stroke(width = 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx()))))
    }

/**
 * A live card's cells (#142 S3-C.2). The #140 renderer draws its content here; until then it's an empty target that
 * keeps the cells from opening the home menu, with the long-press sheet and the `Permissions` TalkBack action (§17.7).
 * No tap action unless [onTap] is given, so TalkBack doesn't offer a "double-tap to activate" that does nothing
 * (Grace #164 review).
 */
@Composable
fun LiveCardTarget(live: ConsentUi.Live, onLongPress: () -> Unit, onPermissions: () -> Unit, modifier: Modifier = Modifier,
                   onTap: (() -> Unit)? = null, actions: List<CustomAccessibilityAction> = emptyList(),
                   /** Recheck 21 slice 5: inside a widget stack, the stack description this target's TalkBack node carries. */
                   stackA11y: String? = null) {
    val name = consentText(live.title) ?: live.id
    val said = stackA11y ?: stringResource(R.string.card_a11y, name)
    val permissions = stringResource(R.string.widget_action_permissions)
    // #171 (Grace #164 R2): focusable, so D-pad, keyboard and Switch Access can reach it. Long-press and Permissions
    // stay as accessibility actions. Arrow focus shows the 2 dp focus ring (§2), two-tone so it reads on any wallpaper.
    val focus = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val focused by focus.collectIsFocusedAsState()
    // #173 L2: Enter / centre work without TalkBack: a press is the tap, a long press opens the long-press sheet.
    val tap by androidx.compose.runtime.rememberUpdatedState(onTap)
    val long by androidx.compose.runtime.rememberUpdatedState(onLongPress)
    val keys = remember { CenterKey(onTap = { tap?.invoke() }, onLong = { long() }) }
    Box(modifier.fillMaxSize().pointerInput(onLongPress) { detectTapGestures(onLongPress = { onLongPress() }) }
        .then(if (focused) Modifier.focusRing() else Modifier)
        .onKeyEvent(keys::onKey)
        .focusable(interactionSource = focus).clearAndSetSemantics {
        contentDescription = said
        onTap?.let { t -> onClick { t(); true } }
        onLongClick { onLongPress(); true }
        // #303 §16.7.3: Permissions, then Resize…, Move to…, Remove from home.
        customActions = listOf(CustomAccessibilityAction(permissions) { onPermissions(); true }) + actions
    })
}

/** The 2 dp arrow-focus ring: white over a 1 dp dark outline, so it shows on light and dark wallpapers (#173). */
internal fun Modifier.focusRing(): Modifier = drawWithContent {
    drawContent()
    val r = androidx.compose.ui.geometry.CornerRadius(8.dp.toPx())
    val outline = 1.dp.toPx(); val ring = 2.dp.toPx()
    drawRoundRect(FocusRing.OUTLINE, topLeft = androidx.compose.ui.geometry.Offset(outline / 2, outline / 2),
        size = androidx.compose.ui.geometry.Size(size.width - outline, size.height - outline), cornerRadius = r,
        style = androidx.compose.ui.graphics.drawscope.Stroke(outline))
    val inset = outline + ring / 2
    drawRoundRect(FocusRing.RING, topLeft = androidx.compose.ui.geometry.Offset(inset, inset),
        size = androidx.compose.ui.geometry.Size(size.width - 2 * inset, size.height - 2 * inset), cornerRadius = r,
        style = androidx.compose.ui.graphics.drawscope.Stroke(ring))
}

internal object FocusRing {
    val RING = Color.White
    val OUTLINE = Color(0xCC000000)
}

/**
 * #173 L2: Enter, numpad Enter and DPAD_CENTER on a focused card. A press runs [onTap] on key up. Held, it runs
 * [onLong] once, on whichever comes first: the first key repeat, or a key down carrying FLAG_LONG_PRESS. The flag
 * matters for remotes and keyboards that don't repeat held keys: they send one extra down with the flag (or a single
 * down with it) and no repeats (#173, Grace's #174 device check). Later repeats or flags in the same hold, and that
 * key up, do nothing more. Other keys pass through, so arrows still move focus.
 *
 * #460: [KEYCODE_MENU] opens the same sheet as a held Enter, once, on the first down. The up and later repeats do
 * nothing more. Shift+F10 and other context-menu keys are left alone.
 *
 * A short press is consumed even when there is no tap action (Grace's #174 L1, left as is): nothing above the card
 * listens for Enter or centre today, and #140 gives cards their tap actions.
 */
/**
 * #460/#468: [KEYCODE_MENU] opens the item sheet once, on the first down; the up and later repeats do nothing more. True when
 * [e] is the Menu key (consumed), so a control inside a card can share it with the card's own stop.
 */
internal fun menuKeyOpens(e: androidx.compose.ui.input.key.KeyEvent, onLong: () -> Unit): Boolean {
    val n = e.nativeKeyEvent
    if (n.keyCode != android.view.KeyEvent.KEYCODE_MENU) return false
    if (n.action == android.view.KeyEvent.ACTION_DOWN && n.repeatCount == 0) LongSource.fromKeyboard(onLong)
    return true
}

internal class CenterKey(private val onTap: () -> Unit, private val onLong: () -> Unit) {
    private var down = false
    private var longDone = false

    fun onKey(e: androidx.compose.ui.input.key.KeyEvent): Boolean {
        val n = e.nativeKeyEvent
        if (menuKeyOpens(e, onLong)) return true
        if (n.keyCode != android.view.KeyEvent.KEYCODE_ENTER && n.keyCode != android.view.KeyEvent.KEYCODE_DPAD_CENTER &&
            n.keyCode != android.view.KeyEvent.KEYCODE_NUMPAD_ENTER) return false
        when (n.action) {
            android.view.KeyEvent.ACTION_DOWN -> {
                val long = n.repeatCount > 0 || n.isLongPress
                if (!long) { down = true; longDone = false }
                // A flagged first down (no earlier down seen) still counts; a bare repeat with no down before it
                // (focus arrived mid-hold) doesn't.
                else if (!longDone && (down || n.repeatCount == 0)) { down = true; longDone = true; LongSource.fromKeyboard(onLong) }
            }
            android.view.KeyEvent.ACTION_UP -> { if (down && !longDone) onTap(); down = false; longDone = false }
        }
        return true
    }
}

/**
 * The widget long-press sheet (§17.3): name, `Widget · from launcher.json`, then `Review` or `Permissions`, `Edit layout`.
 * [reason] is shown when the tile is too small to draw it (1×1): §17.3 "title and reason … on long-press".
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WidgetItemSheet(name: String, live: Boolean, reason: ConsentUi.Reason? = null, caption: String? = null, reload: Boolean = false, resize: Boolean = false, move: Boolean = false, onAction: (ConsentUi.SheetAction) -> Unit, onDismiss: () -> Unit) {

    MenuOpenHaptic()
    // #201 F3: same short-window rule as ItemSheet / #181 — full expand + scroll so every action is reachable.
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismiss, sheetState = sheet, modifier = Modifier.ignoreHeldEnter()) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
            Text(name, style = MaterialTheme.typography.titleMedium)
            // #362: `as of 08:38` under the title when the card's data has an `updatedAt`.
            caption?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            Text(stringResource(R.string.widget_sheet_source_file), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            reason?.let { Text(reasonText(it), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp)) }
            Spacer(Modifier.height(12.dp))
            ConsentUi.sheetActions(live, reload, resize, move).forEach { a ->
                TextButton({ onAction(a) }, Modifier.fillMaxWidth()) {
                    Text(stringResource(when (a) {
                        ConsentUi.SheetAction.REVIEW -> R.string.widget_action_review
                        ConsentUi.SheetAction.PERMISSIONS -> R.string.widget_action_permissions
                        ConsentUi.SheetAction.RELOAD -> R.string.widget_action_reload
                        ConsentUi.SheetAction.RESIZE -> R.string.menu_resize
                        ConsentUi.SheetAction.EDIT_LAYOUT -> R.string.action_edit_layout
                        ConsentUi.SheetAction.MOVE_TO -> R.string.a11y_move_to
                        ConsentUi.SheetAction.REMOVE -> R.string.action_remove_home
                    }), Modifier.fillMaxWidth())
                }
            }
        }
    }
}

/** `Update Reflow Launcher to show this` → hint sheet (§17.3). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UpdateHintSheet(onDismiss: () -> Unit) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismiss, sheetState = sheet) {
        Text(stringResource(R.string.tile_update_hint), Modifier.padding(start = 24.dp, end = 24.dp, bottom = 32.dp))
    }
}

/**
 * #142 prompt sheet (ux.md §17.5): a bottom sheet opened only from a tap. Title, source, author quote only when
 * present, the capability lines in tier order (broadened: `New` then `Already allowed`), footer, `Keep off` · `Allow`.
 * Focus starts on the title, not on `Allow`. Back or swipe-down decides nothing. The preview of the layout with `—`
 * comes with the card renderer (#140).
 */
/** The home-label text shadow (PageList, ux.md §12): 50 % black, 1 px down. */
object LabelShadow {
    val color = Color(0x80000000)
    val shadow = androidx.compose.ui.graphics.Shadow(color, androidx.compose.ui.geometry.Offset(0f, 1f), 1f)
}

/** MotionEvent flags that mean another app's window covered the touch (tap-jacking guard). */
object Obscured {
    const val MASK = android.view.MotionEvent.FLAG_WINDOW_IS_OBSCURED or android.view.MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED
    fun of(flags: Int) = flags and MASK != 0
}

@OptIn(ExperimentalMaterial3Api::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
fun ConsentSheet(prompt: ConsentUi.Prompt, appLabel: (String) -> String, onAllow: () -> Unit, onDismiss: () -> Unit, secrets: SecretActions? = null) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val titleFocus = remember { FocusRequester() }
    val title = consentText(prompt.title) ?: prompt.id
    val heading = stringResource(if (prompt.broadened) R.string.consent_title_more else R.string.consent_title, title)
    // RW-10 (§6.1 Entry copy): one masked block per `secret` line this Allow covers (only the new ones when it broadens). Below level 7 there are none.
    val keys = if (secrets?.enabled != true) emptyList() else (if (prompt.broadened) prompt.newLines else prompt.lines)
        .filter { it.kind == Line.Kind.Secret }.map { it.arg.orEmpty() to it.origin.orEmpty() }.distinct()
    // `remember`, never saved state: a half-typed value is dropped on rotation (§10) and never reaches a bundle.
    val fields = remember(keys) { keys.associateWith { TextFieldState() } }
    var errors by remember(keys) { androidx.compose.runtime.mutableStateOf(emptyMap<Pair<String, String>, SecretEntry.Next>()) }
    androidx.compose.runtime.DisposableEffect(fields) { onDispose { fields.values.forEach { it.clearText() } } }
    ModalBottomSheet(onDismiss, sheetState = sheet, modifier = Modifier.semantics { paneTitle = heading },
        properties = ModalBottomSheetProperties(securePolicy = if (keys.isEmpty()) SecureFlagPolicy.Inherit else SecureFlagPolicy.SecureOn)) {
        if (keys.isNotEmpty()) NoAutofill()
        // #158 review: no approving through an overlay. The sheet's window drops touches while another window covers
        // it, and Allow also ignores a press flagged as partly obscured (Android 10/11 don't block pass-through touches).
        val view = androidx.compose.ui.platform.LocalView.current
        val allowedSaid = stringResource(R.string.detail_status_allowed)
        var confirmed by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
        androidx.compose.runtime.DisposableEffect(view) {
            val was = view.filterTouchesWhenObscured
            view.filterTouchesWhenObscured = true
            onDispose { view.filterTouchesWhenObscured = was }
        }
        // #417: IME insets shrink the scroll viewport so Allow stays reachable while the secret field is focused.
        Column(Modifier.imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
            // §17.7: focus starts on the title (focusable so the request lands), never on Allow.
            // #467: the question mark / closing quote stay at the end in an RTL layout; the spoken pane title stays plain.
            Text(localStringBidi(if (prompt.broadened) R.string.consent_title_more else R.string.consent_title, title), style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.focusRequester(titleFocus).focusable().semantics { heading() })
            prompt.seen?.let { t ->
                // #467: one LTR run with Latin digits when it is the English fallback in an RTL layout (as the review sheet's source line).
                Text(sourceLine(R.string.consent_source_file, t, null), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            consentText(prompt.author)?.let { Text(localStringBidi(R.string.consent_author, it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            Spacer(Modifier.height(16.dp))
            if (prompt.broadened) {
                LineList(stringResource(R.string.consent_new_header), prompt.newLines, appLabel, isNew = true)
                if (prompt.already.isNotEmpty()) { Spacer(Modifier.height(12.dp)); LineList(stringResource(R.string.consent_already), prompt.already, appLabel, isNew = false) }
            } else LineList(stringResource(R.string.consent_can), ConsentUi.group(prompt.lines), appLabel, isNew = false)
            keys.forEach { k -> SecretBlock(k, fields.getValue(k), errors[k]) { errors = errors - k } }
            Spacer(Modifier.height(16.dp))
            Text(stringResource(R.string.consent_footer), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(Modifier.fillMaxWidth().padding(top = 16.dp), horizontalArrangement = Arrangement.End) {
                TextButton(onDismiss) { Text(stringResource(R.string.consent_keep_off)) }
                Spacer(Modifier.width(8.dp))
                var obscured by remember { androidx.compose.runtime.mutableStateOf(false) }
                Button({
                    if (!obscured) {
                        fun allowed() {
                            // #422: confirm the grant. announceForAccessibility still speaks if the sheet unmounts on onAllow();
                            // the live region covers tests and a frame where the sheet is still up.
                            confirmed = true
                            view.announceForAccessibility(allowedSaid)
                            onAllow()
                        }
                        if (secrets == null || keys.isEmpty()) allowed()
                        else {
                            // All or nothing: a value that fails a rule stores none, and `Allow` waits until it is fixed or emptied. An empty field is no error.
                            val bad = secrets.saveTyped(keys.associateWith { fields.getValue(it).text })
                            if (bad.isEmpty()) { fields.values.forEach { it.clearText() }; allowed() } else errors = bad
                        }
                    }
                }, Modifier.pointerInteropFilter { ev ->
                    if (ev.actionMasked == android.view.MotionEvent.ACTION_DOWN) obscured = Obscured.of(ev.flags)
                    false
                }) { Text(stringResource(R.string.consent_allow)) }
            }
            if (confirmed) Box(Modifier.size(1.dp).semantics { liveRegion = LiveRegionMode.Polite; contentDescription = allowedSaid })
        }
    }
    // After the first frame so the requester is attached; a timed delay fails in touch mode (#380, as LinkConfirmSheet).
    androidx.compose.runtime.LaunchedEffect(Unit) { androidx.compose.runtime.withFrameNanos { }; runCatching { titleFocus.requestFocus() } }
}

/** One secret's block on the Allow sheet: what it's for, where the value stays, and its masked field (§6.1). [error] is shown under the field and clears on the next edit. */
@Composable
private fun SecretBlock(key: Pair<String, String>, field: TextFieldState, error: SecretEntry.Next?, onEdited: () -> Unit) {
    val (name, origin) = key
    androidx.compose.runtime.LaunchedEffect(field) { androidx.compose.runtime.snapshotFlow { field.text }.drop(1).collect { onEdited() } }
    Spacer(Modifier.height(16.dp))
    Text(stringResource(R.string.secret_need, name, SecretEntry.displayOrigin(origin)), style = MaterialTheme.typography.bodyMedium)
    Text(stringResource(R.string.secret_stays), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(Modifier.height(8.dp))
    val message = when (error) {
        SecretEntry.Next.ShowEmpty -> stringResource(R.string.secret_value_empty)
        SecretEntry.Next.ShowTooLong -> stringResource(R.string.secret_value_too_long)
        SecretEntry.Next.ShowControl -> stringResource(R.string.secret_value_control)
        SecretEntry.Next.ShowFailed -> stringResource(R.string.secret_save_failed, name)
        else -> null
    }
    SecretField(field, name, isError = message != null, supporting = message)
}

@Composable
private fun LineList(header: String, lines: List<Line>, appLabel: (String) -> String, isNew: Boolean) {
    Text(header, style = MaterialTheme.typography.titleSmall, modifier = Modifier.semantics { heading() })
    // §17.7: the lines are one list ("List, 3 items").
    Column(Modifier.semantics { collectionInfo = CollectionInfo(lines.size, 1) }) {
        lines.forEachIndexed { i, l ->
            val text = lineText(l, appLabel)
            val shown = if (isNew) stringResource(R.string.consent_new_prefix, text) else text
            val spoken = if (isNew) stringResource(R.string.consent_new_a11y, text) else text
            Column(Modifier.padding(top = 6.dp).semantics(mergeDescendants = true) {
                collectionItemInfo = CollectionItemInfo(i, 1, 0, 1)
            }) {
                if (l.kind == Line.Kind.Net) LineBody(l, appLabel, isNew, notes = true)
                else Text("· $shown", modifier = Modifier.clearAndSetSemantics { contentDescription = spoken })
                if (l.kind == Line.Kind.OpenSource) {
                    // Q-C3 / §17.5: the http note sits directly under the source line, with ▲ so it isn't colour-only;
                    // TalkBack reads it without the glyph (#158, Pragma).
                    if (l.http) {
                        val note = stringResource(R.string.cap_http_note_link, l.arg ?: "")
                        Text("▲ $note", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 10.dp).clearAndSetSemantics { contentDescription = note })
                    }
                    Text(stringResource(R.string.cap_open_others), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 10.dp))
                }
            }
        }
    }
}

@Composable
internal fun lineText(l: Line, appLabel: (String) -> String): String = when (l.kind) {
    Line.Kind.ShowFile -> stringResource(R.string.cap_show_file, l.arg ?: "")
    Line.Kind.Reload -> stringResource(R.string.cap_reload)
    Line.Kind.OpenApp -> stringResource(R.string.cap_open_app, appLabel(l.arg ?: ""))
    Line.Kind.OpenSource -> stringResource(R.string.cap_open_source, l.arg ?: "")
    Line.Kind.OpenAsk -> stringResource(R.string.cap_open_ask)
    Line.Kind.Net -> netText(l.origins, expanded = false)
    Line.Kind.Secret -> stringResource(R.string.cap_secret, l.arg ?: "", ConsentUi.netHost(l.origin ?: ""))
}

/** `Connect to a, b and c` (the locale's list format); more than three → `a, b, c and 2 more`, and [expanded] shows them all. */
@Composable
internal fun netText(origins: List<String>, expanded: Boolean): String {
    val hosts = origins.map(ConsentUi::netHost)
    val list = if (hosts.size <= 3 || expanded) joinList(hosts)
        else localString(R.string.cap_list_more, hosts.take(3).joinToString(", "), hosts.size - 3)
    return stringResource(R.string.cap_net, list)
}

/**
 * A line's text; a `Connect to …` line over three origins is a button that opens and closes its full list. With [notes] (the prompt only) an http origin gets `cap_http_note`
 * under it, then `cap_private_note` when the host is a literal local-network address or `localhost`. [isNew] writes `New: …` and speaks `new, …`.
 */
@Composable
internal fun LineBody(l: Line, appLabel: (String) -> String, isNew: Boolean = false, style: androidx.compose.ui.text.TextStyle = MaterialTheme.typography.bodyLarge, notes: Boolean = false) {
    if (l.kind != Line.Kind.Net) {
        Text("· " + lineText(l, appLabel), style = style)
        return
    }
    var expanded by remember { androidx.compose.runtime.mutableStateOf(false) }
    val many = l.origins.size > 3
    val text = netText(l.origins, expanded)
    val shown = if (isNew) stringResource(R.string.consent_new_prefix, text) else text
    val spoken = if (isNew) stringResource(R.string.consent_new_a11y, text) else text
    Text("· $shown", style = style, modifier = Modifier.then(if (many) Modifier.clickable(role = Role.Button) { expanded = !expanded } else Modifier)
        .clearAndSetSemantics { contentDescription = spoken; if (many) role = Role.Button; if (many) onClick { expanded = !expanded; true } })
    if (notes) l.origins.filter { it.startsWith("http://") }.forEach { o ->
        // #535 item 2: a loopback origin stays on this phone, so it gets the on-device note instead.
        val note = stringResource(if (ConsentUi.loopbackOrigin(o)) R.string.cap_http_note_loopback else R.string.cap_http_note, ConsentUi.netHost(o))
        Text("▲ $note", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 10.dp).clearAndSetSemantics { contentDescription = note })
        if (ConsentUi.privateNote(o)) {
            val priv = stringResource(R.string.cap_private_note, ConsentUi.netHost(o))
            Text("▲ $priv", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 10.dp).clearAndSetSemantics { contentDescription = priv })
        }
    }
}

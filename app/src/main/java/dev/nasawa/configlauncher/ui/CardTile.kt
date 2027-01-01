package dev.nasawa.configlauncher.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.nasawa.configlauncher.R
import dev.nasawa.configlauncher.card.CardChrome
import dev.nasawa.configlauncher.card.CardLayers
import dev.nasawa.configlauncher.card.CardResolve
import dev.nasawa.configlauncher.card.CardSizing
import dev.nasawa.configlauncher.card.CardSpec
import dev.nasawa.configlauncher.config.Bindings
import kotlin.math.roundToInt

/** Everything one card draws from, already read from the data file and the clock (the clock is injected, never read here). */
class CardView(
    val spec: CardSpec.Spec,
    val env: Bindings.Env,
    /** The data file is missing or unreadable: last values stay, ▲ is added (ux.md §17.9 "Data states"). */
    val problem: Boolean,
    /** A reload is re-reading the file: the header says `Reloading…`. */
    val reloading: Boolean = false,
    /** A polite TalkBack message (`Updated`, `No new data`), or null. */
    val announce: String? = null,
    /** The fetched sources' times and never-answered sources (RW-9b), which the layout doesn't read: only the as-of and stale chrome does. */
    val fetch: CardChrome.FetchTimes = CardChrome.FetchTimes.None,
    /** When the data file's last good values were read: its `updatedAt` counts as no later than this. Null when there is no file read (a test), and then nothing is clamped. */
    val fileReadAt: java.time.Instant? = null,
    /** RW-10: what the widget's secrets lack (`Needs a secret`, `Secret rejected`, `Waiting for your OK`), shown in the `as of` slot; last-good data stays and is stale. Null below level 7. */
    val secretStatus: dev.nasawa.configlauncher.consent.SecretStates.CardStatus? = null,
    /** #371 TOFU M4: shown in the `as of` slot when a self-signed https origin is waiting for trust or re-pin. */
    val certStatus: CardCertStatus? = null,
)

/** #371 TOFU M4 (§8.3, ux.md §17.13): certificate wait status shown on a live card. */
sealed interface CardCertStatus {
    val origin: String
    data class NeedsPin(override val origin: String) : CardCertStatus
    data class CertChanged(override val origin: String) : CardCertStatus
}

@Composable
internal fun certStatusText(s: CardCertStatus): String = stringResource(when (s) {
    is CardCertStatus.NeedsPin -> R.string.card_cert_needs_pin
    is CardCertStatus.CertChanged -> R.string.cert_paused_status
})

/** The status's words (`card_secret_missing` …). */
@Composable
internal fun secretStatusText(s: dev.nasawa.configlauncher.consent.SecretStates.CardStatus): String = stringResource(when (s) {
    dev.nasawa.configlauncher.consent.SecretStates.CardStatus.Missing -> R.string.card_secret_missing
    dev.nasawa.configlauncher.consent.SecretStates.CardStatus.Rejected -> R.string.card_secret_rejected
    dev.nasawa.configlauncher.consent.SecretStates.CardStatus.HttpWaiting -> R.string.card_http_waiting
})

/** The span under the declared `minSpan` (ux.md §16.5, §17.10): amber outline and ▲, TalkBack `, size may be wrong`. */
internal fun CardSpec.Spec.belowMinSpan(): Boolean = minSpan?.let { (mw, mh) -> w < mw || h < mh } == true

private fun words(ctx: android.content.Context) = object : CardResolve.Words {
    override fun button(label: String) = ctx.getString(R.string.card_button_a11y, label)
    override fun reload() = ctx.getString(R.string.reload_action_a11y)
    override fun openLink(host: String?) =
        if (host.isNullOrBlank()) ctx.getString(R.string.link_open_fallback_a11y)
        else ctx.getString(R.string.link_open_a11y, host)
    override fun list(label: String?, count: Int): String {
        val items = ResourceLocale.quantity(ctx, R.plurals.card_list_items, count)
        return if (label == null) ctx.getString(R.string.card_list_a11y_unlabelled, items) else ctx.getString(R.string.card_list_a11y, label, items)
    }
    override fun percent(label: String?, percent: Int) =
        if (label == null) ResourceLocale.string(ctx, R.string.card_percent_a11y_unlabelled, percent)
        else ResourceLocale.string(ctx, R.string.card_percent_a11y, label, percent)
    override fun more(n: Int) = ResourceLocale.quantity(ctx, R.plurals.card_more_a11y, n)
    override fun hidden(label: String) = ctx.getString(R.string.card_hidden_a11y, label)
    override fun nothing() = ctx.getString(R.string.card_list_empty)
}

/** #435: the card's own stop is first inside its group: content is 1, actions 1.5, stale 2. */
internal const val CARD_NODE_TRAVERSAL = 0f

/**
 * #362 RW-2: one live card (ux.md §17.8, §17.9, reflow-widgets.md §4). Back to front: the card surface (always drawn
 * first, so it shows while a picture loads or fails), the `layers` in file order with `content` where it is listed, and
 * above everything the launcher chrome: the title row and the stale ▲, which no layer can cover. The whole tile is
 * clipped to the card's rounded shape, which is also its hit area.
 *
 * [cellDp] is the smaller of the rendered cell width and height in dp (it sets `k`).
 */
@Composable
internal fun CardTile(
    view: CardView, cellDp: Float, modifier: Modifier = Modifier,
    pictures: CardPictures = NoPictures,
    onLongPress: () -> Unit = {}, onPermissions: () -> Unit = {}, onReload: () -> Unit = {},
    onTap: (CardSpec.Tap, String) -> Unit = { _, _ -> },
    appIcon: (String, Int) -> ImageBitmap? = { _, _ -> null },
    actions: List<CustomAccessibilityAction> = emptyList(),
    /** #510: keyboard focus tracking for the card's inner controls, with the card's stop key. */
    focusTrack: Pair<HomeTab, String>? = null,
    /** #440: Tab order. [tabStop] on the card's own stop, [tabTail] after its last focusable. */
    tabStop: Modifier = Modifier, tabTail: Modifier = Modifier, tabRev: Modifier = Modifier,
    /** Recheck 21 slice 5: inside a widget stack, the stack description the card's own TalkBack stop carries. */
    stackA11y: String? = null,
) {
    val spec = view.spec
    val dark = currentHomeDark()
    val scheme = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val res = LocalResources.current
    val context = LocalContext.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val k = CardSizing.k(cellDp.toDouble())
    val metrics = remember(k, spec.w, spec.h, density.fontScale) { CardMetrics(k, CardSizing.width(spec.w), CardSizing.tall(spec.h), density.fontScale, spec.w, spec.h) }
    val t = metrics.tokens
    val header = CardChrome.headerShown(spec)
    val surface = CardChrome.surface(spec)
    val look = remember(surface, dark, scheme) { CardLook.of(surface, dark, scheme) }
    val shape = RoundedCornerShape(t.radiusCard.dp)
    val name = CardChrome.name(spec, view.env)
    // RW-10 / #371 M4: a secret or certificate status makes the card stale (last-good data kept); TalkBack appends NeedsPin / secret status in lowercase, and uses cert_paused_a11y for CertChanged.
    val fresh = CardChrome.freshness(spec, view.env, view.problem, view.fetch, view.fileReadAt).let {
        if (view.secretStatus != null || view.certStatus != null) it.copy(stale = true) else it
    }
    val staleOnly = stringResource(R.string.card_stale_a11y)
    val statusText = view.secretStatus?.let { secretStatusText(it) }
        ?: view.certStatus?.let { certStatusText(it) }
    val staleSpoken = when {
        view.secretStatus == null && view.certStatus is CardCertStatus.CertChanged ->
            stringResource(R.string.cert_paused_a11y, dev.nasawa.configlauncher.secrets.SecretEntry.displayOrigin(view.certStatus.origin))
        else -> CardChrome.staleSpoken(fresh, view.env, staleOnly) { res.getString(R.string.card_stale_as_of_a11y, it) }
            ?.let { s -> statusText?.let { "$s, ${it.lowercase(java.util.Locale.getDefault())}" } ?: s }
    }
    val cue = spec.belowMinSpan()
    val said = (stackA11y ?: stringResource(R.string.card_a11y, name)) + (if (cue) stringResource(R.string.hosted_size_cue_a11y) else "")
    val layout = CardResolve.chooseLayout(spec.layouts, spec.w, spec.h)
    val resolved = remember(spec, view.env, layout) { layout?.let { CardResolve.nodes(spec, it.nodes, view.env, words(context)) }.orEmpty() }
    val summary = spec.summary?.let { Bindings.expand(it, view.env) }?.takeIf { !it.empty && it.text.isNotBlank() }?.text
    // Recheck 21 slice 4: keyed on the spec and the chosen layout, so a resize (another layout) or a content change starts
    // from an empty map and the layout pass fills it again; an unkeyed map kept paths of the old layout that no longer drop.
    val dropped = remember(spec, layout) { mutableStateMapOf<String, Int>() }
    // #535 item 5: tell status.json when this card leaves nodes out for space. Leaving composition (a page swipe) reports
    // nothing: the engine keeps the last count while the card is in the config.
    val dropReport = LocalDroppedRowsReport.current
    // Recheck 22 slice 7: a new composition starts with an empty map, so reporting before the first layout would
    // briefly clear the note (a swipe back, a stack switch, a recreate). Report only after this composition has been placed.
    var laidOut by remember(spec, layout) { mutableStateOf(false) }
    // Recheck 22 slice 8 (row 461): only drops at the card's resting size are reported. While a temporary banner squeezes
    // the grid, or the 16 dp stale/waiting corner inset shrinks the content, a hidden copy of the content is measured at
    // the resting size and its count is reported instead.
    val restingCells = LocalRestingCells.current
    val staleCornerInset = fresh.stale && !(header && spec.h > 1)
    val bannerSqueezed = restingCells != null && restingCells.restingCellH > restingCells.cellH + 0.01f
    val squeezed = staleCornerInset || bannerSqueezed
    val restingDropped = remember(spec, layout) { mutableStateMapOf<String, Int>() }
    var restingLaidOut by remember(spec, layout) { mutableStateOf(false) }
    // Grace #567 B3: transitions. Entering a squeeze resets the resting gate, so a gate left true by an earlier squeeze
    // never lets the empty resting map report 0. Leaving a squeeze holds the last report until the card has been placed
    // again at its resting size, so the squeezed count is never reported in between.
    val squeezeState = remember(spec, layout) { SqueezeReportState() }
    if (squeezed != squeezeState.wasSqueezed) {
        if (squeezed) {
            restingLaidOut = false
            restingDropped.clear()
        } else {
            squeezeState.holdUntilPlaced = true
            squeezeState.placedAfterRelease = false
        }
        squeezeState.wasSqueezed = squeezed
    }
    if (squeezeState.holdUntilPlaced && !squeezed && squeezeState.placedAfterRelease) squeezeState.holdUntilPlaced = false
    if (dropReport != null && laidOut && (!squeezed || restingLaidOut) && (squeezed || !squeezeState.holdUntilPlaced)) {
        val leftOut = if (squeezed) droppedLeftOut(restingDropped) else droppedLeftOut(dropped)
        LaunchedEffect(spec.id, leftOut) { dropReport(spec.id, leftOut) }
    }
    val drawn = remember(spec.layers) { CardSpec.drawnLayers(spec.layers) }
    val permissions = stringResource(R.string.widget_action_permissions)
    val reloadLabel = stringResource(R.string.reload_action_a11y)

    val focus = remember { MutableInteractionSource() }
    val focused by focus.collectIsFocusedAsState()
    val long by rememberUpdatedState(onLongPress)
    val keys = remember { CenterKey(onTap = { }, onLong = { long() }) }
    val nodeEnv = remember(onTap, onLongPress, appIcon) { CardNodeEnv(onTap, { long() }, appIcon) }

    val backdrop = remember(drawn, dark, look) { chromeBackdrop(drawn, dark, look) }
    CompositionLocalProvider(LocalCardFocusTrack provides focusTrack, LocalCardMetrics provides metrics, LocalCardLook provides look, LocalCardNodeEnv provides nodeEnv, LocalDropped provides dropped, LocalCardWords provides words(context)) {
        Box(
            modifier.fillMaxSize().clip(shape).onPlaced { laidOut = true; if (squeezeState.holdUntilPlaced) squeezeState.placedAfterRelease = true }
                .pointerInput(Unit) { detectTapGestures(onLongPress = { long() }) }
                .then(if (focused && androidx.compose.ui.platform.LocalInputModeManager.current.inputMode == androidx.compose.ui.input.InputMode.Keyboard && UserInput.lastReal != "touch") Modifier.focusRing() else Modifier)
                .semantics {
                    // #420: the card is one traversal group, so its content region and stale line are read with it,
                    // not as loose stops after every card and the title bar.
                    isTraversalGroup = true
                },
        ) {
            // #435: the card's own stop (name, role word, long-press and its actions). It is a leaf inside the card's
            // group at index 0, so it's read right before the content (1), the actions (1.5) and the stale line (2).
            // On the group node itself it had children and didn't merge them, so Compose left it out of the
            // traversal order and TalkBack read it at the top of the window.
            Box(
                Modifier.matchParentSize()
                    .then(tabStop)
                    .onKeyEvent(keys::onKey).focusable(interactionSource = focus)
                    .clearAndSetSemantics {
                        traversalIndex = CARD_NODE_TRAVERSAL
                        contentDescription = said
                        onLongClick { long(); true }
                        customActions = listOf(CustomAccessibilityAction(permissions) { onPermissions(); true }) +
                            (if (spec.hasReload) listOf(CustomAccessibilityAction(reloadLabel) { onReload(); true }) else emptyList()) + actions
                    },
            )
            // 1. The card surface, always first.
            if (look.surfaceColor.alpha > 0f) Box(Modifier.matchParentSize().background(look.surfaceColor))
            // 2. Layers, in order; `content` where it is listed.
            drawn.forEachIndexed { i, layer ->
                when (layer) {
                    is CardSpec.Layer.Picture -> PictureLayer(view, layer, i, drawn, pictures, dark, rtl, look)
                    CardSpec.Layer.Content -> ContentLayer(spec, resolved, summary, dropped, header, name, t, metrics, staleCorner = fresh.stale && !(header && spec.h > 1), cue = cue)
                }
            }
            // 3. Chrome, above every layer.
            if (header && spec.h > 1) HeaderRow(name, fresh, view, staleSpoken, cue, t, backdrop)
            else if (fresh.stale) StaleCorner(staleSpoken, cue, backdrop)
            // 4. Size cue.
            if (cue) SizeCue()
            if (squeezed && dropReport != null) {
                val rc = restingCells
                val restCellDp = if (bannerSqueezed && rc != null) minOf(rc.cellW, rc.restingCellH) else cellDp
                val kRest = CardSizing.k(restCellDp.toDouble())
                val restMetrics = remember(kRest, spec.w, spec.h, density.fontScale) { CardMetrics(kRest, CardSizing.width(spec.w), CardSizing.tall(spec.h), density.fontScale, spec.w, spec.h) }
                val (curW, curH) = if (rc != null) HomeGeometry.widgetHostSizeDp(spec.w, spec.h, rc.cellW, rc.cellH) else (0f to 0f)
                val (restW, restH) = if (bannerSqueezed && rc != null) HomeGeometry.widgetHostSizeDp(spec.w, spec.h, rc.cellW, rc.restingCellH) else (curW to curH)
                val extraW = if (rc != null) (restW - curW).coerceAtLeast(0f) else 0f
                val extraH = if (rc != null) (restH - curH).coerceAtLeast(0f) else 0f
                RestingContentProbe(extraW, extraH, onMeasured = { restingLaidOut = true }) {
                    CompositionLocalProvider(
                        LocalCardMetrics provides restMetrics, LocalDropped provides restingDropped,
                        LocalCardFocusTrack provides null, LocalListVisibleSpoken provides null,
                    ) {
                        Box(Modifier.fillMaxSize()) {
                            ContentLayer(spec, resolved, summary, restingDropped, header, name, restMetrics.tokens, restMetrics, staleCorner = false, cue = cue)
                        }
                    }
                }
            }
            view.announce?.let { msg -> Box(Modifier.size(1.dp).semantics { liveRegion = LiveRegionMode.Polite; contentDescription = msg }) }
            // #440: last in the card's focus order; Tab arriving here goes on to the stop after the card.
            Box(Modifier.size(0.dp).then(tabTail))
            // #442: Shift+Tab enters the card here, then goes on to its last focusable.
            Box(Modifier.size(0.dp).then(tabRev))
        }
    }
}

// ---- layers

@Composable
private fun BoxScope.PictureLayer(view: CardView, p: CardSpec.Layer.Picture, index: Int, drawn: List<CardSpec.Layer>, pictures: CardPictures, dark: Boolean, rtl: Boolean, look: CardLook) {
    val spec = view.spec
    val name = CardLayers.pick(p, view.env, { pictures.has(spec.id, it) }, { pictures.listed(spec.id, it) })
    // The loader decodes the showing picture down to the size it is drawn at, so it needs the card's pixel size.
    var box by remember { mutableStateOf(IntSize.Zero) }
    val rtlNow = rtl
    if (name != null) {
        LaunchedEffect(name, p, box, rtlNow) { pictures.want(spec.id, index, name, p, box.width, box.height, rtlNow) }
        DisposableEffect(spec.id, index) { onDispose { pictures.release(spec.id, index) } }
    }
    Box(Modifier.matchParentSize().onSizeChanged { box = it })
    if (name == null) return
    // Loading or failed: nothing is drawn, so the surface shows.
    val bmp = pictures.bitmap(spec.id, name) ?: return
    val above = drawn.indexOfFirst { it is CardSpec.Layer.Content }.let { it in 0 until index }
    val alpha = CardLayers.opacity(p, above).toFloat()
    val scrim = CardLayers.scrim(drawn, index)
    Canvas(Modifier.matchParentSize()) {
        drawPictureArt(bmp, p, alpha, scrim, dark, rtl, look, inCard = true)
    }
}

/** Draws [p]'s picture and its scrim. The scrim is a full-card fill (never a gradient), drawn right over the picture. */
internal fun DrawScope.drawPictureArt(bmp: ImageBitmap, p: CardSpec.Layer.Picture, alpha: Float, scrim: CardLayers.Scrim, dark: Boolean, rtl: Boolean, look: CardLook?, inCard: Boolean) {
    val place = CardLayers.place(p, size.width.toDouble(), size.height.toDouble(), bmp.width.toDouble(), bmp.height.toDouble(), rtl)
    val d = place.draw
    drawImage(bmp, srcOffset = IntOffset.Zero, srcSize = IntSize(bmp.width, bmp.height),
        dstOffset = IntOffset(d.left.roundToInt(), d.top.roundToInt()), dstSize = IntSize(d.width.roundToInt(), d.height.roundToInt()), alpha = alpha)
    if (inCard && look != null) {
        val c: Color? = when (scrim) {
            CardLayers.Scrim.None -> null
            CardLayers.Scrim.Default -> if (dark) Color.Black.copy(alpha = CardLayers.SCRIM_DARK.toFloat()) else look.surfaceBase.copy(alpha = CardLayers.SCRIM_LIGHT.toFloat())
            is CardLayers.Scrim.Custom -> (CardLook.resolve(scrim.color.pick(dark), look.scheme) ?: Color.Black).copy(alpha = scrim.opacity.toFloat())
        }
        if (c != null) drawRect(c, Offset.Zero, size)
    }
}

@Composable
private fun BoxScope.ContentLayer(spec: CardSpec.Spec, resolved: List<CardResolve.R>, summary: String?, dropped: Map<String, Int>, header: Boolean,
                                 name: String, t: CardSizing.Tokens, m: CardMetrics, staleCorner: Boolean, cue: Boolean) {
    val look = LocalCardLook.current
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val titleStyle = cardStyle(CardSizing.Role.Title, look.text)
    val headerPx = remember(titleStyle, density) { measurer.measure("Ag", titleStyle).size.height }
    val headerDp = with(density) { headerPx.toDp() }
    val short = spec.h == 1
    val top = if (header && !short) t.padCard.dp + headerDp + t.gapS.dp else t.padCard.dp
    // Headerless / 1-row stale ▲ is 12 dp + 4 dp inset: keep content out of that 16 dp (and the size-cue gutter).
    val endPad = maxOf(t.padCard.dp, if (staleCorner) 16.dp + (if (cue) 16.dp else 0.dp) else 0.dp)
    val topPad = maxOf(top, if (staleCorner) 16.dp else 0.dp)
    // Title stays on the root (`card_a11y`); this region is the summary (or the nodes) plus dropped taps. They are not joined.
    val res = LocalResources.current
    // Recheck 22 slice 8 (Grace #566 row 460): a path is dropped when it is in the map, whatever its leaf count, so a
    // dropped tappable list with empty data or a dropped tappable empty container still says "not shown". A list's own
    // rows entry only counts rows hidden inside a list that is still shown, so it does not make the list dropped.
    val droppedTaps = CardResolve.tappable(resolved).filter { n ->
        dropped.keys.any { p -> !p.endsWith(".rows") && (n.path == p || n.path.startsWith("$p.")) }
    }
    val hidden = droppedTaps.mapNotNull { n -> CardResolve.labelOf(n).takeIf { it.isNotBlank() }?.let { res.getString(R.string.card_hidden_a11y, it) } }
    val noValue = stringResource(R.string.card_no_value_a11y)
    // Layout-visible list speech (drawn rows + `card_more_a11y`); filled in by ListView after it knows what fits.
    val listSpoken = remember { mutableStateMapOf<String, String>() }
    val region = summary?.let { listOf(it) }.orEmpty().ifEmpty { regionSpoken(resolved, listSpoken) } + hidden
    val said = region.joinToString(". ") { spokenNoValue(it, noValue) }
    Box(Modifier.matchParentSize().padding(start = t.padCard.dp, end = endPad, bottom = t.padCard.dp, top = topPad)
        .semantics(mergeDescendants = true) {
            // #419: merging makes this region a TalkBack stop (a node with children is otherwise skipped).
            // #420: after the card title (index 0), before the stale line (index 2).
            traversalIndex = 1f
            contentDescription = said
        }) {
        CompositionLocalProvider(LocalListVisibleSpoken provides listSpoken) {
            if (short && header) {
                Row(Modifier.fillMaxSize()) {
                    Text(name, Modifier.weight(0.4f, fill = false).padding(end = t.gap.dp).clearAndSetSemantics { },
                        style = cardStyle(CardSizing.Role.Caption, look.textSecondary), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Box(Modifier.weight(1f)) { CardNodes(resolved) }
                }
            } else CardNodes(resolved, modifier = Modifier.fillMaxSize())
        }
    }
}

// ---- chrome

@Composable
private fun BoxScope.HeaderRow(name: String, fresh: CardChrome.Freshness, view: CardView, staleSpoken: String?, cue: Boolean, t: CardSizing.Tokens, backdrop: Color) {
    val look = LocalCardLook.current
    val m = LocalCardMetrics.current
    val asOf = fresh.asOf?.let { CardChrome.clock(it, view.env) }
    Row(
        Modifier.align(Alignment.TopStart).fillMaxWidth().padding(start = t.padCard.dp, end = t.padCard.dp + (if (cue) 16.dp else 0.dp), top = t.padCard.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(name, Modifier.weight(1f).clearAndSetSemantics { }, style = cardStyle(CardSizing.Role.Title, look.text), maxLines = 1, overflow = TextOverflow.Ellipsis)
        val cap = cardStyle(CardSizing.Role.Caption, look.textSecondary)
        val right = when {
            view.reloading -> stringResource(R.string.reload_in_progress)
            view.secretStatus != null -> secretStatusText(view.secretStatus)
            view.certStatus != null -> certStatusText(view.certStatus)
            asOf != null && fresh.stale -> stringResource(R.string.card_stale, asOf)
            asOf != null -> stringResource(R.string.card_as_of, asOf)
            else -> null
        }
        Row(Modifier.padding(start = t.gap.dp).then(if (staleSpoken != null && !view.reloading) Modifier.clearAndSetSemantics {
            // #420: a plain, non-actionable stop after the content. The long-press sheet stays on the card itself.
            contentDescription = staleSpoken
            traversalIndex = 2f
        } else Modifier),
            verticalAlignment = Alignment.CenterVertically) {
            if (right != null) Text(right, style = cap, maxLines = 1)
            // No `updatedAt`: a 12 dp dashboard glyph marks it as a widget.
            else IconGlyph("dashboard", null, look.textSecondary, 12.dp, Modifier.clearAndSetSemantics { })
            if (fresh.stale) { StaleMark(Modifier.padding(start = t.gapS.dp), against = backdrop) }
        }
    }
}

/** The 12 dp ▲ (reflow-widgets.md §4.5): no text, drawn in the warn colour. */
@Composable
internal fun StaleMark(modifier: Modifier = Modifier, against: Color? = null) {
    val look = LocalCardLook.current
    val c = look.tone("warn", against)
    Canvas(modifier.size(12.dp)) {
        val p = Path().apply { moveTo(size.width / 2, 0f); lineTo(size.width, size.height); lineTo(0f, size.height); close() }
        drawPath(p, c)
    }
}

/** A headerless (or 1-row) card's stale marker: top-end, mirrored in RTL, on the card surface. */
@Composable
private fun BoxScope.StaleCorner(spoken: String?, cue: Boolean, backdrop: Color) {
    val m = LocalCardMetrics.current
    StaleMark(Modifier.align(Alignment.TopEnd).padding(top = 4.dp, end = 4.dp + (if (cue) 16.dp else 0.dp))
        .clearAndSetSemantics {
            if (spoken != null) {
                // #420: a plain, non-actionable stop after the content. The long-press sheet stays on the card itself.
                contentDescription = spoken
                traversalIndex = 2f
            }
        }, against = backdrop)
}

/** The colour under the chrome: last drawn scrim composited over the card surface, else the surface itself. */
private fun chromeBackdrop(drawn: List<CardSpec.Layer>, dark: Boolean, look: CardLook): Color {
    var top: Color? = null
    drawn.forEachIndexed { i, layer ->
        if (layer !is CardSpec.Layer.Picture) return@forEachIndexed
        val c: Color? = when (val scrim = CardLayers.scrim(drawn, i)) {
            CardLayers.Scrim.None -> null
            CardLayers.Scrim.Default -> if (dark) Color.Black.copy(alpha = CardLayers.SCRIM_DARK.toFloat()) else look.surfaceBase.copy(alpha = CardLayers.SCRIM_LIGHT.toFloat())
            is CardLayers.Scrim.Custom -> (CardLook.resolve(scrim.color.pick(dark), look.scheme) ?: Color.Black).copy(alpha = scrim.opacity.toFloat())
        }
        if (c != null) top = c
    }
    val base = if (look.surfaceColor.alpha > 0f) look.surfaceColor else look.surfaceBase
    return top?.compositeOver(base) ?: base
}

@Composable
private fun BoxScope.SizeCue() {
    Box(Modifier.matchParentSize().border(2.dp, SizeCueAmber, RoundedCornerShape(12.dp)))
    Text("▲", color = SizeCueAmber, fontSize = androidx.compose.ui.unit.TextUnit(12f, androidx.compose.ui.unit.TextUnitType.Sp),
        modifier = Modifier.align(Alignment.TopEnd).padding(4.dp).clearAndSetSemantics { })
}

/**
 * #419: a drawn missing-value dash is spoken as [noValue] (`card_no_value_a11y`), not as a literal "—".
 * Wrap [noValue] in commas when text follows it (`updated, no value, ago`); use a single comma before it when it
 * comes last (`Used, no value`). If punctuation already sits next to the dash, use that instead of adding a comma.
 */
internal fun spokenNoValue(text: String, noValue: String): String {
    if (Bindings.MISSING !in text) return text
    val dash = Bindings.MISSING
    fun punct(c: Char) = c in ",.;:!?"
    return buildString {
        var i = 0
        while (i < text.length) {
            val at = text.indexOf(dash, i)
            if (at < 0) { append(text, i, text.length); break }
            var end = at
            while (end > i && text[end - 1].isWhitespace()) end--
            append(text, i, end)
            when {
                isEmpty() -> {}
                punct(last()) -> append(' ')
                else -> append(", ")
            }
            append(noValue)
            i = at + dash.length
            while (i < text.length && text[i].isWhitespace()) i++
            if (i < text.length && !punct(text[i])) append(", ")
        }
    }
}

/** Grace #567 B3: squeeze transition state for the dropped-rows report (see [CardTile]). */
private class SqueezeReportState {
    var wasSqueezed = false
    var holdUntilPlaced = false
    var placedAfterRelease by androidx.compose.runtime.mutableStateOf(false)
}

/**
 * Recheck 22 slice 8 (row 461): measures [content] at this card's size plus [extraWDp] x [extraHDp] (the resting size),
 * without placing or drawing it, so it takes no space and is never seen. Its semantics are cleared.
 */
@Composable
private fun RestingContentProbe(extraWDp: Float, extraHDp: Float, onMeasured: () -> Unit, content: @Composable () -> Unit) {
    val density = LocalDensity.current
    val extraW = with(density) { extraWDp.dp.roundToPx() }
    val extraH = with(density) { extraHDp.dp.roundToPx() }
    val measured by rememberUpdatedState(onMeasured)
    androidx.compose.ui.layout.Layout(
        content = content,
        modifier = Modifier.clearAndSetSemantics { }.semantics { hideFromAccessibility() }.onPlaced { measured() },
    ) { measurables, constraints ->
        val w = if (constraints.hasBoundedWidth) constraints.maxWidth + extraW else constraints.maxWidth
        val h = if (constraints.hasBoundedHeight) constraints.maxHeight + extraH else constraints.maxHeight
        measurables.forEach { it.measure(Constraints.fixed(w, h)) }
        layout(0, 0) {}
    }
}

/**
 * Recheck 22 slice 7: leaf rows and items left out. A dropped container counts the leaves inside it; a dropped path
 * inside a dropped ancestor is already included in that ancestor, so it is not counted again.
 */
internal fun droppedLeftOut(dropped: Map<String, Int>): Int {
    val hidden = dropped.filterValues { it > 0 }
    return hidden.entries.sumOf { (path, n) ->
        if (hidden.keys.any { other -> other != path && path.startsWith("$other.") }) 0 else n
    }
}

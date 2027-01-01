package dev.nasawa.configlauncher.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.ui.layout.Layout
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.nasawa.configlauncher.R
import dev.nasawa.configlauncher.card.CardResolve
import dev.nasawa.configlauncher.card.CardSizing
import dev.nasawa.configlauncher.card.CardSpec
import dev.nasawa.configlauncher.config.Card
import dev.nasawa.configlauncher.config.Thresholds
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/** What a card's nodes need from the card around them: taps, long-press, and how to read dropped content. */
internal class CardNodeEnv(
    val onTap: (CardSpec.Tap, String) -> Unit,
    val onLong: () -> Unit,
    val appIcon: (String, Int) -> ImageBitmap?,
)

internal val LocalCardNodeEnv = compositionLocalOf<CardNodeEnv> { error("no CardNodeEnv") }

/**
 * #510: the home screen's keyboard focus tracking and this card's stop key, so a card's inner controls (Reload data,
 * Open) can be given their own FocusRequester and report focus. Null outside the home screen.
 */
internal val LocalCardFocusTrack = compositionLocalOf<Pair<HomeTab, String>?> { null }

/**
 * Visible spoken text of a list after layout: the [CardResolve.ListR.spokenList] heading (full item count),
 * every drawn row, then [more] (`card_more_a11y`) when the list is truncated. Hidden rows are omitted.
 * A list that fits (or is empty) keeps its resolve-time [CardResolve.ListR.spoken].
 */
internal fun visibleListSpoken(r: CardResolve.ListR, show: Int, more: String?): String {
    if (r.rows.isEmpty() || show >= r.rows.size) return r.spoken
    return (listOf(r.spokenList) + r.rows.take(show).map { it.spoken } + listOfNotNull(more)).joinToString(". ")
}

/** Filled by [ListView] with [visibleListSpoken] so the content region can name only the rows that are on screen. */
internal val LocalListVisibleSpoken = compositionLocalOf<MutableMap<String, String>?> { null }

/** Text of the resolved nodes TalkBack reads as part of the card's content region (not the ones with their own tap). */
internal fun regionSpoken(nodes: List<CardResolve.R>, listSpoken: Map<String, String> = emptyMap()): List<String> = nodes.flatMap { n ->
    when {
        n is CardResolve.Group -> if (n.tap != null) emptyList() else regionSpoken(n.children, listSpoken)
        n.tap != null -> emptyList()
        n is CardResolve.ListR -> listSpoken[n.path]?.let { listOf(it) }.orEmpty()
        else -> listOfNotNull(n.spoken)
    }
}

/** What a tappable node reads, as one string: itself, or all the text inside a tappable container. */
internal fun nodeSpoken(n: CardResolve.R): String = when (n) {
    is CardResolve.Group -> CardResolve.flatten(n.children).mapNotNull { it.spoken }.joinToString(". ")
    else -> n.spoken.orEmpty()
}

/** True when [n] contains a tappable child (a button in a plain row, a tappable icon, a tappable nested group). */
internal fun hasTappableDescendant(n: CardResolve.R): Boolean = when (n) {
    is CardResolve.Group -> n.children.any { it.tap != null || hasTappableDescendant(it) }
    else -> false
}

/** #430: Refresh and the open-link icon are read after the metrics (content is 1, stale is 2), even when they're drawn above. */
internal const val CARD_ACTION_TRAVERSAL = 1.5f

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Modifier.node(r: CardResolve.R, spoken: String? = null): Modifier {
    val env = LocalCardNodeEnv.current
    val tap = r.tap
    if (tap == null) {
        // A non-tappable row must not clearAndSetSemantics, or a Refresh (etc.) inside it is swallowed and is not a TalkBack stop.
        if (hasTappableDescendant(r)) return this
        return if (spoken == null) this.clearAndSetSemantics { }
        else this.clearAndSetSemantics { contentDescription = spoken }
    }
    val said = spoken ?: nodeSpoken(r)
    // #468: Menu on a focused control opens the card's item sheet, as it does on the card's own stop.
    val track = LocalCardFocusTrack.current
    val inner = if (track == null) Modifier else {
        val req = track.first.innerRequester(track.second, r.path)
        androidx.compose.runtime.DisposableEffect(track.first, track.second, r.path) { onDispose { track.first.forgetInner(track.second, r.path) } }
        Modifier.focusRequester(req).onFocusChanged { track.first.noteInnerFocus(track.second, r.path, req, it.isFocused) }
    }
    return this.onKeyEvent { menuKeyOpens(it, env.onLong) }
        .then(inner)
        .combinedClickable(onClick = { env.onTap(tap, r.path) }, onLongClick = env.onLong, role = Role.Button)
        .clearAndSetSemantics {
            contentDescription = said
            role = Role.Button
            // Content comes before controls: only buttons and tappable icons, not tappable tiles or text.
            if (r is CardResolve.ButtonR || r is CardResolve.IconR) traversalIndex = CARD_ACTION_TRAVERSAL
            onLongClick { env.onLong(); true }
        }
}

@Composable
internal fun CardNodes(nodes: List<CardResolve.R>, modifier: Modifier = Modifier, vertical: Boolean = true) {
    val m = LocalCardMetrics.current
    val gap = with(LocalDensity.current) { (if (vertical) m.tokens.gap else m.tokens.gap).dp.roundToPx() }
    CardFlow(vertical, gap, modifier) {
        nodes.forEach { r ->
            // Recheck 21 slice 5 (Grace #552 N3): keyed by path, so when an earlier sibling vanishes the later ones keep
            // their own composition (and their reported dropped paths) instead of being reused by position.
            androidx.compose.runtime.key(r.path) { Box(Modifier.cardChild(CardChild(r.path, r.priority, if (vertical) null else r.weight ?: if (r is CardResolve.Group || r is CardResolve.ListR || r is CardResolve.Metric) 1 else null,
                flex = r is CardResolve.ListR && r.maxItems == null, leaves = cardLeaves(r)))) { CardNode(r) } }
        }
    }
}

@Composable
internal fun CardNode(r: CardResolve.R) {
    when (r) {
        is CardResolve.Group -> GroupView(r)
        is CardResolve.Text -> TextView(r)
        is CardResolve.Metric -> MetricView(r)
        is CardResolve.ListR -> ListView(r)
        is CardResolve.IconR -> IconView(r)
        is CardResolve.Progress -> ProgressView(r)
        is CardResolve.ButtonR -> ButtonView(r)
    }
}

@Composable
private fun GroupView(g: CardResolve.Group) {
    val m = LocalCardMetrics.current
    val look = LocalCardLook.current
    when (g.kind) {
        "row" -> CardNodes(g.children, Modifier.node(g), vertical = false)
        "tile" -> Box(Modifier.node(g).clip(RoundedCornerShape(m.tokens.radiusTile.dp)).background(look.tileFill).padding(m.tokens.padTile.dp)) {
            CardNodes(g.children)
        }
        else -> CardNodes(g.children, Modifier.node(g), vertical = true)
    }
}

// ---- text

@Composable
internal fun cardStyle(role: CardSizing.Role, color: Color, mono: Boolean = false, weight: FontWeight? = null, align: TextAlign = TextAlign.Unspecified): TextStyle {
    val m = LocalCardMetrics.current
    val look = LocalCardLook.current
    val size = m.sp(role).dp.let { with(LocalDensity.current) { it.toSp() } }
    return TextStyle(
        color = color, fontSize = size,
        fontWeight = weight ?: when (role) { CardSizing.Role.Title, CardSizing.Role.Metric, CardSizing.Role.Display -> FontWeight.SemiBold; else -> FontWeight.Normal },
        fontFamily = if (mono) FontFamily.Monospace else FontFamily.Default,
        textAlign = align, shadow = if (look.onWallpaper) LabelShadow.shadow else null,
    )
}

private fun alignOf(a: String) = when (a) { "center" -> TextAlign.Center; "end" -> TextAlign.End; else -> TextAlign.Start }

/** The tone dot (§17.9): a 6 dp circle, plus ▲ for warn and ■ for error so colour is never the only signal. */
@Composable
internal fun StatusMark(tone: String, modifier: Modifier = Modifier) {
    if (tone == CardResolve.NONE) return
    val look = LocalCardLook.current
    val m = LocalCardMetrics.current
    val c = look.tone(tone)
    Row(modifier.clearAndSetSemantics { }, verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(m.tokens.dot.dp).clip(CircleShape).background(c))
        val glyph = when (tone) { "warn" -> "▲"; "error" -> "■"; else -> null }
        if (glyph != null) Text(glyph, Modifier.padding(start = m.tokens.gapS.dp), style = cardStyle(CardSizing.Role.Caption, c))
    }
}

@Composable
private fun TextView(t: CardResolve.Text) {
    val look = LocalCardLook.current
    val m = LocalCardMetrics.current
    val color = look.color(t.color, if (t.role == CardSizing.Role.Caption) look.textSecondary else look.text)
    val style = cardStyle(t.role, color, t.mono, align = alignOf(t.align))
    val backdrop = if (look.onWallpaper) LabelBackdrop.modifier(LocalLabelBackdrop.current) else Modifier
    val hasDot = t.status != CardResolve.NONE
    if (!hasDot) {
        Text(BidiNumbers.forDisplay(t.text), Modifier.fillMaxWidth().then(backdrop).node(t), style = style, maxLines = t.maxLines, overflow = TextOverflow.Ellipsis)
    } else {
        Row(Modifier.fillMaxWidth().node(t), verticalAlignment = Alignment.CenterVertically) {
            StatusMark(t.status, Modifier.padding(end = m.tokens.gapS.dp))
            Text(BidiNumbers.forDisplay(t.text), Modifier.weight(1f).then(backdrop), style = style, maxLines = t.maxLines, overflow = TextOverflow.Ellipsis)
        }
    }
}

// ---- metric

@Composable
private fun MetricView(r: CardResolve.Metric) {
    val look = LocalCardLook.current
    val m = LocalCardMetrics.current
    val value = look.color(r.color, look.text)
    Column(Modifier.node(r)) {
        r.label?.let {
            Text(it, style = cardStyle(CardSizing.Role.Caption, look.textSecondary), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            // #417: in a tight row the value ellipsizes so a sibling metric still gets room (the unit still drops first).
            Text(BidiNumbers.forDisplay(r.value), Modifier.weight(1f, fill = false), style = cardStyle(CardSizing.Role.Metric, value),
                maxLines = 1, overflow = TextOverflow.Ellipsis, softWrap = false)
            if (r.tone != CardResolve.NONE) StatusMark(r.tone, Modifier.padding(start = m.tokens.gapS.dp))
            // Too narrow: the unit goes first.
            r.unit?.let { u ->
                Text(u, Modifier.padding(start = m.tokens.gapS.dp).layout { mm, c ->
                    val p = mm.measure(Constraints(0, Constraints.Infinity, 0, c.maxHeight))
                    if (p.width > c.maxWidth) layout(0, 0) { } else layout(p.width, p.height) { p.place(0, 0) }
                }, style = cardStyle(CardSizing.Role.Caption, look.textSecondary), maxLines = 1, softWrap = false)
            }
        }
    }
}

// ---- list

@Composable
private fun ListView(r: CardResolve.ListR) {
    val look = LocalCardLook.current
    val m = LocalCardMetrics.current
    val measurer: TextMeasurer = rememberTextMeasurer()
    val bodyStyle = cardStyle(CardSizing.Role.Body, look.color(r.color, look.text))
    val capStyle = cardStyle(CardSizing.Role.Caption, look.textSecondary)
    val density = LocalDensity.current
    val rowPx = remember(bodyStyle, density) { measurer.measure("Ag", bodyStyle).size.height + with(density) { m.tokens.gapS.dp.roundToPx() } }
    val labelPx = remember(capStyle, density) { measurer.measure("Ag", capStyle).size.height }
    val words = LocalCardWords.current
    IntrinsicGuard { BoxWithConstraints {
        val avail = if (constraints.hasBoundedHeight) constraints.maxHeight else Int.MAX_VALUE
        val roomForRows = if (avail == Int.MAX_VALUE) Int.MAX_VALUE else ((avail - (if (r.label != null) labelPx else 0)) / rowPx).coerceAtLeast(0)
        val cap = r.maxItems ?: Int.MAX_VALUE
        val total = r.rows.size
        // `+N more` takes the last row it can: show what fits less one when something is left out.
        var show = minOf(total, cap, roomForRows)
        if (show < total && roomForRows != Int.MAX_VALUE && show == roomForRows && show > 0) show -= 1
        else if (show < total && show == cap && roomForRows - show < 1 && show > 0) show -= 1
        // Recheck 22 slice 7 follow-up: rows this list would render but does not show for space count as left out.
        // Stored under `<path>.rows`, so the flow's own report for `<path>` does not overwrite it, and a list that is
        // later dropped whole is counted once (the ancestor path already includes these rows).
        val droppedMap = LocalDropped.current
        val rendered = r.maxItems?.let { minOf(total, it) } ?: total
        val hiddenRows = if (avail == Int.MAX_VALUE) 0 else (rendered - show).coerceAtLeast(0)
        if (droppedMap != null) {
            val key = r.path + ".rows"
            if (hiddenRows > 0) { if (droppedMap[key] != hiddenRows) droppedMap[key] = hiddenRows } else droppedMap.remove(key)
            androidx.compose.runtime.DisposableEffect(droppedMap, key) { onDispose { droppedMap.remove(key) } }
        }
        val moreN = (total - show).takeIf { show < total && it > 0 }
        val visible = visibleListSpoken(r, show, moreN?.let { words.more(it) })
        val holder = LocalListVisibleSpoken.current
        LaunchedEffect(r.path, visible) { holder?.set(r.path, visible) }
        // #419: a non-tappable list is spoken by the content region (or replaced by the `summary`), so it adds no
        // spoken node of its own; otherwise merging the region would read the list twice. A tappable list is its own
        // stop and uses the same visible (heading + drawn rows + `card_more_a11y`) phrase.
        Column(Modifier.node(r, spoken = if (r.tap != null) visible else null)) {
            r.label?.let { Text(it, style = capStyle, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            if (total == 0) {
                Text(r.emptyText, style = bodyStyle.copy(color = look.textSecondary), maxLines = 1, overflow = TextOverflow.Ellipsis)
            } else {
                r.rows.take(show).forEach { row ->
                    Row(Modifier.fillMaxWidth().heightIn(min = with(density) { (rowPx - m.tokens.gapS.dp.roundToPx()).toDp() }), verticalAlignment = Alignment.CenterVertically) {
                        StatusMark(row.status, Modifier.padding(end = m.tokens.gapS.dp))
                        Text(BidiNumbers.forDisplay(row.text), Modifier.weight(1f), style = bodyStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        row.caption?.let { Text(BidiNumbers.forDisplay(it), Modifier.padding(start = m.tokens.gap.dp), style = capStyle, maxLines = 1) }
                    }
                    Spacer(Modifier.height(m.tokens.gapS.dp))
                }
                // New F: the `+N more` line is drawn only when it fits whole below the rows shown (it is caption-high,
                // like the label). When no row fits and the leftover is shorter than that line, it is left out rather
                // than cut at the card's bottom edge. `show` is unchanged, so the left-out count stays as it was.
                val moreTop = (if (r.label != null) labelPx else 0) + show * rowPx
                val moreFits = avail == Int.MAX_VALUE || avail - moreTop >= labelPx
                if (show < total && moreFits) {
                    val n = total - show
                    val ctx = LocalContext.current
                    val moreText = ResourceLocale.wrapEnglishCardMore(
                        ctx,
                        ResourceLocale.string(ctx, R.string.card_more, n),
                        LocalLayoutDirection.current == LayoutDirection.Rtl,
                    )
                    Text(moreText, style = capStyle, maxLines = 1,
                        modifier = Modifier.clearAndSetSemantics {
                            // TalkBack reads card_more_a11y; the drawn isolate stays in Text so tests can see it.
                            contentDescription = words.more(n)
                            text = AnnotatedString(moreText)
                        })
                }
            }
        }
    } }
}

/**
 * A subcomposing child (the list reads its room in dp) can't answer intrinsic questions, and [CardFlow] and the row ask
 * them. So this wrapper answers for it: no minimum, and as wide as it is let be (a list fills the row or column).
 */
@Composable
private fun IntrinsicGuard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Layout(content, modifier, object : androidx.compose.ui.layout.MeasurePolicy {
        override fun androidx.compose.ui.layout.MeasureScope.measure(measurables: List<androidx.compose.ui.layout.Measurable>, constraints: androidx.compose.ui.unit.Constraints): androidx.compose.ui.layout.MeasureResult {
            val p = measurables.single().measure(constraints)
            return layout(p.width, p.height) { p.place(0, 0) }
        }
        override fun androidx.compose.ui.layout.IntrinsicMeasureScope.minIntrinsicWidth(measurables: List<androidx.compose.ui.layout.IntrinsicMeasurable>, height: Int) = 0
        override fun androidx.compose.ui.layout.IntrinsicMeasureScope.minIntrinsicHeight(measurables: List<androidx.compose.ui.layout.IntrinsicMeasurable>, width: Int) = 0
        override fun androidx.compose.ui.layout.IntrinsicMeasureScope.maxIntrinsicWidth(measurables: List<androidx.compose.ui.layout.IntrinsicMeasurable>, height: Int) = 100_000
        override fun androidx.compose.ui.layout.IntrinsicMeasureScope.maxIntrinsicHeight(measurables: List<androidx.compose.ui.layout.IntrinsicMeasurable>, width: Int) = 0
    })
}

// ---- icon

@Composable
private fun IconView(r: CardResolve.IconR) {
    val look = LocalCardLook.current
    val m = LocalCardMetrics.current
    val env = LocalCardNodeEnv.current
    val size = (if (m.spanH >= 2 && m.spanW >= 3) m.tokens.iconL else m.tokens.icon).dp
    val color = look.color(r.color, look.text)
    val px = with(LocalDensity.current) { size.roundToPx() }
    val app = r.pkg?.let { p -> remember(p, px) { env.appIcon(p, px) } }
    Box(Modifier.size(size).node(r)) { IconGlyph(r.name, app, color, size) }
}

@Composable
internal fun IconGlyph(name: String?, app: ImageBitmap?, color: Color, size: Dp, modifier: Modifier = Modifier) {
    val px = with(LocalDensity.current) { size.toPx() }
    Canvas(modifier.size(size)) {
        if (app != null) drawImage(app, dstSize = androidx.compose.ui.unit.IntSize(px.roundToInt(), px.roundToInt()))
        else with(CardGlyphs) { glyph(name ?: "", color, px) }
    }
}

// ---- progress

@Composable
private fun ProgressView(r: CardResolve.Progress) {
    val look = LocalCardLook.current
    val m = LocalCardMetrics.current
    val fill = r.color?.let { look.color(it, look.tone(r.tone)) }
    val density = LocalDensity.current
    if (m.ring) {
        Box(Modifier.node(r)) {
            Canvas(Modifier.size((m.tokens.iconL * 2).dp)) { drawRing(r, look, fill, size.minDimension, density.density) }
        }
        return
    }
    Row(Modifier.fillMaxWidth().node(r), verticalAlignment = Alignment.CenterVertically) {
        // Label drops before the bar.
        r.label?.let { l ->
            Text(l, Modifier.padding(end = m.tokens.gap.dp).layout { mm, c ->
                val p = mm.measure(Constraints(0, Constraints.Infinity, 0, c.maxHeight))
                val barMin = with(density) { 40.dp.roundToPx() }
                if (p.width > c.maxWidth - barMin) layout(0, 0) { } else layout(p.width, p.height) { p.place(0, 0) }
            }, style = cardStyle(CardSizing.Role.Caption, look.textSecondary, mono = false), maxLines = 1, softWrap = false)
        }
        val h = (if (r.ticks) 14 * m.k else 8 * m.k).toFloat().dp
        Canvas(Modifier.weight(1f).height(h)) { drawBar(r, look, fill, density.density) }
    }
}

private fun lit(percent: Double?, n: Int): Int {
    percent ?: return 0
    val x = percent / 100.0 * n
    return (if (percent > 0.0) maxOf(1, floor(x + 0.5).toInt()) else 0).coerceAtMost(n)
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawBar(r: CardResolve.Progress, look: CardLook, fill: Color?, d: Float) {
    val w = size.width; val h = size.height
    fun toneColor(t: String) = fill ?: look.tone(t)
    when {
        r.ticks -> {
            val count = r.count ?: (w / d / 2f).toInt().coerceIn(Card.MIN_TICKS, Card.MAX_TICKS)
            val tick = (w / (2 * count - 1)).coerceAtLeast(0.5f)
            val on = lit(r.percent, count)
            for (i in 0 until count) {
                val t = Thresholds.barUnitTone(r.positionTones, ticks = true, i, count, r.thresholds, r.tone)
                val c = if (i < on) toneColor(t) else look.track
                val x = i * 2 * tick
                drawRoundRect(c, Offset(x, 0f), Size(tick, h), CornerRadius(tick / 2))
            }
        }
        r.segments != null -> {
            val n = r.segments
            val gap = 2f * d
            val sw = ((w - gap * (n - 1)) / n).coerceAtLeast(1f)
            val on = lit(r.percent, n)
            for (i in 0 until n) {
                val t = Thresholds.barUnitTone(r.positionTones, ticks = false, i, n, r.thresholds, r.tone)
                drawRoundRect(if (i < on) toneColor(t) else look.track, Offset(i * (sw + gap), 0f), Size(sw, h), CornerRadius(h / 2))
            }
        }
        else -> {
            drawRoundRect(look.track, Offset.Zero, Size(w, h), CornerRadius(h / 2))
            val p = r.percent
            if (p != null && p > 0.0) drawRoundRect(toneColor(r.tone), Offset.Zero, Size(maxOf(h, (w * p / 100.0).toFloat()), h), CornerRadius(h / 2))
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawRing(r: CardResolve.Progress, look: CardLook, fill: Color?, side: Float, d: Float) {
    val stroke = 6f * d
    val tl = Offset(stroke / 2, stroke / 2)
    val sz = Size(side - stroke, side - stroke)
    drawArc(look.track, -90f, 360f, false, tl, sz, style = Stroke(stroke))
    val p = r.percent
    if (p != null && p > 0.0) drawArc(fill ?: look.tone(r.tone), -90f, (360.0 * p / 100.0).toFloat(), false, tl, sz, style = Stroke(stroke, cap = StrokeCap.Round))
}

// ---- button

@Composable
private fun ButtonView(r: CardResolve.ButtonR) {
    val look = LocalCardLook.current
    val m = LocalCardMetrics.current
    val color = look.color(r.color, look.text)
    // Icon-only at compact width; the label stays in TalkBack.
    val iconOnly = r.icon != null && m.width == CardSizing.Width.Compact
    Box(Modifier.heightIn(min = 48.dp).node(r), contentAlignment = Alignment.CenterStart) {
        Row(Modifier.heightIn(min = 36.dp).clip(RoundedCornerShape(50)).background(color.copy(alpha = 0.14f))
            .padding(horizontal = m.tokens.gap.dp, vertical = m.tokens.gapS.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(m.tokens.gapS.dp)) {
            r.icon?.let { IconGlyph(it, null, color, m.tokens.icon.dp) }
            if (!iconOnly) Text(r.label, style = cardStyle(CardSizing.Role.Body, color, weight = FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Recheck 22 slice 7: leaf rows and items under [r]. A container counts its descendants; a leaf counts 1. */
internal fun cardLeaves(r: CardResolve.R): Int = when (r) {
    is CardResolve.Group -> r.children.sumOf { cardLeaves(it) }
    // Recheck 22 slice 7 follow-up: a bound list counts the rows it would render from the bound data.
    is CardResolve.ListR -> r.maxItems?.let { minOf(r.rows.size, it) } ?: r.rows.size
    else -> 1
}

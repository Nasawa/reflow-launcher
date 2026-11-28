package dev.nasawa.configlauncher.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import dev.nasawa.configlauncher.card.CardLayers
import dev.nasawa.configlauncher.card.CardSizing
import dev.nasawa.configlauncher.card.CardSpec

/**
 * #362 RW-2 (reflow-widgets.md §4.4): the part of a `picture` with `overflow: true` that lies outside its card.
 *
 * It is **decorative**: no pointer input (so taps and long-presses fall through to whatever is under it) and no
 * semantics (so TalkBack never lands on it). The page draws it first, under the app grid and every card, so it sits
 * beneath neighbouring cards; it is inside the page, so it moves with the page during a swipe, and the page clips it to
 * the pager's slot, so it never reaches the title bar, page label, page indicator, dock, rail, banner or system bars.
 * The card tile draws the inside part itself; here the card's rounded shape is cut out of the clip, so a translucent
 * picture is never drawn twice. It reaches at most 25% of the card's width or height past an edge.
 *
 * [modifier] has the same offset and size as the card's tile.
 */
@Composable
internal fun CardOverflowArt(view: CardView, cellDp: Float, pictures: CardPictures, modifier: Modifier) {
    val spec = view.spec
    if (!CardLayers.hasOverflow(spec.layers)) return
    val dark = currentHomeDark()
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val drawn = remember(spec.layers) { CardSpec.drawnLayers(spec.layers) }
    val radiusDp = CardSizing.tokens(cellDp.toDouble()).radiusCard
    // Reading the bitmaps in composition is how a finished load redraws this.
    val art = drawn.mapIndexedNotNull { i, l ->
        val p = l as? CardSpec.Layer.Picture ?: return@mapIndexedNotNull null
        if (!p.overflow) return@mapIndexedNotNull null
        val name = CardLayers.pick(p, view.env, { pictures.has(spec.id, it) }, { pictures.listed(spec.id, it) }) ?: return@mapIndexedNotNull null
        val bmp = pictures.bitmap(spec.id, name) ?: return@mapIndexedNotNull null
        val above = drawn.indexOfFirst { it is CardSpec.Layer.Content }.let { it in 0 until i }
        Triple(p, bmp, CardLayers.opacity(p, above).toFloat())
    }
    if (art.isEmpty()) return
    Box(modifier.drawBehind {
        val w = size.width; val h = size.height
        val card = Path().apply { addRoundRect(RoundRect(0f, 0f, w, h, CornerRadius(radiusDp * density))) }
        clipPath(card, ClipOp.Difference) {
            clipRect(-w * CardLayers.OVERFLOW.toFloat(), -h * CardLayers.OVERFLOW.toFloat(), w * (1 + CardLayers.OVERFLOW.toFloat()), h * (1 + CardLayers.OVERFLOW.toFloat())) {
                art.forEach { (p, bmp, a) -> drawPictureArt(bmp, p, a, CardLayers.Scrim.None, dark, rtl, null, inCard = false) }
            }
        }
    })
}

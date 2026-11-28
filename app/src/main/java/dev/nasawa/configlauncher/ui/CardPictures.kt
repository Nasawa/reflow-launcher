package dev.nasawa.configlauncher.ui

import androidx.compose.ui.graphics.ImageBitmap
import dev.nasawa.configlauncher.card.CardSpec

/**
 * #362 RW-2 / #363 RW-3: where a card's `picture` layers get their pixels (reflow-widgets.md §4.4). [has] says a file of
 * that name is in the card's pictures folder (so a missing `src` falls back to `default`); [bitmap] is the decoded
 * image, or null while it loads or after it fails, and the card surface shows meanwhile. Reading either in
 * composition is how a finished load or a changed folder redraws the card.
 *
 * [want] tells the loader a layer is showing [name] on a card of this many pixels, so it decodes down to the size the
 * picture will be drawn at, and only the picture that is showing. [release] says the layer is gone.
 */
interface CardPictures {
    fun has(cardId: String, name: String): Boolean
    fun bitmap(cardId: String, name: String): ImageBitmap?
    fun want(cardId: String, slot: Int, name: String, layer: CardSpec.Layer.Picture, cardWidthPx: Int, cardHeightPx: Int, rtl: Boolean) {}
    fun release(cardId: String, slot: Int) {}
}

/** No card has pictures: every picture layer is skipped silently (previews, and tests that don't draw any). */
object NoPictures : CardPictures {
    override fun has(cardId: String, name: String) = false
    override fun bitmap(cardId: String, name: String): ImageBitmap? = null
}

package dev.nasawa.configlauncher.ui

import androidx.compose.ui.graphics.ImageBitmap

/**
 * #362 RW-2: where a card's `picture` layers get their pixels (reflow-widgets.md §4.4). The loader, its decode caps and
 * the folder watch are #363; the renderer only asks. [has] says a file of that name is in the card's pictures folder
 * (so a missing `src` falls back to `default`); [bitmap] is the decoded image, or null while it loads or after it fails,
 * and the card surface shows meanwhile. Reading it in composition is how a finished load redraws the card.
 */
interface CardPictures {
    fun has(cardId: String, name: String): Boolean
    fun bitmap(cardId: String, name: String): ImageBitmap?
}

/** Production until #363 lands: no card has pictures, so every picture layer is skipped silently. */
object NoPictures : CardPictures {
    override fun has(cardId: String, name: String) = false
    override fun bitmap(cardId: String, name: String): ImageBitmap? = null
}

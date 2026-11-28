package dev.nasawa.configlauncher.widgetdata

import dev.nasawa.configlauncher.card.CardLayers
import dev.nasawa.configlauncher.config.Card
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * #363 RW-3 (reflow-widgets.md §4.4, §4.6): the rules for a card's picture files, pure Kotlin. A card's pictures live
 * in `.configlauncher/widgets-data/<elementId>/<name>`, a folder derived from the element id; a card can name a file
 * in it, never a path. Nothing here reads a file or writes anything.
 */
object CardPictureFiles {
    /** 1 MiB per file. */
    const val MAX_BYTES = 1 shl 20
    /** 2048 px on the longest side. */
    const val MAX_SIDE = 2048
    /** At most 8 distinct picture files kept per card. */
    const val MAX_FILES = 8
    /** Total decoded bitmap budget per card: 4 MiB. */
    const val BUDGET_BYTES = 4 shl 20

    /** `widgets-data/<id>`, or null when [id] couldn't be a safe folder name. */
    fun dir(id: String): String? = WidgetData.fileName(id)?.let { "${WidgetData.DIR}/$id" }

    /**
     * §4.6: a name that starts with `.` or ends in `.tmp` or `.part` is a half-written or hidden file and never read
     * (the agent writes `.x.webp.tmp`, then renames).
     */
    fun ignored(name: String) = name.startsWith(".") || name.endsWith(".tmp") || name.endsWith(".part")

    /** A name the launcher may read from a pictures folder: the §4.4 file-name check, and not an [ignored] one. */
    fun legal(name: String) = !ignored(name) && CardLayers.legalName(name)

    enum class Format { Png, Jpeg, Webp }

    /** What the header of a picture file says, or why it can't be shown. */
    sealed interface Probe {
        data class Ok(val format: Format, val width: Int, val height: Int) : Probe
        /** Not a PNG, JPEG or WebP (SVG and GIF included), animated, or larger than [MAX_SIDE], or cut short. */
        data class Bad(val reason: String) : Probe
    }

    /**
     * The format by its magic bytes (the extension is never trusted), the pixel size, whether it is a complete file
     * (PNG `IEND`, JPEG `EOI`, WebP RIFF size), and, for PNG and WebP, whether it is animated. Pure, so the size caps
     * and a truncated file are testable without decoding a pixel.
     */
    fun probe(b: ByteArray): Probe {
        if (b.size > MAX_BYTES) return Probe.Bad("larger than 1 MiB")
        val r = when {
            b.size >= 8 && b[0] == 0x89.toByte() && b[1] == 'P'.code.toByte() && b[2] == 'N'.code.toByte() && b[3] == 'G'.code.toByte() -> png(b)
            b.size >= 3 && b[0] == 0xFF.toByte() && b[1] == 0xD8.toByte() && b[2] == 0xFF.toByte() -> jpeg(b)
            b.size >= 12 && ascii(b, 0, "RIFF") && ascii(b, 8, "WEBP") -> webp(b)
            else -> return Probe.Bad("not a PNG, JPEG or WebP")
        } ?: return Probe.Bad("the header is cut short or not valid")
        val (fmt, w, h) = r
        if (w <= 0 || h <= 0) return Probe.Bad("no pixels")
        if (maxOf(w, h) > MAX_SIDE) return Probe.Bad("larger than $MAX_SIDE px")
        return Probe.Ok(fmt, w, h)
    }

    private fun ascii(b: ByteArray, at: Int, s: String) = b.size >= at + s.length && s.indices.all { b[at + it] == s[it].code.toByte() }
    private fun be32(b: ByteArray, at: Int) = ((b[at].toInt() and 0xFF) shl 24) or ((b[at + 1].toInt() and 0xFF) shl 16) or ((b[at + 2].toInt() and 0xFF) shl 8) or (b[at + 3].toInt() and 0xFF)
    private fun be16(b: ByteArray, at: Int) = ((b[at].toInt() and 0xFF) shl 8) or (b[at + 1].toInt() and 0xFF)
    private fun le16(b: ByteArray, at: Int) = (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8)
    private fun le24(b: ByteArray, at: Int) = le16(b, at) or ((b[at + 2].toInt() and 0xFF) shl 16)

    /**
     * True when [b] is a structurally complete PNG, JPEG or WebP (IEND / EOI / RIFF size). A truncated file with a
     * valid header is not complete, so the decoder must not be asked for a partial bitmap.
     */
    fun complete(b: ByteArray): Boolean = when {
        b.size >= 8 && b[0] == 0x89.toByte() && b[1] == 'P'.code.toByte() && b[2] == 'N'.code.toByte() && b[3] == 'G'.code.toByte() -> png(b) != null
        b.size >= 3 && b[0] == 0xFF.toByte() && b[1] == 0xD8.toByte() && b[2] == 0xFF.toByte() -> jpeg(b) != null
        b.size >= 12 && ascii(b, 0, "RIFF") && ascii(b, 8, "WEBP") -> webp(b) != null
        else -> false
    }

    private fun png(b: ByteArray): Triple<Format, Int, Int>? {
        if (b.size < 24 || !ascii(b, 12, "IHDR")) return null
        val w = be32(b, 16); val h = be32(b, 20)
        // Walk every chunk with unsigned lengths so a huge length can't overflow `i` or throw. An APNG has an `acTL`
        // chunk; animated formats aren't shown. A file with no `IEND` is truncated.
        var i = 8L
        val n = b.size.toLong()
        var iend = false
        while (i + 8 <= n) {
            val len = be32(b, i.toInt()).toLong() and 0xFFFFFFFFL
            val next = i + 12 + len
            if (next > n || next < i) return null
            val at = i.toInt()
            if (ascii(b, at + 4, "acTL")) return null
            if (ascii(b, at + 4, "IEND")) { iend = true; break }
            i = next
        }
        if (!iend) return null
        return Triple(Format.Png, w, h)
    }

    private fun jpeg(b: ByteArray): Triple<Format, Int, Int>? {
        var i = 2
        var dim: Triple<Format, Int, Int>? = null
        var eoi = false
        while (i + 1 < b.size) {
            if (b[i] != 0xFF.toByte()) { i++; continue }
            val m = b[i + 1].toInt() and 0xFF
            if (m == 0xFF) { i++; continue }
            if (m == 0xD9) { eoi = true; break } // EOI
            if (m == 0xD8 || m == 0x01 || m in 0xD0..0xD7) { i += 2; continue }
            if (i + 4 > b.size) return null
            val len = be16(b, i + 2)
            // SOF0..SOF15 except DHT (C4), JPG (C8) and DAC (CC) carry the frame size.
            if (m in 0xC0..0xCF && m != 0xC4 && m != 0xC8 && m != 0xCC) {
                if (i + 9 > b.size) return null
                dim = Triple(Format.Jpeg, be16(b, i + 7), be16(b, i + 5))
            }
            if (m == 0xDA) {
                // SOS: the scan is not length-prefixed; look for EOI in the rest of the file.
                i += 2 + len
                while (i + 1 < b.size) {
                    if (b[i] == 0xFF.toByte() && (b[i + 1].toInt() and 0xFF) == 0xD9) { eoi = true; break }
                    i++
                }
                break
            }
            if (len < 2) return null
            i += 2 + len
        }
        return if (eoi) dim else null
    }

    private fun webp(b: ByteArray): Triple<Format, Int, Int>? {
        // RIFF size at offset 4 is the file size minus 8; a truncated file is shorter than it claims.
        if (b.size < 12) return null
        val declared = (b[4].toLong() and 0xFF) or ((b[5].toLong() and 0xFF) shl 8) or
            ((b[6].toLong() and 0xFF) shl 16) or ((b[7].toLong() and 0xFF) shl 24)
        if (b.size.toLong() != declared + 8) return null
        return when {
            ascii(b, 12, "VP8 ") -> if (b.size >= 30 && b[23] == 0x9d.toByte() && b[24] == 0x01.toByte() && b[25] == 0x2a.toByte())
                Triple(Format.Webp, le16(b, 26) and 0x3fff, le16(b, 28) and 0x3fff) else null
            ascii(b, 12, "VP8L") -> if (b.size >= 25 && b[20] == 0x2f.toByte()) {
                val b0 = b[21].toInt() and 0xFF; val b1 = b[22].toInt() and 0xFF; val b2 = b[23].toInt() and 0xFF; val b3 = b[24].toInt() and 0xFF
                Triple(Format.Webp, 1 + (b0 or ((b1 and 0x3f) shl 8)), 1 + ((b1 shr 6) or (b2 shl 2) or ((b3 and 0x0f) shl 10)))
            } else null
            // VP8X: bit 1 of the flags is "animation".
            ascii(b, 12, "VP8X") -> if (b.size < 30 || b[20].toInt() and 0x02 != 0) null else Triple(Format.Webp, 1 + le24(b, 24), 1 + le24(b, 27))
            else -> null
        }
    }

    /** One picture layer's raw `src` and `default`, at its real index in `layers`. */
    data class LayerRef(val index: Int, val src: String, val default: String?)

    /** The picture layers of a card element that count (the first [Card.MAX_LAYERS]), with their real indexes. */
    fun layers(element: JsonObject): List<LayerRef> {
        val arr = element["layers"] as? JsonArray ?: return emptyList()
        return arr.take(Card.MAX_LAYERS).mapIndexedNotNull { i, e ->
            val l = e as? JsonObject ?: return@mapIndexedNotNull null
            if ((l["kind"] as? JsonPrimitive)?.content != "picture") return@mapIndexedNotNull null
            val src = (l["src"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return@mapIndexedNotNull null
            LayerRef(i, src, (l["default"] as? JsonPrimitive)?.takeIf { it.isString }?.content)
        }
    }

    /**
     * #363 / Pragma #379: a picture a layer is showing that the 4 MiB decoded-pixel budget forced out or to a
     * coarser decode. Phone-only (the draw size is known only after layout), one per affected layer, rechecked
     * on each layout load like the contrast warnings. Never in validate.py. The 8-file cap is a silent eviction
     * of pictures that are not showing, and never emits one of these lines.
     */
    data class BudgetNote(val cardId: String, val layerIndex: Int, val dropped: Boolean)

    fun budgetWarning(path: String, layerIndex: Int, dropped: Boolean): String {
        val dest = if (dropped) "this picture isn't shown" else "this picture is shown at lower resolution"
        return """$path.layers[$layerIndex].picture: pictures go over the 4 MiB limit for decoded pictures, so $dest. Use fewer or smaller pictures."""
    }
}

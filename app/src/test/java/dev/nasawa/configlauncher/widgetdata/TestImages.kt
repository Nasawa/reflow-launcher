package dev.nasawa.configlauncher.widgetdata

import java.io.ByteArrayOutputStream

/** #363 tests: the smallest byte strings whose headers [CardPictureFiles.probe] reads (no pixels; decode tests use a real Bitmap). */
internal object TestImages {
    private fun be32(o: ByteArrayOutputStream, v: Int) { o.write(v ushr 24); o.write(v ushr 16); o.write(v ushr 8); o.write(v) }
    private fun le16(o: ByteArrayOutputStream, v: Int) { o.write(v); o.write(v ushr 8) }
    private fun le32(o: ByteArrayOutputStream, v: Int) { le16(o, v); le16(o, v ushr 16) }

    /** A complete PNG (IHDR, an IDAT stub, IEND); [animated] puts an `acTL` chunk first, like an APNG. [pad] grows the file. */
    fun png(w: Int, h: Int, animated: Boolean = false, pad: Int = 0): ByteArray {
        val o = ByteArrayOutputStream()
        o.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
        be32(o, 13); o.write("IHDR".toByteArray()); be32(o, w); be32(o, h); o.write(byteArrayOf(8, 6, 0, 0, 0)); be32(o, 0)
        if (animated) { be32(o, 8); o.write("acTL".toByteArray()); be32(o, 2); be32(o, 0); be32(o, 0) }
        be32(o, pad); o.write("IDAT".toByteArray()); o.write(ByteArray(pad)); be32(o, 0)
        // Standard IEND: zero length, type IEND, CRC AE426082.
        be32(o, 0); o.write("IEND".toByteArray()); be32(o, 0xAE426082.toInt())
        return o.toByteArray()
    }

    /** A PNG whose first chunk after IHDR claims a length that would overflow a signed 32-bit walk. */
    fun pngChunkOverflow(w: Int = 10, h: Int = 10): ByteArray {
        val o = ByteArrayOutputStream()
        o.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
        be32(o, 13); o.write("IHDR".toByteArray()); be32(o, w); be32(o, h); o.write(byteArrayOf(8, 6, 0, 0, 0)); be32(o, 0)
        be32(o, 0x7FFFFFFF); o.write("ABCD".toByteArray()); be32(o, 0)
        return o.toByteArray()
    }

    fun jpeg(w: Int, h: Int, pad: Int = 0): ByteArray {
        val o = ByteArrayOutputStream()
        o.write(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0, 16)); o.write("JFIF".toByteArray()); o.write(ByteArray(11))
        o.write(byteArrayOf(0xFF.toByte(), 0xC0.toByte(), 0, 17, 8, (h ushr 8).toByte(), h.toByte(), (w ushr 8).toByte(), w.toByte(), 3, 1, 0x22, 0, 2, 0x11, 1, 3, 0x11, 1))
        o.write(ByteArray(pad))
        o.write(byteArrayOf(0xFF.toByte(), 0xD9.toByte())) // EOI
        return o.toByteArray()
    }

    /** Lossy WebP (`VP8 `). */
    fun webp(w: Int, h: Int, pad: Int = 0): ByteArray {
        val o = ByteArrayOutputStream()
        o.write("RIFF".toByteArray()); le32(o, 4 + 8 + 10 + pad); o.write("WEBP".toByteArray())
        o.write("VP8 ".toByteArray()); le32(o, 10 + pad)
        o.write(byteArrayOf(0x10, 0, 0, 0x9d.toByte(), 0x01, 0x2a)); le16(o, w); le16(o, h); o.write(ByteArray(pad))
        return o.toByteArray()
    }

    /** Lossless WebP (`VP8L`). */
    fun webpLossless(w: Int, h: Int): ByteArray {
        val o = ByteArrayOutputStream()
        o.write("RIFF".toByteArray()); le32(o, 4 + 8 + 5); o.write("WEBP".toByteArray())
        o.write("VP8L".toByteArray()); le32(o, 5); o.write(0x2f)
        val bits = (w - 1) or ((h - 1) shl 14)
        le32(o, bits)
        return o.toByteArray()
    }

    /** Extended WebP (`VP8X`), animated when [animated]. */
    fun webpExtended(w: Int, h: Int, animated: Boolean): ByteArray {
        val o = ByteArrayOutputStream()
        o.write("RIFF".toByteArray()); le32(o, 4 + 8 + 10); o.write("WEBP".toByteArray())
        o.write("VP8X".toByteArray()); le32(o, 10); o.write(if (animated) 0x02 else 0); o.write(ByteArray(3))
        o.write((w - 1)); o.write((w - 1) ushr 8); o.write((w - 1) ushr 16)
        o.write((h - 1)); o.write((h - 1) ushr 8); o.write((h - 1) ushr 16)
        return o.toByteArray()
    }

    val SVG = """<svg xmlns="http://www.w3.org/2000/svg" width="10" height="10"><rect width="10" height="10"/></svg>""".toByteArray()
    val GIF = "GIF89a".toByteArray() + ByteArray(20)
}

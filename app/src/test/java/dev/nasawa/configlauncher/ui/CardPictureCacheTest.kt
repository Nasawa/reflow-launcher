package dev.nasawa.configlauncher.ui

import android.graphics.Bitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.card.CardSpec
import dev.nasawa.configlauncher.widgetdata.CardPictureFiles
import dev.nasawa.configlauncher.widgetdata.CardPictureFolders
import dev.nasawa.configlauncher.widgetdata.CardPictureFolders.Folder
import dev.nasawa.configlauncher.widgetdata.CardPictureFolders.Info
import dev.nasawa.configlauncher.widgetdata.CardPictureFolders.Read
import dev.nasawa.configlauncher.widgetdata.TestImages
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream

/**
 * #363 RW-3: the decode side of pictures (reflow-widgets.md §4.4/§4.6). The file reads and the real decoder are faked or
 * shrunk to what is being asked: decode-to-size, only the picture showing, last-good on failure, the 8-file and 4 MiB caps.
 * No real clock and no real dispatcher: loads run inline.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class CardPictureCacheTest {
    private fun layer(fit: String = "cover", width: Double? = null) =
        CardSpec.Layer.Picture("a.png", null, fit, width, "center", 0.0, 0.0, 1.0, false, CardSpec.Scrim.None)

    private class Rig(val reads: MutableMap<String, Read>) {
        val decoded = mutableListOf<Pair<Int, Int>>() // name hash, sample
        val reports = mutableListOf<List<Any>>()
        lateinit var cache: CardPictureCache
    }

    private fun ok(w: Int, h: Int, key: String) = Read.Ok(ByteArray(3), key, CardPictureFiles.Probe.Ok(CardPictureFiles.Format.Png, w, h))

    /** [srcs] is each name's decoded size at sample 1; the fake decoder returns that divided by the sample. */
    private fun rig(reads: Map<String, Read>, failDecode: Set<String> = emptySet(), srcs: (String) -> Pair<Int, Int> = { 100 to 100 }): Rig {
        val r = Rig(reads.toMutableMap())
        var current = ""
        r.cache = CardPictureCache(
            CoroutineScope(Dispatchers.Unconfined),
            read = { _, name -> current = name; r.reads[name] ?: Read.Gone },
            report = { id, name, key, okk, had -> r.reports += listOf(id, name, key, okk, had) },
            io = Dispatchers.Unconfined,
            retryMs = 0,
            decode = { _, sample ->
                r.decoded += (current.hashCode() to sample)
                if (current in failDecode) null else srcs(current).let { (w, h) -> ImageBitmap(maxOf(1, w / sample), maxOf(1, h / sample)) }
            },
        )
        return r
    }

    private fun folder(vararg files: Pair<String, String>) = mapOf("w-1" to Folder(files.associate { (n, k) -> n to Info(100, k) }))

    @Test fun decodesDownToTheSizeItIsDrawnAtAndOnlyTheOneShowing() {
        val r = rig(mapOf("a.png" to ok(800, 800, "k1"), "b.png" to ok(800, 800, "k1")), srcs = { 800 to 800 })
        r.cache.update(folder("a.png" to "k1", "b.png" to "k1"))
        assertTrue(r.cache.has("w-1", "a.png")); assertFalse(r.cache.has("w-1", "nope.png"))
        assertNull("not asked for yet", r.cache.bitmap("w-1", "a.png"))
        // Cover on a 200×100 card draws 200×200: 800 → 400 → 200 is the smallest sample that is still enough.
        r.cache.want("w-1", 0, "a.png", layer(), 200, 100, false)
        val bmp = r.cache.bitmap("w-1", "a.png")!!
        assertEquals(200, bmp.width); assertEquals(200, bmp.height)
        assertEquals(listOf("a.png".hashCode() to 4), r.decoded)
        assertNull("b.png isn't showing, so it isn't decoded", r.cache.bitmap("w-1", "b.png"))
        // Fixed width 0.25 of a 400 px card is 100 px wide: a finer sample than cover would need.
        r.cache.want("w-1", 1, "b.png", layer("fixed", 0.25), 400, 400, false)
        assertEquals(100, r.cache.bitmap("w-1", "b.png")!!.width)
    }

    @Test fun aChangedFileIsReadAgainAndAnUnchangedOneIsNot() {
        val r = rig(mapOf("a.png" to ok(100, 100, "k1")))
        r.cache.update(folder("a.png" to "k1"))
        r.cache.want("w-1", 0, "a.png", layer(), 100, 100, false)
        val first = r.cache.bitmap("w-1", "a.png")!!
        r.cache.update(folder("a.png" to "k1")); r.cache.want("w-1", 0, "a.png", layer(), 100, 100, false)
        assertEquals(1, r.decoded.size)
        r.reads["a.png"] = ok(100, 100, "k2")
        r.cache.update(folder("a.png" to "k2"))
        assertEquals(2, r.decoded.size)
        assertNotSame(first, r.cache.bitmap("w-1", "a.png"))
        assertEquals(listOf(true, true), r.reports.map { it[3] })
    }

    @Test fun aFailureKeepsTheLastGoodBitmapAndIsNotRetriedForTheSameFile() {
        val r = rig(mapOf("a.png" to ok(100, 100, "k1")))
        r.cache.update(folder("a.png" to "k1"))
        r.cache.want("w-1", 0, "a.png", layer(), 100, 100, false)
        val good = r.cache.bitmap("w-1", "a.png")!!
        // The agent's next write is garbage (too big, not an image).
        r.reads["a.png"] = Read.Bad("k2", "not a PNG, JPEG or WebP")
        r.cache.update(folder("a.png" to "k2"))
        assertSame("no flash of empty", good, r.cache.bitmap("w-1", "a.png"))
        assertEquals(listOf<Any>("w-1", "a.png", "k2", false, true), r.reports.last())
        r.cache.update(folder("a.png" to "k2")); r.cache.want("w-1", 0, "a.png", layer(), 100, 100, false)
        assertEquals("the same bad file isn't tried again", 2, r.reports.size)
        assertSame(good, r.cache.bitmap("w-1", "a.png"))
        // A decode failure of a header-valid file behaves the same.
        val r2 = rig(mapOf("b.png" to ok(100, 100, "k1")), failDecode = setOf("b.png"))
        r2.cache.update(folder("b.png" to "k1"))
        r2.cache.want("w-1", 0, "b.png", layer(), 100, 100, false)
        assertNull("nothing to keep: the surface shows", r2.cache.bitmap("w-1", "b.png"))
        assertEquals(listOf<Any>("w-1", "b.png", "k1", false, false), r2.reports.single())
    }

    @Test fun aFileThatChangedUnderTheReadIsTriedAgainLater() {
        val r = rig(mapOf("a.png" to Read.InFlux))
        r.cache.update(folder("a.png" to "k1"))
        // The read is in flux for good: gives up quietly after a few tries, shows nothing, reports nothing.
        kotlinx.coroutines.runBlocking { r.cache.want("w-1", 0, "a.png", layer(), 100, 100, false) }
        assertNull(r.cache.bitmap("w-1", "a.png"))
        assertTrue(r.reports.isEmpty())
        // The next listing (the file settled) loads it.
        r.reads["a.png"] = ok(100, 100, "k2")
        r.cache.update(folder("a.png" to "k2"))
        assertNotNull(r.cache.bitmap("w-1", "a.png"))
    }

    @Test fun aRemovedFileAndAGoneCardAreForgotten() {
        val r = rig(mapOf("a.png" to ok(100, 100, "k1")))
        r.cache.update(folder("a.png" to "k1"))
        r.cache.want("w-1", 0, "a.png", layer(), 100, 100, false)
        assertNotNull(r.cache.bitmap("w-1", "a.png"))
        r.cache.update(mapOf("w-1" to Folder(emptyMap())))
        assertNull(r.cache.bitmap("w-1", "a.png")); assertFalse(r.cache.has("w-1", "a.png"))
        assertTrue(r.cache.cached("w-1").isEmpty())
    }

    @Test fun fourMaxSizePicturesStayInsideTheFourMiBBudget() {
        val names = listOf("a.png", "b.png", "c.png", "d.png")
        val r = rig(names.associateWith { ok(2048, 2048, "k") }, srcs = { 2048 to 2048 })
        r.cache.update(folder(*names.map { it to "k" }.toTypedArray()))
        // A 1000×1000 px card, four full-card pictures: each would be 1024² × 4 B = 4 MiB at sample 2.
        names.forEachIndexed { i, n -> r.cache.want("w-1", i, n, layer(), 1000, 1000, false) }
        names.forEach { assertNotNull(it, r.cache.bitmap("w-1", it)) }
        val total = r.cache.cached("w-1").values.sum()
        assertTrue("decoded $total B over ${CardPictureFiles.BUDGET_BYTES}", total <= CardPictureFiles.BUDGET_BYTES)
        // All four are shown, but coarser than the draw size: one phone-only warning each.
        val notes = r.cache.budgetNotes()
        assertEquals(listOf(0, 1, 2, 3), notes.map { it.layerIndex })
        assertTrue(notes.toString(), notes.all { it.cardId == "w-1" && !it.dropped })
    }

    @Test fun neverMoreThanEightFilesOrTheBudgetKeptForACardWhoseStateKeepsChanging() {
        val names = (0 until 12).map { "s$it.png" }
        val r = rig(names.associateWith { ok(1000, 1000, "k") }, srcs = { 1000 to 1000 })
        r.cache.update(folder(*names.map { it to "k" }.toTypedArray()))
        // One layer whose template resolves to a new name each time (a value that cycles).
        for (n in names) {
            r.cache.want("w-1", 0, n, layer(), 500, 500, false)
            val kept = r.cache.cached("w-1")
            assertTrue("${kept.size} files kept", kept.size <= CardPictureFiles.MAX_FILES)
            assertTrue("${kept.values.sum()} B kept", kept.values.sum() <= CardPictureFiles.BUDGET_BYTES)
            assertNotNull("the one showing is always there", r.cache.bitmap("w-1", n))
        }
        // Going back to an earlier value shows its kept bitmap at once or decodes it again, never a stale other one.
        r.cache.want("w-1", 0, names.first(), layer(), 500, 500, false)
        assertNotNull(r.cache.bitmap("w-1", names.first()))
    }

    @Test fun aNinthShowingPictureIsDroppedWithABudgetNote() {
        val names = (0 until 9).map { "s$it.png" }
        val r = rig(names.associateWith { ok(100, 100, "k") }, srcs = { 100 to 100 })
        r.cache.update(folder(*names.map { it to "k" }.toTypedArray()))
        names.forEachIndexed { i, n -> r.cache.want("w-1", i, n, layer(), 100, 100, false) }
        // Slots 0–7 stay; the unused highest slot is the first to go.
        (0 until 8).forEach { i -> assertNotNull(names[i], r.cache.bitmap("w-1", names[i])) }
        assertNull("the ninth isn't shown", r.cache.bitmap("w-1", names[8]))
        assertEquals(listOf(CardPictureFiles.BudgetNote("w-1", 8, dropped = true)), r.cache.budgetNotes())
        // Releasing one makes room: the ninth can show, and the warning moves off.
        r.cache.release("w-1", 0)
        r.cache.want("w-1", 8, names[8], layer(), 100, 100, false)
        assertNotNull(r.cache.bitmap("w-1", names[8]))
        assertTrue(r.cache.budgetNotes().toString(), r.cache.budgetNotes().isEmpty())
    }

    // ---- the real decoder

    private fun encode(bmp: Bitmap, f: Bitmap.CompressFormat, q: Int = 90) = ByteArrayOutputStream().also { bmp.compress(f, q, it) }.toByteArray()

    @Test fun realPngJpegAndWebpProbeAndDecodeDownByTheSample() {
        val bmp = Bitmap.createBitmap(64, 32, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF2266AA.toInt()) }
        for ((label, bytes) in listOf("png" to encode(bmp, Bitmap.CompressFormat.PNG), "jpeg" to encode(bmp, Bitmap.CompressFormat.JPEG),
            "webp lossy" to encode(bmp, Bitmap.CompressFormat.WEBP_LOSSY), "webp lossless" to encode(bmp, Bitmap.CompressFormat.WEBP_LOSSLESS))) {
            val p = CardPictureFiles.probe(bytes)
            assertEquals(label, CardPictureFiles.Probe.Ok::class, p::class)
            p as CardPictureFiles.Probe.Ok
            assertEquals("$label width", 64, p.width); assertEquals("$label height", 32, p.height)
            val half = decodeSampled(bytes, 2)!!
            assertEquals("$label decoded at 1/2", 32, half.width); assertEquals(16, half.height)
            assertEquals(64, decodeSampled(bytes, 1)!!.width)
        }
        assertNull("garbage doesn't decode", decodeSampled(ByteArray(40), 1))
        assertNull(decodeSampled(TestImages.SVG, 1))
    }
}

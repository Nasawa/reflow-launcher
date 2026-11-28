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
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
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
    // Under a trim mutant that evicts a showing picture, load/reload can spin. Fail in seconds, not minutes.
    @get:Rule val timeout: Timeout = Timeout.seconds(20)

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
        var loads = 0
        r.cache = CardPictureCache(
            CoroutineScope(Dispatchers.Unconfined),
            read = { _, name ->
                // A trim that evicts a showing picture will reload it forever; fail here instead of hanging the suite.
                check(++loads <= 128) { "picture cache kept reading ($loads times). trim must not evict a showing picture and reload it." }
                current = name; r.reads[name] ?: Read.Gone
            },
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

    @Test fun nineSmallShowingPicturesAreNotDroppedForTheEightFileCap() {
        // A showing picture is never dropped for the 8-file cap (at most 4 layers in a real card). The cache may
        // hold more than 8 if they are all showing and fit in 4 MiB; there is no user-facing "8-file" warning.
        val names = (0 until 9).map { "s$it.png" }
        val r = rig(names.associateWith { ok(100, 100, "k") }, srcs = { 100 to 100 })
        r.cache.update(folder(*names.map { it to "k" }.toTypedArray()))
        names.forEachIndexed { i, n -> r.cache.want("w-1", i, n, layer(), 100, 100, false) }
        names.forEach { assertNotNull(it, r.cache.bitmap("w-1", it)) }
        assertTrue(r.cache.budgetNotes().toString(), r.cache.budgetNotes().isEmpty())
    }

    @Test fun trimEvictsTheLeastRecentlyUsedPictureThatIsNotShowing() {
        val names = (0 until 9).map { "s$it.png" }
        val r = rig(names.associateWith { ok(100, 100, "k") }, srcs = { 100 to 100 })
        r.cache.update(folder(*names.map { it to "k" }.toTypedArray()))
        // One slot, cycling names: only the last is showing; the 8-file cap silently evicts the LRU non-showing one.
        names.forEach { n -> r.cache.want("w-1", 0, n, layer(), 100, 100, false) }
        assertEquals(CardPictureFiles.MAX_FILES, r.cache.cached("w-1").size)
        assertNull("LRU non-showing is evicted", r.cache.bitmap("w-1", names[0]))
        (1..8).forEach { i -> assertNotNull(names[i], r.cache.bitmap("w-1", names[i])) }
        assertTrue("silent: no budget warning for an 8-file eviction", r.cache.budgetNotes().isEmpty())
    }

    @Test fun trimDoesNotEvictAShowingPictureEvenWhenItIsTheLeastRecentlyUsed() {
        val names = (0 until 9).map { "s$it.png" }
        val r = rig(names.associateWith { ok(100, 100, "k") }, srcs = { 100 to 100 })
        r.cache.update(folder(*names.map { it to "k" }.toTypedArray()))
        // s0 shows in slot 0 and loads first. A later write makes it undecodable, so its last good bitmap is kept and
        // showing, but nothing touches it again: it is now the least recently used file in the cache.
        r.cache.want("w-1", 0, names[0], layer(), 100, 100, false)
        r.reads[names[0]] = Read.Bad("k2", "not a PNG, JPEG or WebP")
        r.cache.update(folder(*names.map { it to if (it == names[0]) "k2" else "k" }.toTypedArray()))
        assertNotNull("s0's last good picture is still there", r.cache.bitmap("w-1", names[0]))
        // Slot 1 cycles through s1..s8: nine files in all, so the 8-file trim must take a file that is not showing.
        (1..8).forEach { r.cache.want("w-1", 1, names[it], layer(), 100, 100, false) }
        assertEquals(CardPictureFiles.MAX_FILES, r.cache.cached("w-1").size)
        assertNotNull("showing s0 (the least recently used) stays", r.cache.bitmap("w-1", names[0]))
        assertNotNull("showing s8 stays", r.cache.bitmap("w-1", names[8]))
        assertNull("the oldest file that is not showing is the one evicted", r.cache.bitmap("w-1", names[1]))
        assertTrue(r.cache.budgetNotes().isEmpty())
    }

    @Test fun aShowingPictureThatWillNotFitTheFourMiBBudgetIsDropped() {
        // Probe dimensions far above a real file (the cap is 2048 px) so even sample 1024 is still over 4 MiB.
        // The fake decoder returns a tiny bitmap so this doesn't try to allocate a 2e6-px image.
        val names = listOf("a.png", "b.png")
        val r = rig(names.associateWith { ok(2_000_000, 2_000_000, "k") }, srcs = { 8 to 8 })
        r.cache.update(folder(*names.map { it to "k" }.toTypedArray()))
        names.forEachIndexed { i, n -> r.cache.want("w-1", i, n, layer(), 1000, 1000, false) }
        // Re-state both wants now that sizes are known, so the plan can drop them together.
        names.forEachIndexed { i, n -> r.cache.want("w-1", i, n, layer(), 1000, 1000, false) }
        val notes = r.cache.budgetNotes()
        assertTrue(notes.toString(), notes.any { it.dropped })
        notes.filter { it.dropped }.forEach { assertNull(names[it.layerIndex], r.cache.bitmap("w-1", names[it.layerIndex])) }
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

    @Test fun aTruncatedPngJpegOrWebpKeepsTheLastGoodBitmap() {
        val srcBmp = Bitmap.createBitmap(64, 32, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF2266AA.toInt()) }
        val cases = listOf(
            "png" to encode(srcBmp, Bitmap.CompressFormat.PNG),
            "jpeg" to encode(srcBmp, Bitmap.CompressFormat.JPEG),
            "webp" to encode(srcBmp, Bitmap.CompressFormat.WEBP_LOSSY),
        )
        for ((label, full) in cases) {
            assertTrue(label, CardPictureFiles.complete(full))
            assertTrue(label, CardPictureFiles.probe(full) is CardPictureFiles.Probe.Ok)
            assertNotNull(label, decodeSampled(full, 1))
            // Leave the header intact: drop a tail large enough to lose IEND / EOI / the RIFF size, keep the first 32+.
            val keep = (full.size * 3 / 4).coerceIn(32, full.size - 12)
            val trunc = full.copyOf(keep)
            assertTrue("$label was cut", trunc.size < full.size)
            assertFalse("$label truncated is complete", CardPictureFiles.complete(trunc))
            assertTrue("$label truncated probe", CardPictureFiles.probe(trunc) is CardPictureFiles.Probe.Bad)
            assertNull("$label truncated decode", decodeSampled(trunc, 1))

            val probe = CardPictureFiles.probe(full) as CardPictureFiles.Probe.Ok
            val r = Rig(mutableMapOf("pic.webp" to Read.Ok(full, "k1", probe)))
            r.cache = CardPictureCache(
                CoroutineScope(Dispatchers.Unconfined),
                read = { _, name -> r.reads[name] ?: Read.Gone },
                report = { id, name, key, okk, had -> r.reports += listOf(id, name, key, okk, had) },
                io = Dispatchers.Unconfined, retryMs = 0, decode = ::decodeSampled,
            )
            r.cache.update(folder("pic.webp" to "k1"))
            r.cache.want("w-1", 0, "pic.webp", layer(), 64, 32, false)
            val good = r.cache.bitmap("w-1", "pic.webp")
            assertNotNull(label, good)
            // The folder would now return Bad; also pass the truncated bytes as Ok so the decode path itself refuses.
            r.reads["pic.webp"] = Read.Ok(trunc, "k2", probe)
            r.cache.update(folder("pic.webp" to "k2"))
            assertSame("$label last good kept", good, r.cache.bitmap("w-1", "pic.webp"))
            assertEquals(listOf<Any>("w-1", "pic.webp", "k2", false, true), r.reports.last())
        }
    }

    @Test fun aFailedDecodeWithNoLastGoodIsUnshowableSoPickCanTakeDefault() {
        val r = rig(mapOf("src.png" to ok(100, 100, "k1"), "default.png" to ok(100, 100, "k1")), failDecode = setOf("src.png"))
        r.cache.update(folder("src.png" to "k1", "default.png" to "k1"))
        r.cache.want("w-1", 0, "src.png", layer(), 100, 100, false)
        assertNull(r.cache.bitmap("w-1", "src.png"))
        assertFalse("a first-time failure is treated like a missing file", r.cache.has("w-1", "src.png"))
        assertTrue(r.cache.listed("w-1", "src.png"))
        assertTrue(r.cache.has("w-1", "default.png"))
        r.cache.want("w-1", 0, "default.png", layer(), 100, 100, false)
        assertNotNull(r.cache.bitmap("w-1", "default.png"))
    }

    @Test fun aFailedRewriteOfAShowingPictureStaysShowable() {
        val r = rig(mapOf("src.png" to ok(100, 100, "k1")))
        r.cache.update(folder("src.png" to "k1"))
        r.cache.want("w-1", 0, "src.png", layer(), 100, 100, false)
        val good = r.cache.bitmap("w-1", "src.png")!!
        r.reads["src.png"] = Read.Bad("k2", "not a PNG, JPEG or WebP")
        r.cache.update(folder("src.png" to "k2"))
        assertSame(good, r.cache.bitmap("w-1", "src.png"))
        assertTrue("last-good is still showing, so pick must not fall back to default", r.cache.has("w-1", "src.png"))
    }

    @Test fun aNullDecodeKeepsTheLastGoodBitmap() {
        var fail = false
        val r = Rig(mutableMapOf("a.png" to ok(100, 100, "k1")))
        r.cache = CardPictureCache(
            CoroutineScope(Dispatchers.Unconfined),
            read = { _, name -> r.reads[name] ?: Read.Gone },
            report = { id, name, key, okk, had -> r.reports += listOf(id, name, key, okk, had) },
            io = Dispatchers.Unconfined, retryMs = 0,
            decode = { _, sample -> if (fail) null else ImageBitmap(maxOf(1, 100 / sample), maxOf(1, 100 / sample)) },
        )
        r.cache.update(folder("a.png" to "k1"))
        r.cache.want("w-1", 0, "a.png", layer(), 100, 100, false)
        val good = r.cache.bitmap("w-1", "a.png")!!
        fail = true
        r.reads["a.png"] = ok(100, 100, "k2")
        r.cache.update(folder("a.png" to "k2"))
        assertSame("decode null keeps last good", good, r.cache.bitmap("w-1", "a.png"))
        assertEquals(listOf<Any>("w-1", "a.png", "k2", false, true), r.reports.last())
    }
}

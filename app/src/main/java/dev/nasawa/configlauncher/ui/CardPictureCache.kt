package dev.nasawa.configlauncher.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import dev.nasawa.configlauncher.card.CardLayers
import dev.nasawa.configlauncher.card.CardSpec
import dev.nasawa.configlauncher.widgetdata.CardPictureFiles
import dev.nasawa.configlauncher.widgetdata.CardPictureFolders
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * #363 RW-3 (reflow-widgets.md §4.4, §4.6): the phone's pictures for live cards.
 *
 * - Decodes only a picture that a layer is showing ([want]), down to the size it will be drawn at (a power-of-two
 *   sample of a file at most 2048 px and 1 MiB), off the main thread ([io]).
 * - Keeps at most [CardPictureFiles.MAX_FILES] decoded files per card and at most [CardPictureFiles.BUDGET_BYTES] of
 *   decoded pixels for all of them; the pictures showing are sized to fit, or dropped when even a coarser decode
 *   would not, and the least recently used others are evicted. A showing picture that is dropped or decoded coarser
 *   than the size it is drawn at is reported ([onBudget]) so the engine can write the phone-only warning.
 * - A file that changes is read again and swapped in when it decodes; a failure keeps the last good bitmap (the card
 *   doesn't flash empty). With none to keep, a fixed `src` is skipped (`warn_image_bad`); a template `src` is treated
 *   like a missing file (`default` or skip, and `warn_image_src`).
 * - Never writes anywhere. [read] is the engine's checked read; [report] tells the engine a decode finished.
 */
@Stable
class CardPictureCache(
    private val scope: CoroutineScope,
    private val read: (cardId: String, name: String) -> CardPictureFolders.Read,
    private val report: suspend (cardId: String, name: String, key: String, ok: Boolean, hadLastGood: Boolean) -> Unit,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val retryMs: Long = 700L,
    /** Decodes [bytes] at 1/[sample] size, or null when they can't be decoded. */
    private val decode: (ByteArray, Int) -> ImageBitmap? = ::decodeSampled,
    /** The showing pictures the 4 MiB decoded-pixel budget just dropped or coarsened, for status.json. */
    private val onBudget: suspend (List<CardPictureFiles.BudgetNote>) -> Unit = {},
) : CardPictures {
    private data class Key(val card: String, val name: String)
    private data class Want(val name: String, val layer: CardSpec.Layer.Picture, val w: Int, val h: Int, val rtl: Boolean)
    private class Loaded(val key: String, val sample: Int, val srcW: Int, val srcH: Int, val bytes: Long)

    /** The listing the engine last published; read in composition so a changed folder redraws. */
    private var folders by mutableStateOf<Map<String, CardPictureFolders.Folder>>(emptyMap())
    private val bitmaps = mutableStateMapOf<Key, ImageBitmap>()

    // Guarded by `this`.
    private val wants = HashMap<Pair<String, Int>, Want>()
    private val loaded = HashMap<Key, Loaded>()
    private val dims = HashMap<Key, Pair<Int, Int>>()
    private val failed = HashMap<Key, String>()
    private val busy = HashSet<Key>()
    private val used = HashMap<Key, Long>()
    private var tick = 0L
    /** Bumped when a file becomes unshowable, so composition re-runs [has] and [CardLayers.pick] can take `default`. */
    private var unshowable by mutableStateOf(0)

    /** The decoded files kept for [card] and their sizes in bytes (tests check the 8-file and 4 MiB caps). */
    internal fun cached(card: String): Map<String, Long> = synchronized(this) { loaded.filter { it.key.card == card }.mapKeys { it.key.name }.mapValues { it.value.bytes } }

    override fun has(cardId: String, name: String): Boolean {
        val info = folders[cardId]?.files?.get(name) ?: return false
        val k = Key(cardId, name)
        if (bitmaps[k] != null) return true // last-good is still on screen; a rewrite stays this file (`warn_image_kept`)
        // Read [unshowable] so composition re-runs [has] after a first-time decode failure and pick can take default.
        return synchronized(this) { failed[k] != info.key } && unshowable >= 0
    }
    override fun listed(cardId: String, name: String) = folders[cardId]?.files?.containsKey(name) == true
    override fun bitmap(cardId: String, name: String): ImageBitmap? = bitmaps[Key(cardId, name)]

    /** The engine's newest listing: drop what's gone, and load again whatever changed under a layer that is showing it. */
    fun update(next: Map<String, CardPictureFolders.Folder>) {
        folders = next
        val todo: List<Key>
        synchronized(this) {
            for (k in bitmaps.keys.toList()) if (next[k.card]?.files?.containsKey(k.name) != true) drop(k)
            failed.keys.retainAll { next[it.card]?.files?.containsKey(it.name) == true }
            todo = wants.entries.map { Key(it.key.first, it.value.name) }.distinct()
            evictDropped()
        }
        todo.forEach(::maybeLoad)
        publishBudget()
    }

    override fun want(cardId: String, slot: Int, name: String, layer: CardSpec.Layer.Picture, cardWidthPx: Int, cardHeightPx: Int, rtl: Boolean) {
        if (cardWidthPx <= 0 || cardHeightPx <= 0) return
        synchronized(this) {
            wants[cardId to slot] = Want(name, layer, cardWidthPx, cardHeightPx, rtl)
            evictDropped()
        }
        maybeLoad(Key(cardId, name))
        publishBudget()
    }

    override fun release(cardId: String, slot: Int) {
        synchronized(this) { wants.remove(cardId to slot); evictDropped() }
        publishBudget()
    }

    /** Drop the decoded bitmap. Keep [dims] when a showing picture is over the 4 MiB budget, so the next plan still knows its size. */
    private fun drop(k: Key, forgetSize: Boolean = true) {
        bitmaps.remove(k); loaded.remove(k); used.remove(k)
        if (forgetSize) dims.remove(k)
    }

    /**
     * The sample each of [card]'s showing pictures is decoded at, and which ones the 4 MiB decoded-pixel budget
     * dropped. First the size its layer draws it at; then, while all of them together would pass the card's 4 MiB,
     * the largest is halved again; then, if they still would not fit even at the coarsest sample, showing pictures
     * are dropped (least recently used first). The 8-file cap is a silent eviction of pictures that are not showing
     * ([trim]), never of a showing picture. A picture not read yet (its size is unknown) holds a reserve and is not
     * coarsened or dropped for the byte budget until it is known.
     */
    private data class Plan(val sample: Map<Key, Int>, val ideal: Map<Key, Int>, val dropped: Set<Key>)

    private fun plan(card: String): Plan {
        val slots = wants.filter { it.key.first == card }
        val mine = slots.values.groupBy { it.name }.mapKeys { Key(card, it.key) }.mapValues { it.value.first() }
        val dropped = mutableSetOf<Key>()
        var keep = mine.keys.toSet()
        fun lru(): Key? = keep.minWithOrNull(compareBy<Key> { used[it] ?: 0L }.thenByDescending { k ->
            slots.filter { it.value.name == k.name }.maxOfOrNull { it.key.second } ?: 0
        })
        val known = keep.filter { dims.containsKey(it) }
        val unknown = keep.size - known.size
        val s = HashMap<Key, Int>()
        val ideal = HashMap<Key, Int>()
        val dim = HashMap<Key, Pair<Int, Int>>()
        for (k in known) {
            val w = mine.getValue(k)
            val (sw, sh) = dims.getValue(k)
            val place = CardLayers.place(w.layer, w.w.toDouble(), w.h.toDouble(), sw.toDouble(), sh.toDouble(), w.rtl).draw
            var n = 1
            while (n < 64 && sw / (n * 2) >= place.width && sh / (n * 2) >= place.height) n *= 2
            s[k] = n; ideal[k] = n; dim[k] = sw to sh
        }
        val room = (CardPictureFiles.BUDGET_BYTES - unknown * RESERVE).coerceAtLeast(MIN_ROOM)
        fun total() = s.keys.filter { it in keep }.sumOf { bytes(dim.getValue(it).first, dim.getValue(it).second, s.getValue(it)) }
        while (total() > room) {
            val big = s.keys.filter { it in keep && s.getValue(it) < 1024 }.maxByOrNull { bytes(dim.getValue(it).first, dim.getValue(it).second, s.getValue(it)) } ?: break
            s[big] = s.getValue(big) * 2
        }
        if (unknown == 0) {
            while (keep.isNotEmpty() && total() > CardPictureFiles.BUDGET_BYTES) {
                val v = lru() ?: break
                keep -= v; dropped += v; s.remove(v)
            }
        }
        return Plan(s.filterKeys { it in keep }, ideal, dropped)
    }

    private fun sampleFor(k: Key): Int = plan(k.card).sample[k] ?: 1

    private fun evictDropped() {
        wants.keys.map { it.first }.toSet().flatMap { plan(it).dropped }.forEach { drop(it, forgetSize = false) }
    }

    /** The 4 MiB decoded-pixel warnings for the pictures layers are showing right now (tests read this). */
    internal fun budgetNotes(): List<CardPictureFiles.BudgetNote> = synchronized(this) {
        wants.keys.map { it.first }.toSet().flatMap { card ->
            val p = plan(card)
            wants.filter { it.key.first == card }.mapNotNull { (slot, w) ->
                val k = Key(card, w.name)
                when {
                    k in p.dropped -> CardPictureFiles.BudgetNote(card, slot.second, dropped = true)
                    (p.sample[k] ?: 1) > (p.ideal[k] ?: 1) -> CardPictureFiles.BudgetNote(card, slot.second, dropped = false)
                    else -> null
                }
            }
        }.sortedWith(compareBy({ it.cardId }, { it.layerIndex }, { it.dropped }))
    }

    private fun publishBudget() {
        val notes = budgetNotes()
        scope.launch { onBudget(notes) }
    }

    private fun bytes(w: Int, h: Int, s: Int) = ((w + s - 1) / s).toLong() * ((h + s - 1) / s) * 4

    private fun maybeLoad(k: Key) {
        val info = folders[k.card]?.files?.get(k.name) ?: return
        synchronized(this) {
            if (k in plan(k.card).dropped) { drop(k, forgetSize = false); return }
            if (k in busy || failed[k] == info.key) return
            val have = loaded[k]
            // Up to date, unless the plan for the card now wants this one at another sample than the one decoded.
            if (have != null && have.key == info.key && sampleFor(k) == have.sample) { used[k] = ++tick; return }
            busy += k
        }
        scope.launch(io) { load(k) }
    }

    private suspend fun load(k: Key) {
        var done = false
        try {
            var attempt = 0
            while (true) {
                when (val r = read(k.card, k.name)) {
                    is CardPictureFolders.Read.Ok -> {
                        val sample = synchronized(this) {
                            dims[k] = r.probe.width to r.probe.height
                            if (k in plan(k.card).dropped) null else sampleFor(k)
                        } ?: return
                        val bmp = decode(r.bytes, sample)
                        if (bmp == null) { failure(k, r.key); return }
                        synchronized(this) {
                            bitmaps[k] = bmp
                            loaded[k] = Loaded(r.key, sample, r.probe.width, r.probe.height, bmp.width.toLong() * bmp.height * 4)
                            failed.remove(k); used[k] = ++tick
                            trim(k.card, k)
                        }
                        report(k.card, k.name, r.key, true, true)
                        done = true
                        publishBudget()
                        return
                    }
                    is CardPictureFolders.Read.Bad -> { failure(k, r.key); return }
                    CardPictureFolders.Read.Gone -> return
                    // Changed under the read (or the folder blinked): look again shortly, a few times.
                    CardPictureFolders.Read.InFlux -> { if (++attempt > RETRIES) return; delay(retryMs) }
                }
            }
        } finally {
            synchronized(this) { busy -= k }
            // A newer file or another size may have been asked for while this ran, and this picture's size may have
            // made the card's other pictures need a coarser sample to stay inside the budget.
            if (done) {
                maybeLoad(k)
                val others = synchronized(this) { wants.entries.filter { it.key.first == k.card && it.value.name != k.name }.map { Key(k.card, it.value.name) }.distinct() }
                others.forEach(::maybeLoad)
            }
        }
    }

    private suspend fun failure(k: Key, key: String) {
        val had = synchronized(this) { failed[k] = key; k in bitmaps }
        if (!had) unshowable++
        report(k.card, k.name, key, false, had)
    }

    /** At most 8 files and the budget's bytes for [card]: drop the least recently used ones no layer is showing. */
    private fun trim(card: String, keep: Key) {
        val active = wants.filter { it.key.first == card }.values.map { it.name }.toSet()
        fun mine() = loaded.filter { it.key.card == card }
        while (mine().size > CardPictureFiles.MAX_FILES || mine().values.sumOf { it.bytes } > CardPictureFiles.BUDGET_BYTES) {
            val victim = mine().keys.filter { it != keep && it.name !in active }.minByOrNull { used[it] ?: 0L } ?: return
            drop(victim)
        }
    }

    private companion object {
        const val RESERVE = 512L * 1024
        const val MIN_ROOM = 16L * 1024
        const val RETRIES = 3
    }
}

/**
 * Decodes [bytes] at 1/[sample] size, ARGB_8888 (a sticker keeps its alpha). Null when the file is truncated or
 * won't decode, so a last-good bitmap is kept (§4.6).
 *
 * Production uses [ImageDecoder] (minSdk 29), which throws on an incomplete source; [BitmapFactory.decodeByteArray]
 * would return a partial bitmap instead. A truncated file is also refused up front by [CardPictureFiles.complete]
 * (PNG `IEND`, JPEG `EOI`, WebP RIFF size). Under Robolectric, `ImageDecoder` is often unimplemented, so a complete
 * file then falls back to `BitmapFactory`; the completeness check is what stops a truncated file from becoming a
 * partial bitmap in those tests.
 */
internal fun decodeSampled(bytes: ByteArray, sample: Int): ImageBitmap? {
    if (!CardPictureFiles.complete(bytes)) return null
    val step = sample.coerceAtLeast(1)
    return try {
        val src = ImageDecoder.createSource(java.nio.ByteBuffer.wrap(bytes))
        ImageDecoder.decodeBitmap(src) { decoder, _, _ ->
            decoder.setTargetSampleSize(step)
            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE)
        }.asImageBitmap()
    } catch (_: Throwable) {
        try {
            val o = BitmapFactory.Options().apply { inSampleSize = step; inPreferredConfig = Bitmap.Config.ARGB_8888 }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)?.asImageBitmap()
        } catch (_: Throwable) { null }
    }
}

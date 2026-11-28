package dev.nasawa.configlauncher.widgetdata

import dev.nasawa.configlauncher.card.CardLayers
import dev.nasawa.configlauncher.config.Bindings
import dev.nasawa.configlauncher.config.Card
import dev.nasawa.configlauncher.store.ConfigSource
import dev.nasawa.configlauncher.store.Stamp
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * #363 RW-3 (reflow-widgets.md §4.4, §4.6): what each allowed card's pictures folder holds, and the checks a picture
 * file must pass before the phone decodes it. The engine polls it with the data files; the card renderer reads
 * pictures through [read]. Loading never writes: nothing here touches the config folder except to list and read.
 *
 * - [poll] lists `widgets-data/<id>/` for each card (names only; `.`-prefixed, `.tmp` and `.part` names and names that
 *   fail the §4.4 file-name check are not in the listing), and checks the picture each layer would show now (1 MiB,
 *   2048 px, PNG/JPEG/WebP by its header) when that file is new or changed.
 * - [read] returns the bytes of one listed file after the same checks, read twice-stamped so a file that changes
 *   under the read is [Read.InFlux] (retry next poll), not a corrupt picture.
 * - A file that can't be shown keeps the last good bitmap when there is one; the card's `warn_image_bad` line is
 *   only for a layer with nothing to keep ([warnings]).
 *
 * [poll] is called under the engine's mutex; [read], [decoded] and [folders] are safe from other threads.
 */
class CardPictureFolders {
    /** One listed file. [key] changes whenever the file does (its document, time and size). */
    data class Info(val size: Long, val key: String)
    data class Folder(val files: Map<String, Info>)

    /** A card to list: its id, its path in launcher.json (`elements[N]`) and its element. */
    data class Target(val id: String, val path: String, val element: JsonObject)

    sealed interface Read {
        class Ok(val bytes: ByteArray, val key: String, val probe: CardPictureFiles.Probe.Ok) : Read
        /** Too big, not a PNG, JPEG or WebP, animated, or over 2048 px: the layer is skipped ([Folder] still lists it). */
        data class Bad(val key: String, val reason: String) : Read
        /** Not in the listing any more (or never was). */
        data object Gone : Read
        /** Changed while it was being read, or the folder couldn't be read just now: try again at the next poll. */
        data object InFlux : Read
    }

    @Volatile private var listed: Map<String, Folder> = emptyMap()
    /** Name → the key it was found bad at. A file replaced by another key is no longer bad until checked again. */
    private val bad = ConcurrentHashMap<Pair<String, String>, String>()
    /** Files that once decoded in this run: the phone has a last-good bitmap, so a later bad write isn't warned about. */
    private val everGood = ConcurrentHashMap.newKeySet<Pair<String, String>>()
    private val checked = HashMap<Pair<String, String>, String>()

    fun folders(): Map<String, Folder> = listed

    private fun keyOf(s: Stamp) = "${s.docId}|${s.lastModified}|${s.size}"

    /**
     * List each of [targets] and check the pictures they'd show now. [env] gives a card's bindings (its data snapshot) so
     * a template `src` resolves the way the renderer will. Returns true when a listing or a bad-file result changed.
     */
    fun poll(src: ConfigSource, targets: List<Target>, env: (String) -> Bindings.Env): Boolean {
        val before = listed to HashMap(bad)
        val ids = targets.map { it.id }.toSet()
        val next = LinkedHashMap<String, Folder>()
        for (t in targets) {
            val dir = CardPictureFiles.dir(t.id)
            if (dir == null) { next[t.id] = Folder(emptyMap()); continue }
            val files = try {
                src.listSidecar(dir).filter { CardPictureFiles.legal(it.name) }.associate { it.name to Info(it.stamp.size, keyOf(it.stamp)) }
            } catch (_: Exception) { listed[t.id]?.files ?: emptyMap() } // keep what we had when a listing fails
            next[t.id] = Folder(files)
        }
        listed = next
        bad.keys.retainAll { (id, name) -> next[id]?.files?.containsKey(name) == true }
        everGood.retainAll { (id, _) -> id in ids }
        checked.keys.retainAll { (id, name) -> next[id]?.files?.containsKey(name) == true }
        for (t in targets) {
            val files = next[t.id]?.files ?: continue
            for (name in shown(t, env(t.id), files.keys)) {
                val info = files[name] ?: continue
                val k = t.id to name
                if (checked[k] == info.key) continue
                checked[k] = info.key
                when (val r = read(src, t.id, name)) {
                    is Read.Ok -> bad.remove(k)
                    is Read.Bad -> markBad(t.id, name, r.key)
                    Read.Gone -> {}
                    Read.InFlux -> checked.remove(k) // look again next poll
                }
            }
        }
        return listed != before.first || bad != before.second
    }

    /** The name each picture layer of [t] would draw now (the renderer's rule, [CardLayers.pick]). */
    private fun shown(t: Target, env: Bindings.Env, files: Set<String>): Set<String> =
        CardPictureFiles.layers(t.element).mapNotNull { CardLayers.pick(it.src, it.default, env) { n -> n in files } }.toSet()

    /** Read and check one listed file. Never throws. */
    fun read(src: ConfigSource, id: String, name: String): Read {
        val info = listed[id]?.files?.get(name) ?: return Read.Gone
        if (info.size > CardPictureFiles.MAX_BYTES) return Read.Bad(info.key, "larger than 1 MiB")
        val dir = CardPictureFiles.dir(id) ?: return Read.Gone
        return try {
            val before = src.sidecarStamp(dir, name) ?: return Read.Gone
            val bytes = src.readSidecar(dir, name, CardPictureFiles.MAX_BYTES) ?: return Read.Gone
            val after = src.sidecarStamp(dir, name)
            if (after != before || (before.size > 0 && bytes.size.toLong() != before.size)) return Read.InFlux
            val key = keyOf(before)
            when (val p = CardPictureFiles.probe(bytes)) {
                is CardPictureFiles.Probe.Ok -> Read.Ok(bytes, key, p)
                is CardPictureFiles.Probe.Bad -> Read.Bad(key, p.reason)
            }
        } catch (e: UnsupportedOperationException) { Read.Gone
        } catch (e: IOException) { if (e.message?.contains("larger than") == true) Read.Bad(info.key, "larger than 1 MiB") else Read.InFlux
        } catch (_: Exception) { Read.InFlux }
    }

    private fun markBad(id: String, name: String, key: String) {
        if ((id to name) !in everGood) bad[id to name] = key
    }

    /**
     * The phone's decode of [name] at [key] finished: [ok], or it failed. A failure with a last-good bitmap in hand is
     * not recorded (the card keeps showing it); [hadLastGood] says whether it had one.
     */
    fun decoded(id: String, name: String, key: String, ok: Boolean, hadLastGood: Boolean) {
        val k = id to name
        if (ok) { everGood += k; bad.remove(k) }
        else if (!hadLastGood && k !in everGood) bad[k] = key
    }

    /** True while [id]/[name] is recorded bad at its current listing key. */
    fun isBad(id: String, name: String): Boolean {
        val info = listed[id]?.files?.get(name) ?: return false
        return bad[id to name] == info.key
    }

    /**
     * The load warnings that need the folder: a fixed `src` or a `default` not in it, and `warn_image_bad` for a layer
     * whose picture can't be shown and has no last-good bitmap. Cards not listed yet say nothing.
     */
    fun warnings(targets: List<Target>, env: (String) -> Bindings.Env): List<String> {
        val out = mutableListOf<String>()
        for (t in targets) {
            val files = listed[t.id]?.files ?: continue
            val arr = t.element["layers"] as? JsonArray ?: continue
            arr.take(Card.MAX_LAYERS).forEachIndexed { i, e ->
                val layer = e as? JsonObject ?: return@forEachIndexed
                if ((layer["kind"] as? kotlinx.serialization.json.JsonPrimitive)?.content != "picture") return@forEachIndexed
                val lp = "${t.path}.layers[$i]"
                out += Card.fileWarnings(layer, lp, files.keys)
            }
            val e = env(t.id)
            for (l in CardPictureFiles.layers(t.element)) {
                val name = CardLayers.pick(l.src, l.default, e) { it in files } ?: continue
                if (isBad(t.id, name)) out += Card.imageBadWarning("${t.path}.layers[${l.index}]", name)
            }
        }
        return out
    }
}

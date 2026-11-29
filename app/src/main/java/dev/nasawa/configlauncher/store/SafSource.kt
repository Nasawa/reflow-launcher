package dev.nasawa.configlauncher.store

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import dev.nasawa.configlauncher.config.ConfigCodec
import java.io.IOException

/**
 * launcher.json inside a user-picked SAF tree (persisted READ|WRITE grant, no storage permission).
 * SAF has no atomic replace, so writes follow AQ-4 ([SafWrites]): write a new sidecar temp
 * `.configlauncher/.launcher.json.<8hex>.tmp` (or `.launcher.json.<8hex>.tmp` in the root while `.configlauncher` is
 * unusable, #251), verify, replace launcher.json (#339: one "rw" open that re-checks, truncates and writes, else "wt" plus an explicit truncate; [SafIo]), verify, restore from temp on failure, delete the temp.
 * AGENTS.md goes the same way. Every temp is journaled; a leftover one is restored or kept by the start sweep if it's
 * the only valid copy (#251, #263, #274), and a fixed-name `.configlauncher/<name>.tmp` from a pre-#274 build is
 * settled by the same sweep.
 */
class SafSource(private val resolver: ContentResolver, val treeUri: Uri, private val journal: TempJournal = TempJournal.NONE) : ConfigSource {
    private val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
    override val displayName = "Folder: " + rootDocId.substringAfterLast(':').ifEmpty { rootDocId }
    override val location = FolderPath.launcherJson(treeUri.authority, rootDocId, treeUri.toString())

    private fun children(parentDocId: String): Map<String, DocChild> {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val cols = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
            Document.COLUMN_LAST_MODIFIED, Document.COLUMN_SIZE)
        val out = mutableMapOf<String, DocChild>()
        if (resolver.persistedUriPermissions.none { it.uri == treeUri && it.isReadPermission }) throw AccessLostException("folder permission was revoked")
        try { resolver.query(uri, cols, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                out[c.getString(1)] = DocChild(c.getString(0), c.getString(2) ?: "", if (c.isNull(3)) 0 else c.getLong(3), if (c.isNull(4)) 0 else c.getLong(4))
            }
        } ?: throw AccessLostException("folder is not accessible")
        } catch (e: SecurityException) { throw AccessLostException("folder permission was revoked") }
        catch (e: java.io.FileNotFoundException) { throw AccessLostException("folder no longer exists") }
        catch (e: IllegalArgumentException) { throw AccessLostException("folder no longer exists") }
        return out
    }

    private fun docUri(docId: String) = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)

    /** URI that a ContentObserver can watch as a hint (providers may never notify; polling is the real mechanism). */
    val childrenUri: Uri get() = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, rootDocId)

    override fun stamp(): Stamp? = children(rootDocId)[FILE]?.let { Stamp(it.docId, it.modified, it.size) }

    override fun read(maxBytes: Int): ByteArray? {
        val child = children(rootDocId)[FILE] ?: return null
        if (child.size > maxBytes) throw IOException("launcher.json is larger than ${maxBytes / 1024} KiB")
        return resolver.openInputStream(docUri(child.docId))?.use { it.readCapped(maxBytes) }
    }

    private fun readUri(uri: Uri) = resolver.openInputStream(uri)?.use { it.readCapped(ConfigCodec.MAX_BYTES) }

    // #339: "wt", then an explicit truncate where the provider gave a real file ([SafIo.write]).
    private fun writeUri(uri: Uri, bytes: ByteArray) = SafIo.write(resolver, uri, bytes)

    private val docs = object : DocTree {
        override fun list(parentDocId: String) = children(parentDocId)
        override fun create(parentDocId: String, mime: String, name: String) =
            DocumentsContract.createDocument(resolver, docUri(parentDocId), mime, name)?.let { DocumentsContract.getDocumentId(it) }
        override fun displayName(docId: String): String? =
            resolver.query(docUri(docId), arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        override fun delete(docId: String) = DocumentsContract.deleteDocument(resolver, docUri(docId))
        override fun read(docId: String) = readUri(docUri(docId))
        override fun write(docId: String, bytes: ByteArray) = writeUri(docUri(docId), bytes)
        override fun replace(docId: String, bytes: ByteArray, check: (ByteArray) -> Unit) =
            SafIo.replace(resolver, docUri(docId), bytes, ConfigCodec.MAX_BYTES, check)
        // #251 (Grace): a document that's gone can come back as "not a descendant" (SecurityException) while the
        // tree grant is still held; that's not-found, so the sweep drops its journal entry. No grant: access lost.
        override fun info(docId: String): DocInfo? = try {
            if (resolver.persistedUriPermissions.none { it.uri == treeUri && it.isReadPermission }) throw AccessLostException("folder permission was revoked")
            resolver.query(docUri(docId), arrayOf(Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) DocInfo(c.getString(0) ?: "", if (c.isNull(1)) 0 else c.getLong(1)) else null
            }
        } catch (_: java.io.FileNotFoundException) { null } catch (_: IllegalArgumentException) { null } catch (_: SecurityException) { null }
        override fun childCount(docId: String): Int =
            resolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId), arrayOf(Document.COLUMN_DOCUMENT_ID), null, null, null)
                ?.use { it.count } ?: throw IOException("can't list $docId")
    }
    private val dirs = SafDirs(docs, treeUri.toString())
    private val writes = SafWrites(docs, dirs, treeUri.toString(), journal)

    /** #251 / #274: start-up sweep of root and sidecar save temps left by a killed save (by journaled id; [SafWrites]). */
    fun sweepRootTemps() = writes.sweepRootTemps(rootDocId)

    /** #244: find-or-create through [SafDirs] (serialized, rename-checked), never a bare createDocument. */
    private fun ensure(parentDocId: String, name: String, mime: String): String = dirs.ensure(parentDocId, name, mime)

    override fun suppressedNames() = dirs.suppressed()
    override fun tempWarnings() = writes.tempWarnings()
    override fun takeNewlySuppressed() = dirs.takeNew()
    override fun clearSuppression() = SafDirs.clearTree(treeUri.toString())

    override fun write(bytes: ByteArray, expectHash: String?) = writes.writeVerified(rootDocId, FILE, "application/json", bytes, "layout", expectHash)
    override fun lastWriteOverlapped() = writes.overlapped

    override fun readRoot(name: String, maxBytes: Int): ByteArray? {
        val child = children(rootDocId)[name] ?: return null
        if (child.size > maxBytes) throw IOException("$name is larger than ${maxBytes / 1024} KiB")
        return resolver.openInputStream(docUri(child.docId))?.use { it.readCapped(maxBytes) }
    }

    override fun deleteRoot(name: String) {
        val child = children(rootDocId)[name] ?: return
        val ok = try { DocumentsContract.deleteDocument(resolver, docUri(child.docId)) }
            catch (e: java.io.FileNotFoundException) { true } // already gone
            catch (e: SecurityException) { throw AccessLostException("folder permission was revoked") }
        // Providers differ on the return value, so look again: only an absent file counts.
        if (children(rootDocId).containsKey(name)) throw IOException(if (ok) "$name is still there after delete" else "could not delete $name")
    }

    override fun writeRoot(name: String, bytes: ByteArray) = writeVerified(name, "application/octet-stream", bytes, name)

    // Some providers append ".json" for application/json; octet-stream keeps the exact temp names.
    private fun writeVerified(name: String, mime: String, bytes: ByteArray, what: String) =
        writes.writeVerified(rootDocId, name, mime, bytes, what)

    override fun siblingNames(): List<String> = children(rootDocId).keys.toList()

    /** #363: the docId of `.configlauncher/<subdir>`; [subdir] is a `/` path of folder names found by name, one level at a time. */
    private fun sidecarDir(subdir: String): String? {
        var dir = children(rootDocId)[".configlauncher"]?.docId ?: return null
        for (part in subdir.split('/').filter { it.isNotEmpty() }) {
            if (part == "." || part == "..") return null
            val c = children(dir)[part] ?: return null
            if (c.mime != Document.MIME_TYPE_DIR) return null
            dir = c.docId
        }
        return dir
    }

    override fun sidecarStamp(subdir: String, name: String): Stamp? {
        val dir = sidecarDir(subdir) ?: return null
        return children(dir)[name]?.takeIf { it.mime != Document.MIME_TYPE_DIR }?.let { Stamp(it.docId, it.modified, it.size) }
    }

    override fun readSidecar(subdir: String, name: String, maxBytes: Int): ByteArray? {
        val dir = sidecarDir(subdir) ?: return null
        val child = children(dir)[name]?.takeIf { it.mime != Document.MIME_TYPE_DIR } ?: return null
        if (child.size > maxBytes) throw IOException("$name is larger than ${maxBytes / 1024} KiB")
        return resolver.openInputStream(docUri(child.docId))?.use { it.readCapped(maxBytes) }
    }

    override fun listSidecar(subdir: String): List<SidecarFile> {
        val dir = sidecarDir(subdir) ?: return emptyList()
        return children(dir).filterValues { it.mime != Document.MIME_TYPE_DIR }.toSortedMap()
            .map { (n, c) -> SidecarFile(n, Stamp(c.docId, c.modified, c.size)) }
    }

    override fun writeSidecar(subdir: String, name: String, bytes: ByteArray) {
        var dir = ensure(rootDocId, ".configlauncher", Document.MIME_TYPE_DIR)
        if (subdir.isNotEmpty()) dir = ensure(dir, subdir, Document.MIME_TYPE_DIR)
        writeUri(docUri(ensure(dir, name, "application/octet-stream")), bytes)
    }

    companion object { const val FILE = "launcher.json" }
}

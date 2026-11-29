package dev.nasawa.configlauncher.secrets

import dev.nasawa.configlauncher.store.AccessLostException
import dev.nasawa.configlauncher.store.ConfigSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.IOException

/**
 * #367 RW-7b (reflow-widgets.md §6.6): looks for `secrets.import.json` in the config folder, holds what the sheet
 * shows, and does what the person picks. Blocking calls: run them on an IO thread.
 *
 * The file is never treated as consumed until [ConfigSource.deleteRoot] has succeeded. Until the person picks Import
 * the bytes are only peeked at for names and origins ([SecretImport.peek]); they are read again fresh for the import,
 * and if the rows no longer match the ones that were shown, nothing is imported and the sheet is refreshed instead.
 * No bytes or values are kept between calls.
 */
class SecretImportController(
    private val source: () -> ConfigSource,
    private val store: SecretStore,
    /** Called after the warning set may have changed, so the engine can re-publish its Warnings list and status.json. */
    private val changed: () -> Unit = {},
) {
    /** The loud warnings. Sentences are Archimedes's (reflow-widgets.md §6.6) except [Failed], which has no spec copy yet. */
    enum class Warning(val text: String) {
        /** `warn_secret_import_left`: the file is still in the folder after a delete that failed. */
        Left(LEFT),
        /** `warn_secret_import_unreadable`: the file can't be used, so nothing was imported. */
        Unreadable(UNREADABLE),
        /** `warn_secret_import_failed`: the phone couldn't store a value, so the file was kept. */
        Failed(FAILED),
    }

    /** What the sheet shows ([rows] empty: no sheet) and the loud [warning], if any. Names and origins only. */
    class State(val rows: List<SecretImport.Row>, val warning: Warning?) {
        override fun toString() = "State(rows=${rows.size}, warning=$warning)"
        companion object { val NONE = State(emptyList(), null) }
    }

    private val _state = MutableStateFlow(State.NONE)
    val state: StateFlow<State> = _state.asStateFlow()

    /** The warning sentences for the engine's list (empty when there is none). */
    fun warnings(): List<String> = _state.value.warning?.let { listOf(it.text) }.orEmpty()

    /** A delete failed and the file hasn't been seen gone since: the loud warning stays whatever else happens. */
    private var left = false

    private fun set(s: State) {
        val before = _state.value
        _state.value = s
        if (before.warning != s.warning) changed()
    }

    /** On load, on RELOAD and on resume (never on the 2 s poll): look for the file and show the sheet or the warning. */
    @Synchronized fun check() {
        val bytes: ByteArray?
        try { bytes = source().readRoot(SecretImport.FILE, SecretImport.MAX_FILE_BYTES) }
        catch (_: UnsupportedOperationException) { left = false; set(State.NONE); return }   // app-only mode: no folder files
        catch (_: AccessLostException) { return }                                           // the folder banner says so
        catch (_: IOException) { set(State(emptyList(), Warning.Unreadable)); return }       // there, but not readable (over 4 KiB, or an I/O error)
        if (bytes == null) { left = false; set(State.NONE); return }
        set(show(bytes))
    }

    private fun show(bytes: ByteArray): State {
        try {
            val p = SecretImport.peek(bytes, store)
            if (p is SecretImport.Peek.Rows) return State(p.rows, if (left) Warning.Left else null)
            return State(emptyList(), Warning.Unreadable)
        } finally { bytes.fill(0) }
    }

    /** `Not now`: the file stays; the sheet goes until the next [check]. A loud warning, if there is one, stays. */
    @Synchronized fun notNow() { set(State(emptyList(), _state.value.warning)) }

    /** `Import and delete file`. */
    @Synchronized fun importAndDelete() {
        val shown = _state.value.rows
        if (shown.isEmpty()) return
        val bytes = readOrNull()
        if (bytes == null) { check(); return }
        try {
            val p = SecretImport.peek(bytes, store)
            // The file changed since the sheet was shown: import nothing, show what it holds now.
            if (p !is SecretImport.Peek.Rows || p.rows != shown) { set(show(bytes.copyOf())); return }
            val r = SecretImport.import(bytes, store)
            if (r.unreadable) set(State(emptyList(), Warning.Unreadable))
            else if (r.failed > 0) set(State(shown, Warning.Failed))   // keep the file: the same import can be tried again
            else deleteFile(shown)
        } finally { bytes.fill(0) }
    }

    /** `Delete file without importing`: stores nothing. */
    @Synchronized fun deleteOnly() { deleteFile(_state.value.rows) }

    private fun deleteFile(rows: List<SecretImport.Row>) {
        try {
            source().deleteRoot(SecretImport.FILE)
        } catch (_: IOException) { stillThere(rows); return }                // includes AccessLostException
        catch (_: UnsupportedOperationException) { stillThere(rows); return }
        left = false
        set(State.NONE)
    }

    /** The delete failed: the loud warning, and the prompt back, with rows as the file reads now (an import may just have made a row a replace). */
    private fun stillThere(shown: List<SecretImport.Row>) {
        left = true
        set(State(rowsNow() ?: shown, Warning.Left))
    }

    private fun readOrNull(): ByteArray? {
        try { return source().readRoot(SecretImport.FILE, SecretImport.MAX_FILE_BYTES) }
        catch (_: IOException) { return null }
        catch (_: UnsupportedOperationException) { return null }
    }

    /** The rows the file holds now, or null when it can't be read or isn't a valid import. */
    private fun rowsNow(): List<SecretImport.Row>? {
        val bytes = readOrNull() ?: return null
        try {
            val p = SecretImport.peek(bytes, store)
            return if (p is SecretImport.Peek.Rows) p.rows else null
        } finally { bytes.fill(0) }
    }

    companion object {
        const val LEFT = "secrets.import.json is still in your config folder and holds secret values. Delete it now. If this folder is synced or in git, change those secrets."
        const val UNREADABLE = "secrets.import.json can't be read, so nothing was imported. Delete it, because it may still hold secret values."
        /** TODO(Pragma): placeholder, no spec copy. Shown when the phone couldn't store a value; the file is kept. */
        const val FAILED = "[placeholder, copy needed] secrets.import.json was not imported: this phone could not store a secret. The file is still in your config folder and holds secret values."
    }
}

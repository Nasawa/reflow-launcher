package dev.nasawa.configlauncher.secrets

import dev.nasawa.configlauncher.config.Elements
import dev.nasawa.configlauncher.store.AccessLostException
import dev.nasawa.configlauncher.store.ConfigSource
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.IOException

/**
 * #367 RW-7b (reflow-widgets.md §6.6): looks for `secrets.import.json` in the config folder, holds what the sheets
 * show, and does what the person picks. Blocking calls: run them on an IO thread.
 *
 * **Level gate.** Below [Elements.FL_FETCH] ([featureLevel], which defaults to [Elements.FEATURE_LEVEL]) no card can use
 * a secret, so the importer does nothing at all: it doesn't open the file, prompt, delete or warn. There is no flag,
 * setting, intent extra or broadcast to turn it on; tests construct it at 7.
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
    private val featureLevel: Int = Elements.FEATURE_LEVEL,
) {
    private val on get() = featureLevel >= Elements.FL_FETCH

    /** The loud warnings. Sentences are Pragma's / Archimedes's (reflow-widgets.md §6.6, ux.md §17.13). */
    enum class Warning(val text: String) {
        /** `warn_secret_import_left`: the file is still in the folder after a delete that failed. */
        Left(LEFT),
        /** `warn_secret_import_unreadable`: the file can't be used, so nothing was imported. */
        Unreadable(UNREADABLE),
        /** `warn_secret_import_failed`: the phone couldn't store the secrets, so nothing was imported and the file was kept. */
        Failed(FAILED),
    }

    /**
     * What the sheets show and the loud [warning], if any. Names and origins only. [rows] non-empty: the import sheet.
     * [unreadablePrompt]: the same sheet with no rows, for a file that can't be used.
     */
    class State(val rows: List<SecretImport.Row>, val warning: Warning?, val unreadablePrompt: Boolean = false) {
        override fun toString() = "State(rows=${rows.size}, warning=$warning, unreadablePrompt=$unreadablePrompt)"
        companion object { val NONE = State(emptyList(), null) }
    }

    private val _state = MutableStateFlow(State.NONE)
    val state: StateFlow<State> = _state.asStateFlow()

    private val _storeFailed = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    /** One event each time an import couldn't be stored: the sheet has closed, and the UI shows `import_failed_toast`. */
    val storeFailed: SharedFlow<Unit> = _storeFailed.asSharedFlow()

    /** The status.json / Warnings lines: the loud warning, then one `warn_secret_import_skipped` line per skipped entry. */
    fun warnings(): List<String> = if (!on) emptyList() else listOfNotNull(_state.value.warning?.text) + skippedLines

    /** A delete failed and the file hasn't been seen gone since: the loud warning stays whatever else happens. */
    private var left = false
    /** A store failure kept the file: `Failed` stays while the file remains, until an import succeeds or the file is gone. */
    private var failed = false
    /** One line per entry the last look at the file or the last import skipped; kept after the file is gone, until the next file. */
    private var skippedLines: List<String> = emptyList()

    private fun sticky(): Warning? = if (left) Warning.Left else if (failed) Warning.Failed else null

    private fun publish(s: State, lines: List<String> = skippedLines) {
        val before = warnings()
        _state.value = s
        skippedLines = lines
        if (before != warnings()) changed()
    }

    /** On load, on RELOAD and on resume (never on the 2 s poll): look for the file and show the sheet or the warning. */
    @Synchronized fun check() {
        if (!on) return
        val bytes: ByteArray?
        try { bytes = source().readRoot(SecretImport.FILE, SecretImport.MAX_FILE_BYTES) }
        catch (_: UnsupportedOperationException) { left = false; failed = false; publish(State.NONE); return }   // app-only mode: no folder files
        catch (_: AccessLostException) { return }                                                              // the folder banner says so
        catch (_: IOException) { publish(State(emptyList(), Warning.Unreadable, unreadablePrompt = true)); return } // there, but not readable (over 4 KiB, or an I/O error)
        if (bytes == null) { left = false; failed = false; publish(State.NONE); return }
        show(bytes)
    }

    private fun show(bytes: ByteArray) {
        try {
            val p = SecretImport.peek(bytes, store)
            if (p is SecretImport.Peek.Rows) publish(State(p.rows, sticky()), p.skipped.map { it.line() })
            else publish(State(emptyList(), Warning.Unreadable, unreadablePrompt = true), (p as SecretImport.Peek.Unreadable).skipped.map { it.line() })
        } finally { bytes.fill(0) }
    }

    /** `Not now` (either sheet): the file stays; the sheet goes until the next [check]. A loud warning, if there is one, stays. */
    @Synchronized fun notNow() { if (on) publish(State(emptyList(), _state.value.warning)) }

    /** `Import and delete file`. The value rules run here, before anything is written. */
    @Synchronized fun importAndDelete() {
        if (!on) return
        val shown = _state.value.rows
        if (shown.isEmpty()) return
        val bytes = readOrNull()
        if (bytes == null) { check(); return }
        try {
            val p = SecretImport.peek(bytes, store)
            // The file changed since the sheet was shown: import nothing, show what it holds now.
            if (p !is SecretImport.Peek.Rows || p.rows != shown) { show(bytes.copyOf()); return }
            val r = SecretImport.import(bytes, store)
            val lines = r.skipped.map { it.line() }
            when {
                // No valid entry left after both checks: nothing written, the file kept, and never a silent delete.
                r.unreadable -> publish(State(emptyList(), Warning.Unreadable, unreadablePrompt = true), lines)
                // The phone couldn't store them: the sheet closes, the toast says so, the file stays and the prompt comes back on the next load.
                r.failed > 0 -> { failed = true; publish(State(emptyList(), Warning.Failed), lines); _storeFailed.tryEmit(Unit) }
                else -> { failed = false; skippedLines = lines; deleteFile(shown, rereadOnFailure = true) }
            }
        } finally { bytes.fill(0) }
    }

    /** `Delete file without importing`: stores nothing. */
    @Synchronized fun deleteOnly() { if (on) { skippedLines = emptyList(); deleteFile(_state.value.rows) } }

    /**
     * `Delete file` on the unreadable sheet. Deletes by name and **never reads or decodes the contents**. If the delete
     * fails, the loud `Left` warning and the same sheet come back.
     */
    @Synchronized fun deleteUnreadable() { if (on) { skippedLines = emptyList(); deleteFile(emptyList()) } }

    private fun deleteFile(rows: List<SecretImport.Row>, rereadOnFailure: Boolean = false) {
        try {
            source().deleteRoot(SecretImport.FILE)
        } catch (_: IOException) { stillThere(rows, rereadOnFailure); return }                // includes AccessLostException
        catch (_: UnsupportedOperationException) { stillThere(rows, rereadOnFailure); return }
        left = false; failed = false
        publish(State.NONE)
    }

    /** The delete failed: the loud warning, and the prompt back, with rows as the file reads now (after an import a row may just have become a replace; only then is the file read again). */
    private fun stillThere(shown: List<SecretImport.Row>, reread: Boolean) {
        left = true
        val now = (if (reread) rowsNow() else null) ?: shown
        publish(State(now, Warning.Left, unreadablePrompt = now.isEmpty()))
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
        /** `warn_secret_import_failed` (Pragma). */
        const val FAILED = "secrets.import.json: this phone couldn't store the secrets, so nothing was imported and the file was kept. Choose Import again when the prompt comes back."
    }
}

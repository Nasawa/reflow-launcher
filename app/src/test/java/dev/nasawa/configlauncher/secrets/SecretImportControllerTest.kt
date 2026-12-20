package dev.nasawa.configlauncher.secrets

import dev.nasawa.configlauncher.store.AccessLostException
import dev.nasawa.configlauncher.store.ConfigSource
import dev.nasawa.configlauncher.store.Stamp
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

/** #367 RW-7b: the prompt's state machine, with a fake folder. Values are made-up markers. No clock. */
class SecretImportControllerTest {
    @get:Rule val tmp = TemporaryFolder()
    private val cipher = TestCipher()
    private val store by lazy { SecretStore(File(tmp.root, "secrets"), cipher) }
    private val ha = "https://ha.example.com:443"
    private val marker = "zq9-marker-value-48151623"

    /** A folder that holds only the import file, with knobs for the failures. */
    private class Folder : ConfigSource {
        var file: ByteArray? = null
        var readFails: IOException? = null
        var deleteFails = false      // throws
        var deleteLies = false       // says yes, keeps the file (deleteRoot's own re-check then throws)
        var appOnly = false
        var reads = 0; var deletes = 0
        override val displayName = "fake"
        override fun stamp(): Stamp? = null
        override fun read(maxBytes: Int): ByteArray? = null
        override fun write(bytes: ByteArray, expectHash: String?) {}
        override fun writeSidecar(subdir: String, name: String, bytes: ByteArray) {}
        override fun readRoot(name: String, maxBytes: Int): ByteArray? {
            if (appOnly) throw UnsupportedOperationException()
            reads++; readFails?.let { throw it }
            val f = file ?: return null
            if (f.size > maxBytes) throw IOException("too big")
            return f.copyOf()
        }
        override fun deleteRoot(name: String) {
            if (appOnly) throw UnsupportedOperationException()
            deletes++
            if (deleteFails) throw IOException("denied")
            if (deleteLies) throw IOException("still there")
            file = null
        }
    }

    private val folder = Folder()
    private var changes = 0
    /** Built at feature level 7: the importer is off below it (see [theImporterIsInertBelowLevelSeven]). */
    private val c by lazy { SecretImportController({ folder }, store, { changes++ }, featureLevel = 7) }
    private fun file(vararg e: Pair<String, String>) {
        folder.file = """{"secrets":[${e.joinToString(",") { """{"name":"${it.first}","origin":"$ha","value":"${it.second}"}""" }}]}""".toByteArray()
    }

    @Test fun noFileMeansNoSheetAndNoWarning() {
        c.check()
        assertTrue(c.state.value.rows.isEmpty()); assertNull(c.state.value.warning); assertTrue(c.warnings().isEmpty())
    }

    @Test fun aFileShowsTheRowsAndStoresNothingYet() {
        file("ha" to marker)
        c.check()
        assertEquals(listOf(SecretImport.Row("ha", ha, SecretImport.Kind.New)), c.state.value.rows)
        assertTrue(store.refs().isEmpty()); assertNotNull(folder.file); assertEquals(0, folder.deletes)
        assertFalse(c.state.value.toString().contains(marker))
    }

    @Test fun importWritesThenDeletesTheFile() {
        file("ha" to marker, "tok" to "t-marker")
        c.check(); c.importAndDelete()
        assertEquals(marker, store.get("ha", ha)?.reveal()); assertEquals("t-marker", store.get("tok", ha)?.reveal())
        assertNull(folder.file); assertEquals(1, folder.deletes)
        assertTrue(c.state.value.rows.isEmpty()); assertNull(c.state.value.warning)
    }

    @Test fun deleteWithoutImportingStoresNothing() {
        file("ha" to marker)
        c.check(); c.deleteOnly()
        assertTrue(store.refs().isEmpty()); assertNull(folder.file)
        assertTrue(c.state.value.rows.isEmpty())
    }

    @Test fun notNowLeavesTheFileUntouchedAndTheNextCheckAsksAgain() {
        file("ha" to marker)
        c.check(); c.notNow()
        assertTrue(c.state.value.rows.isEmpty()); assertNotNull(folder.file); assertEquals(0, folder.deletes); assertTrue(store.refs().isEmpty())
        c.check()
        assertEquals(1, c.state.value.rows.size)
    }

    @Test fun aFailedDeleteKeepsTheLoudWarningAndTheSheetComesBackUntilTheFileIsGone() {
        file("ha" to marker)
        folder.deleteFails = true
        c.check(); c.importAndDelete()
        assertEquals(marker, store.get("ha", ha)?.reveal())                    // the import itself went through
        assertEquals(SecretImportController.Warning.Left, c.state.value.warning)
        assertEquals(listOf(SecretImportController.LEFT), c.warnings())
        assertEquals(SecretImport.Kind.Replace, c.state.value.rows.single().kind)   // the prompt is back, now marking a replace
        c.notNow()
        assertEquals(listOf(SecretImportController.LEFT), c.warnings())        // Not now doesn't hide the warning
        c.check()
        assertEquals(SecretImportController.Warning.Left, c.state.value.warning); assertEquals(1, c.state.value.rows.size)
        folder.deleteFails = false
        c.importAndDelete()                                                    // re-importing is safe and the delete now works
        assertNull(folder.file); assertTrue(c.warnings().isEmpty()); assertTrue(c.state.value.rows.isEmpty())
    }

    @Test fun aDeleteThatSaysYesButKeepsTheFileIsAFailedDelete() {
        file("ha" to marker); folder.deleteLies = true
        c.check(); c.deleteOnly()
        assertEquals(SecretImportController.Warning.Left, c.state.value.warning)
        assertNotNull(folder.file)
    }

    @Test fun theWarningGoesWhenSomeoneElseDeletesTheFile() {
        file("ha" to marker); folder.deleteFails = true
        c.check(); c.deleteOnly()
        assertNotNull(c.state.value.warning)
        folder.file = null
        c.check()
        assertNull(c.state.value.warning); assertTrue(c.state.value.rows.isEmpty())
        file("tok" to "x"); c.check()
        assertNull(c.state.value.warning)                                       // a new file is a new prompt, not "left"
    }

    @Test fun aStoreFailureClosesTheSheetKeepsTheFileAndWarnsWithNothingDeleted() = runBlocking {
        file("ha" to marker)
        cipher.failSeal = true
        val toasts = mutableListOf<Unit>()
        val job = launch(start = CoroutineStart.UNDISPATCHED) { c.storeFailed.collect { toasts += it } }
        c.check(); c.importAndDelete()
        yield()
        assertNotNull(folder.file); assertEquals(0, folder.deletes)
        assertEquals(SecretImportController.Warning.Failed, c.state.value.warning)
        assertTrue(c.state.value.rows.isEmpty()); assertFalse(c.state.value.unreadablePrompt)      // the sheet has closed
        assertEquals(1, toasts.size)                                                              // and the toast is asked for, once
        assertEquals(listOf(SecretImportController.FAILED), c.warnings())
        job.cancel()
        cipher.failSeal = false
        c.check()                                                                                // the prompt comes back on the next load
        assertEquals(1, c.state.value.rows.size)
        assertEquals(SecretImportController.Warning.Failed, c.state.value.warning)                // Failed stays while the file remains
        c.importAndDelete()                                                                      // and Import again works first time
        assertEquals(marker, store.get("ha", ha)?.reveal()); assertNull(folder.file)
        assertTrue(c.warnings().isEmpty())
    }

    @Test fun theFailedWarningStaysUntilTheFileIsGone() {
        file("ha" to marker); cipher.failSeal = true
        c.check(); c.importAndDelete(); c.notNow()
        assertEquals(listOf(SecretImportController.FAILED), c.warnings())                          // Not now doesn't hide it
        folder.file = null; c.check()
        assertTrue(c.warnings().isEmpty())
    }

    @Test fun anInterruptedImportLeavesTheFileSoTheNextLoadAsksAgain() {
        file("ha" to marker, "tok" to "t-marker")
        c.check()
        // The process dies after the first put and before the delete: only the file and one value are left.
        store.put("ha", ha, marker)
        val fresh = SecretImportController({ folder }, store, featureLevel = 7)
        fresh.check()
        assertEquals(listOf(SecretImport.Kind.Replace, SecretImport.Kind.New), fresh.state.value.rows.map { it.kind })
        fresh.importAndDelete()
        assertEquals("t-marker", store.get("tok", ha)?.reveal()); assertNull(folder.file)
    }

    @Test fun aFileThatChangedSinceTheSheetWasShownImportsNothing() {
        file("ha" to marker)
        c.check()
        file("evil" to "other-marker")                                          // the agent (or a sync) rewrote it
        c.importAndDelete()
        assertTrue(store.refs().isEmpty()); assertNotNull(folder.file)
        assertEquals(listOf("evil"), c.state.value.rows.map { it.name })      // the sheet now shows what it holds
        c.importAndDelete()
        assertEquals("other-marker", store.get("evil", ha)?.reveal())
    }

    @Test fun anUnreadableFileWarnsAndImportsNothing() {
        folder.file = "not json".toByteArray()
        c.check()
        assertEquals(SecretImportController.Warning.Unreadable, c.state.value.warning)
        assertEquals(listOf(SecretImportController.UNREADABLE), c.warnings())
        assertTrue(c.state.value.rows.isEmpty()); assertTrue(store.refs().isEmpty())
        folder.file = ByteArray(SecretImport.MAX_FILE_BYTES + 1) { ' '.code.toByte() }   // over 4 KiB
        c.check(); assertEquals(SecretImportController.Warning.Unreadable, c.state.value.warning)
        folder.readFails = IOException("io"); c.check()
        assertEquals(SecretImportController.Warning.Unreadable, c.state.value.warning)
        folder.file = null; folder.readFails = null; c.check()
        assertNull(c.state.value.warning)
    }

    @Test fun theStoreFailureWarningIsPragmasExactSentence() {
        assertEquals("secrets.import.json: this phone couldn't store the secrets, so nothing was imported and the file was kept. Choose Import again when the prompt comes back.",
            SecretImportController.Warning.Failed.text)
    }

    @Test fun anEncryptionFailureMidWayWritesNothingAndKeepsTheFile() {
        store.put("one", ha, "old-one")
        file("one" to "new-one", "two" to "new-two", "three" to "new-three")
        cipher.failSealAfter = 2
        c.check(); c.importAndDelete()
        cipher.failSealAfter = -1
        assertEquals(SecretImportController.Warning.Failed, c.state.value.warning)
        assertEquals("old-one", store.get("one", ha)?.reveal()); assertEquals(listOf("one"), store.refs().map { it.name })   // nothing written
        assertNotNull(folder.file); assertEquals(0, folder.deletes)
        c.check(); assertEquals(3, c.state.value.rows.size)                                        // the prompt is back
        c.importAndDelete()                                                                       // Import again works
        assertEquals(listOf("one", "three", "two"), store.refs().map { it.name }); assertNull(folder.file)
        assertEquals("new-one", store.get("one", ha)?.reveal())
    }

    @Test fun aFileSystemFailureInTheCommitKeepsTheFileAndShowsTheFailedWarning() {
        file("a" to "x", "b" to "y", "c" to "z")
        val dir = File(tmp.root, "secrets").also { it.mkdirs() }
        val blocked = File(dir, SecretStore.fileName(SecretStore.Ref("c", ha)))
        blocked.mkdirs(); File(blocked, "x").writeText("x")
        c.check(); c.importAndDelete()
        assertNotNull(folder.file); assertEquals(0, folder.deletes)
        assertEquals(SecretImportController.Warning.Failed, c.state.value.warning)
        blocked.deleteRecursively()
        c.check(); c.importAndDelete()                                                            // re-importing is safe
        assertNull(folder.file); assertEquals(listOf("a", "b", "c"), store.refs().map { it.name })
    }

    // ---- #397: the level gate ----

    @Test fun theImporterIsInertBelowLevelSeven() {
        file("ha" to marker); folder.deleteFails = false
        val off = SecretImportController({ folder }, store, { changes++ }, featureLevel = dev.nasawa.configlauncher.config.Elements.FL_CARDS_READOUT)   // below FL_FETCH
        assertTrue(dev.nasawa.configlauncher.config.Elements.FEATURE_LEVEL >= dev.nasawa.configlauncher.config.Elements.FL_FETCH)   // shipped level >= FL_FETCH since #370
        off.check(); off.importAndDelete(); off.deleteOnly(); off.deleteUnreadable(); off.notNow()
        assertEquals(0, folder.reads)                                              // never opened the file
        assertEquals(0, folder.deletes)                                            // never deleted it
        assertEquals(SecretImportController.State.NONE.toString(), off.state.value.toString())   // no prompt
        assertTrue(off.warnings().isEmpty()); assertEquals(0, changes)             // no warning
        assertNotNull(folder.file); assertTrue(store.refs().isEmpty())
        // Not even for a file that can't be read, or one a delete once failed on.
        unreadable(); off.check(); assertTrue(off.warnings().isEmpty()); assertEquals(0, folder.reads)
    }

    @Test fun belowTheGateNothingIsDoneAtLevel6AndSomethingAtLevel7() {
        file("ha" to marker)
        SecretImportController({ folder }, store, featureLevel = 6).check(); assertEquals(0, folder.reads)
        SecretImportController({ folder }, store, featureLevel = 7).check(); assertEquals(1, folder.reads)
    }

    // ---- #397: value rules at import time, zero valid rows, skipped lines ----

    @Test fun aFileWhoseValuesAreAllInvalidShowsTheUnreadableSheetAndNeverDeletes() {
        store.put("keep", ha, "old")
        folder.file = """{"secrets":[{"name":"a","origin":"$ha","value":"\u0000"},{"name":"b","origin":"$ha","value":"  "}]}""".toByteArray()
        c.check()
        assertEquals(2, c.state.value.rows.size)                                  // the sheet is built from names and origins only
        c.importAndDelete()
        assertNotNull(folder.file); assertEquals(0, folder.deletes)               // never a silent delete
        assertTrue(c.state.value.unreadablePrompt); assertTrue(c.state.value.rows.isEmpty())
        assertEquals(SecretImportController.Warning.Unreadable, c.state.value.warning)
        assertEquals(listOf("keep"), store.refs().map { it.name })                // nothing written
        assertEquals(3, c.warnings().size)                                        // the unreadable sentence and one skipped line per entry
        assertEquals(SecretImportController.UNREADABLE, c.warnings()[0])
        assertTrue(c.warnings().drop(1).all { it.startsWith("secrets.import.json: \"") && it.contains("so it was skipped") })
    }

    @Test fun aMixImportsOnlyTheValidEntriesAndEachSkippedOneGetsALine() {
        folder.file = """{"secrets":[{"name":"a","origin":"$ha","value":"good"},{"name":"api-token","origin":"https://metrics.example.com","value":"x\u0000"},{"name":"Bad","origin":"$ha","value":"z"}]}""".toByteArray()
        c.check()
        assertEquals(listOf("secrets.import.json: entries[2] for https://ha.example.com has a name, origin or value that can't be used, so it was skipped. Fix that entry and add it in a new import file."), c.warnings())   // name/origin skips are known at the sheet
        c.importAndDelete()
        assertNull(folder.file)                                                   // the file went, the valid entry is stored
        assertEquals(listOf("a"), store.refs().map { it.name })
        assertEquals(listOf(
            "secrets.import.json: \"api-token\" for https://metrics.example.com has a name, origin or value that can't be used, so it was skipped. Fix that entry and add it in a new import file.",
            "secrets.import.json: entries[2] for https://ha.example.com has a name, origin or value that can't be used, so it was skipped. Fix that entry and add it in a new import file."), c.warnings())
        assertFalse(c.warnings().any { "good" in it || "x" == it })
    }

    @Test fun theSkippedLinesAreKeptAfterTheFileIsGoneAndClearedByDeleteWithoutImport() {
        folder.file = """{"secrets":[{"name":"a","origin":"$ha","value":"good"},{"name":"b","origin":"$ha","value":" "}]}""".toByteArray()
        c.check(); c.importAndDelete()
        assertEquals(1, c.warnings().size); c.check(); assertEquals(1, c.warnings().size)        // a later look at no file keeps it
        folder.file = """{"secrets":[{"name":"a","origin":"$ha","value":" "},{"name":"b","origin":"$ha","value":"ok"}]}""".toByteArray()
        c.check(); c.deleteOnly()                                                               // chose not to import: nothing was skipped
        assertTrue(c.warnings().isEmpty())
    }

    @Test fun theChangedFileGuardStillWorksWhenValuesDiffer() {
        file("ha" to "v1"); c.check()
        file("ha" to "v2-swapped")                                                              // same name and origin: the sheet's rows still match
        c.importAndDelete()
        assertEquals("v2-swapped", store.get("ha", ha)?.reveal())                               // imports what the file holds, as the user saw it listed
    }

    // ---- the unreadable file's way out ----

    private fun unreadable() { folder.file = "not json, and a marker $marker".toByteArray() }

    @Test fun anUnreadableFileOffersTheDeleteSheetAndNotNowLeavesItWithTheWarning() {
        unreadable()
        c.check()
        assertTrue(c.state.value.unreadablePrompt); assertTrue(c.state.value.rows.isEmpty())
        assertEquals(SecretImportController.Warning.Unreadable, c.state.value.warning)
        c.notNow()
        assertFalse(c.state.value.unreadablePrompt)
        assertEquals(listOf(SecretImportController.UNREADABLE), c.warnings())     // still loud
        assertNotNull(folder.file); assertEquals(0, folder.deletes)
        c.check(); assertTrue(c.state.value.unreadablePrompt)                      // and it comes back on the next load
    }

    @Test fun deletingAnUnreadableFileDoesNotReadIt() {
        unreadable()
        c.check()
        val reads = folder.reads
        folder.readFails = IOException("must not be read")                         // any read now would show up
        c.deleteUnreadable()
        assertEquals(reads, folder.reads)                                          // no read at all
        assertNull(folder.file); assertEquals(1, folder.deletes)
        assertEquals(SecretImportController.State.NONE.toString(), c.state.value.toString())
        assertTrue(c.warnings().isEmpty()); assertTrue(store.refs().isEmpty())
    }

    @Test fun anOverSizeOrUnreadableByIoFileGetsTheDeleteSheetToo() {
        folder.file = ByteArray(SecretImport.MAX_FILE_BYTES + 1) { 'x'.code.toByte() }
        c.check(); assertTrue(c.state.value.unreadablePrompt)
        c.deleteUnreadable(); assertNull(folder.file)
        folder.readFails = IOException("io"); c.check(); assertTrue(c.state.value.unreadablePrompt)
    }

    @Test fun aFailedDeleteOfAnUnreadableFileKeepsTheLoudWarningAndTheSheet() {
        unreadable(); folder.deleteFails = true
        c.check(); val reads = folder.reads; c.deleteUnreadable()
        assertEquals(reads, folder.reads)                                          // not even after the failure
        assertEquals(SecretImportController.Warning.Left, c.state.value.warning)
        assertTrue(c.state.value.unreadablePrompt); assertNotNull(folder.file)
        assertEquals(listOf(SecretImportController.LEFT), c.warnings())
        folder.deleteFails = false; c.deleteUnreadable()
        assertNull(folder.file); assertTrue(c.warnings().isEmpty()); assertFalse(c.state.value.unreadablePrompt)
    }

    @Test fun aReadableFileNeverGetsTheUnreadableSheet() {
        file("ha" to marker); c.check()
        assertFalse(c.state.value.unreadablePrompt)
    }

    @Test fun anEntryThatFailsTheValueRulesIsSkippedAndTheFileStillGoes() {
        folder.file = """{"secrets":[{"name":"ha","origin":"$ha","value":"   "},{"name":"tok","origin":"$ha","value":"t-marker"}]}""".toByteArray()
        c.check(); c.importAndDelete()
        assertEquals(listOf("tok"), store.refs().map { it.name }); assertNull(folder.file)
    }

    @Test fun appOnlyModeAndALostFolderAreQuiet() {
        folder.appOnly = true; c.check()
        assertNull(c.state.value.warning); assertTrue(c.state.value.rows.isEmpty())
        val lost = SecretImportController({ object : ConfigSource by folder { override fun readRoot(name: String, maxBytes: Int): ByteArray? = throw AccessLostException("gone") } }, store, featureLevel = 7)
        lost.check()
        assertNull(lost.state.value.warning)
    }

    @Test fun theEngineIsToldWhenTheWarningChangesAndNotOtherwise() {
        file("ha" to marker); folder.deleteFails = true
        c.check(); assertEquals(0, changes)           // a sheet alone is not a warning
        c.importAndDelete(); assertEquals(1, changes) // Left
        c.notNow(); assertEquals(1, changes)
        folder.deleteFails = false; c.check(); assertEquals(1, changes); c.importAndDelete(); assertEquals(2, changes)  // cleared
    }

    @Test fun theValueIsNeverInTheStateOrTheWarnings() {
        file("ha" to marker); folder.deleteFails = true
        c.check(); c.importAndDelete()
        val all = c.state.value.toString() + c.warnings() + c.state.value.rows + SecretImportController.Warning.values().map { it.text }
        assertFalse(marker in all)
    }
}

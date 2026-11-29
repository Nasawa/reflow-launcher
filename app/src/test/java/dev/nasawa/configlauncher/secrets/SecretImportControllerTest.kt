package dev.nasawa.configlauncher.secrets

import dev.nasawa.configlauncher.store.AccessLostException
import dev.nasawa.configlauncher.store.ConfigSource
import dev.nasawa.configlauncher.store.Stamp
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
    private val c by lazy { SecretImportController({ folder }, store) { changes++ } }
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

    @Test fun aStoreFailureKeepsTheFileAndWarnsWithNothingDeleted() {
        file("ha" to marker)
        cipher.failSeal = true
        c.check(); c.importAndDelete()
        assertNotNull(folder.file); assertEquals(0, folder.deletes)
        assertEquals(SecretImportController.Warning.Failed, c.state.value.warning)
        assertEquals(1, c.state.value.rows.size)
        cipher.failSeal = false
        c.importAndDelete()                                                     // the retry works
        assertEquals(marker, store.get("ha", ha)?.reveal()); assertNull(folder.file)
    }

    @Test fun anInterruptedImportLeavesTheFileSoTheNextLoadAsksAgain() {
        file("ha" to marker, "tok" to "t-marker")
        c.check()
        // The process dies after the first put and before the delete: only the file and one value are left.
        store.put("ha", ha, marker)
        val fresh = SecretImportController({ folder }, store)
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

    @Test fun anEntryThatFailsTheValueRulesIsSkippedAndTheFileStillGoes() {
        folder.file = """{"secrets":[{"name":"ha","origin":"$ha","value":"   "},{"name":"tok","origin":"$ha","value":"t-marker"}]}""".toByteArray()
        c.check(); c.importAndDelete()
        assertEquals(listOf("tok"), store.refs().map { it.name }); assertNull(folder.file)
    }

    @Test fun appOnlyModeAndALostFolderAreQuiet() {
        folder.appOnly = true; c.check()
        assertNull(c.state.value.warning); assertTrue(c.state.value.rows.isEmpty())
        val lost = SecretImportController({ object : ConfigSource by folder { override fun readRoot(name: String, maxBytes: Int): ByteArray? = throw AccessLostException("gone") } }, store)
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

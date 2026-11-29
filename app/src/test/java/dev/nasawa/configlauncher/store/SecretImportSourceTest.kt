package dev.nasawa.configlauncher.store

import dev.nasawa.configlauncher.secrets.SecretImport
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

/** #367 RW-7b: `deleteRoot` on the file source, and the engine carrying the import warnings into status.json. */
class SecretImportSourceTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun deleteRootRemovesTheFileAndAnAbsentFileIsSuccess() {
        val dir = tmp.newFolder("d"); val src = LocalFileSource(dir)
        File(dir, SecretImport.FILE).writeText("x")
        src.deleteRoot(SecretImport.FILE)
        assertFalse(File(dir, SecretImport.FILE).exists())
        src.deleteRoot(SecretImport.FILE)               // absent: fine
        assertNull(src.readRoot(SecretImport.FILE, 4096))
    }

    @Test fun deleteRootThrowsWhenTheFileIsStillThere() {
        val dir = tmp.newFolder("d"); val src = LocalFileSource(dir)
        // A non-empty folder of that name can't be deleted by File.delete(): the call must say so, not pretend.
        File(dir, SecretImport.FILE).mkdirs(); File(dir, "${SecretImport.FILE}/inner").writeText("x")
        try { src.deleteRoot(SecretImport.FILE); fail("expected IOException") } catch (_: IOException) {}
        assertTrue(File(dir, SecretImport.FILE).exists())
    }

    @Test fun appOnlyModeHasNoFolderFileToDelete() {
        val src = LocalFileSource(tmp.newFolder("d"), sidecars = false)
        try { src.deleteRoot(SecretImport.FILE); fail() } catch (_: UnsupportedOperationException) {}
    }

    @Test fun extraWarningsReachTheWarningsListAndStatusJsonAndRefreshRepublishes() = runBlocking {
        val dir = tmp.newFolder("src"); val src = LocalFileSource(dir)
        src.file.writeText("""{"schemaVersion":1,"pages":[{"id":"home","items":[]}]}""")
        var extra = emptyList<String>()
        val e = ConfigEngine(src, LastGoodStore(tmp.newFolder("lg")), 0)
        e.extraWarnings = { extra }
        e.poll(force = true)
        fun listed() = Json.parseToJsonElement(File(dir, ".configlauncher/status.json").readText()).jsonObject["warnings"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertFalse("still in your config folder" in listed().joinToString())
        extra = listOf("secrets.import.json is still in your config folder.")
        e.refreshStatus()
        assertTrue("secrets.import.json is still in your config folder." in e.warnings.value)
        assertTrue("secrets.import.json is still in your config folder." in listed())
        extra = emptyList()
        e.refreshStatus()
        assertFalse(e.warnings.value.any { "secrets.import.json" in it })
        assertFalse(listed().any { "secrets.import.json" in it })
    }
}

package dev.nasawa.configlauncher.secrets

import org.junit.Assert.*
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * #366 RW-7, reflow-widgets.md §6.1: `secrets/` (sealed values) and `cards/` (fetch snapshots) are excluded from both
 * lists in data_extraction_rules.xml, like `consent/` and `widgets/`. `allowBackup="false"` covers Android 11 and
 * older (there is no `fullBackupContent` file to keep in step), so the manifest is pinned too.
 */
class SecretBackupRulesTest {
    private val res = File(System.getProperty("repoRoot")!!, "app/src/main")
    private fun doc(f: File) = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(f).documentElement

    private fun excludes(section: String): Map<String, String> {
        val root = doc(File(res, "res/xml/data_extraction_rules.xml"))
        val s = root.getElementsByTagName(section).item(0) as Element
        val ex = s.getElementsByTagName("exclude")
        return (0 until ex.length).map { ex.item(it) as Element }.associate { it.getAttribute("path") to it.getAttribute("domain") }
    }

    @Test fun bothListsExcludeSecretsAndCardsAndTheOlderOnes() {
        for (section in listOf("cloud-backup", "device-transfer")) {
            val e = excludes(section)
            for (p in listOf("secrets/", "cards/", "consent/", "widgets/")) assertEquals("$section $p", "file", e[p])
            assertNull("$section has no include that could re-add them", (doc(File(res, "res/xml/data_extraction_rules.xml")).getElementsByTagName("include")).item(0))
        }
    }

    @Test fun theManifestTurnsBackupOffAndUsesTheRules() {
        val app = doc(File(res, "AndroidManifest.xml")).getElementsByTagName("application").item(0) as Element
        assertEquals("false", app.getAttribute("android:allowBackup"))
        assertEquals("@xml/data_extraction_rules", app.getAttribute("android:dataExtractionRules"))
        assertEquals("", app.getAttribute("android:fullBackupContent"))   // would re-open the old backup path with its own list
        assertFalse(File(res, "res/xml/backup_rules.xml").exists())
    }

    @Test fun theStoreFolderIsTheOneTheRulesName() {
        // ConfigLauncherApp.secrets lives in filesDir/secrets (domain "file", path "secrets/").
        val src = File(res, "java/dev/nasawa/configlauncher/ConfigLauncherApp.kt").readText()
        assertTrue(src.contains("File(filesDir, \"secrets\")"))
    }
}

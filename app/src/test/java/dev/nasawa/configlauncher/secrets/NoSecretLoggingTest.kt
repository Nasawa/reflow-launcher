package dev.nasawa.configlauncher.secrets

import org.junit.Assert.*
import org.junit.Test
import java.io.File

/**
 * #366 RW-7, reflow-widgets.md §6.2: the code that holds or takes a secret value can't reach a log, a toast, the
 * clipboard, an intent or saved state, because it doesn't mention them. A source scan, so a later edit that adds one
 * fails here and gets looked at. The fetch runtime (RW-8, `fetch/`) and the http-secret sheet are scanned too.
 */
class NoSecretLoggingTest {
    private val root = File(System.getProperty("repoRoot")!!, "app/src/main/java/dev/nasawa/configlauncher")
    private val scanned: List<File> =
        File(root, "secrets").walkTopDown().filter { it.extension == "kt" }.toList() + File(root, "ui/SecretSheets.kt") + File(root, "ui/SecretImportSheet.kt") +
            File(root, "fetch").walkTopDown().filter { it.extension == "kt" }.toList() + File(root, "ui/HttpSecretSheet.kt")

    private val forbidden = listOf(
        "android.util.Log", "Log.", "Timber", "println", "print(", "printStackTrace", "System.out", "System.err", "Logger",
        "Toast", "Snackbar", "ClipboardManager", "ClipData", "setPrimaryClip", "Intent", "putExtra", "Bundle", "onSaveInstanceState",
        "rememberSaveable", "rememberTextFieldState", "SavedStateHandle", "SharedPreferences", "WebView", "announceForAccessibility",
    )

    @Test fun theScanFindsTheFiles() {
        assertTrue(scanned.joinToString { it.name }, scanned.size >= 12 && scanned.all { it.isFile })
        assertTrue(scanned.any { it.name == "SecretStore.kt" } && scanned.any { it.name == "SecretSheets.kt" } && scanned.any { it.name == "SecretImportSheet.kt" } && scanned.any { it.name == "SecretImportController.kt" } &&
            scanned.any { it.name == "FetchClient.kt" } && scanned.any { it.name == "SourceFetcher.kt" } && scanned.any { it.name == "HttpSecretSheet.kt" })
    }

    @Test fun noLoggingToastClipboardIntentOrSavedStateInTheSecretCode() {
        val hits = mutableListOf<String>()
        for (f in scanned) f.readLines().forEachIndexed { i, raw ->
            // Code only: a comment may say "never logs".
            val line = raw.substringBefore("//").replace(Regex("/\\*.*?\\*/"), "").let { if (it.trimStart().startsWith("*") || it.trimStart().startsWith("/**")) "" else it }
            for (w in forbidden) if (line.contains(w)) hits += "${f.name}:${i + 1}: $w"
        }
        assertEquals(emptyList<String>(), hits)
    }
}

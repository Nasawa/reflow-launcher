package dev.nasawa.configlauncher.ui

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Pins the HomeViewModel fetch wiring: planned sources carry the resolved-secret lookup, and a secret
 * version bump rebuilds the plan (so a new value resets the 60 s floor) then unblocks waiting sources.
 * This reads the call sites; it does not construct the scheduler (whose production clock is realtime).
 */
class HomeViewModelSourcesTest {
    @Test fun aSecretVersionBumpRebuildsTheSourcesThenUnblocks() {
        val src = File(System.getProperty("repoRoot")!!, "app/src/main/java/dev/nasawa/configlauncher/ui/HomeViewModel.kt").readText()
        assertTrue(
            "refreshSources must pass the secret store into SourcePlan so the fingerprint is current",
            src.contains("secrets = { name, url -> graph.secrets.getForUrl(name, url) }"),
        )
        assertTrue(
            "a secret entered or forgotten must rebuild the sources, then unblock waiting ones",
            src.contains("secretActions.version.collect { refreshSources(); refresh.unblock() }"),
        )
    }

    // ---- #474 Q13: HomeViewModel refreshes status.json on StackSelectionStore changes ----

    @Test fun stackSelectionChangeTriggersRefreshStatusCollector() {
        val src = File(System.getProperty("repoRoot")!!, "app/src/main/java/dev/nasawa/configlauncher/ui/HomeViewModel.kt").readText()
        assertTrue(
            "HomeViewModel must collect stackSelection.version.drop(1) to call store.engine.refreshStatus()",
            src.contains("stackSelection.version.drop(1).collect { store.engine.refreshStatus() }"),
        )
    }

    @Test fun refreshSourcesPrunesStaleCertWaits() {
        val src = File(System.getProperty("repoRoot")!!, "app/src/main/java/dev/nasawa/configlauncher/ui/HomeViewModel.kt").readText()
        assertTrue(
            "HomeViewModel.refreshSources must prune stale CertWaits entries on config reload / source removal",
            src.contains("certWaits.retain("),
        )
    }
}

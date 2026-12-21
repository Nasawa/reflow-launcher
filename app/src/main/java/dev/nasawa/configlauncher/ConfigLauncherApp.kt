package dev.nasawa.configlauncher

import android.app.Application
import dev.nasawa.configlauncher.apps.InstalledApps
import dev.nasawa.configlauncher.store.ConfigStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Holds the manual DI graph (ARCHITECTURE.md §10). */
class ConfigLauncherApp : Application() {
    val scope = CoroutineScope(SupervisorJob())
    val apps by lazy { InstalledApps(this) }
    /** #299: app-scoped, so a rotate or resize rebuilds widget views, not bindings. */
    val widgetHost by lazy { dev.nasawa.configlauncher.hosted.WidgetHost(this) }
    /** #474 S3: device-local active member per widgetStack, under filesDir/widgets/ (excluded from backup/transfer). */
    val stackSelection by lazy { dev.nasawa.configlauncher.store.StackSelectionStore(java.io.File(filesDir, "widgets/stack-selection.json")) }
    val store: ConfigStore by lazy {
        ConfigStore(this, scope, widgetHost).also { s ->
            // #367: the import prompt's warnings ride the engine's Warnings list and status.json; its checks run after each forced load.
            s.engine.extraWarnings = { secretImport.warnings() }
            s.engine.activeStackMember = { stackId, members -> stackSelection.active(stackId, members) }
            s.afterForcedLoad = { secretImport.check() }
        }
    }
    /** #366 RW-7: device-local secret values, sealed by an AndroidKeyStore key, in `filesDir/secrets/` (excluded from backup). */
    val secrets by lazy { dev.nasawa.configlauncher.secrets.SecretStore(java.io.File(filesDir, "secrets"), dev.nasawa.configlauncher.secrets.KeystoreCipher()) }
    /** #367 RW-7b: the one-shot `secrets.import.json` prompt (reflow-widgets.md §6.6). */
    val secretImport: dev.nasawa.configlauncher.secrets.SecretImportController by lazy {
        dev.nasawa.configlauncher.secrets.SecretImportController({ store.engine.source }, secrets, changed = {
            scope.launch(kotlinx.coroutines.Dispatchers.IO) { runCatching { store.engine.refreshStatus() } }
        })
    }
    /** #368 RW-8: the http-secret acknowledgements (device-local, in `consent/`, excluded from backup) and the sheet's prompt queue. */
    val httpSecretAcks by lazy { dev.nasawa.configlauncher.fetch.HttpSecretAcks(java.io.File(filesDir, "consent")) }
    val httpSecretPrompts by lazy { dev.nasawa.configlauncher.fetch.HttpSecretPrompts(httpSecretAcks) }
    /** RW-10: what the consent screens do with secrets (rows, entry, Forget, the http OK follow-on). Inert below FL_FETCH. */
    val secretActions by lazy { dev.nasawa.configlauncher.consent.SecretActions(secrets, httpSecretAcks, httpSecretPrompts) }
    /**
     * #368 RW-8: the fetch runtime, for the scheduler (RW-9). Built at the default feature level (7, `FL_FETCH`). It stays inert (nothing is
     * resolved, connected, prompted for or sent) for a client built at a lower level. No runtime flag.
     */
    /** #371 M1/M2: the certificate pins for self-signed https origins (device-local, in consent/, excluded from backup). */
    val certPins by lazy { dev.nasawa.configlauncher.fetch.CertPins(java.io.File(filesDir, "consent")) }
    val fetchClients by lazy { dev.nasawa.configlauncher.fetch.FetchClients { dev.nasawa.configlauncher.fetch.FetchClient(pins = certPins) } }
    /** #371 M3: fingerprints of certificates sources are waiting on, in memory only. */
    val certWaits by lazy { dev.nasawa.configlauncher.fetch.CertWaits() }
    /** #371 M4: trust/forget certificate pin actions and FIFO sheet queue. */
    val certPinActions by lazy { dev.nasawa.configlauncher.fetch.CertPinActions(certPins, certWaits, refresh::unblock) }
    val certPinPrompts by lazy {
        dev.nasawa.configlauncher.fetch.CertPinPrompts(certPins, certWaits, certPinActions).also { prompts ->
            certWaits.onRecorded = prompts::onWaitRecorded
            certWaits.onCleared = prompts::onOriginCleared
            certWaits.onFetchFinished = prompts::onFetchFinished
        }
    }
    val fetcher by lazy { dev.nasawa.configlauncher.fetch.SourceFetcher(fetchClients, secrets, httpSecretAcks, certWaits = certWaits) }
    /**
     * #369 RW-9: when each source fetches (foreground only, no alarm, job, worker or service). A fetch runs on a pool thread, the one wake-up
     * is a coroutine delay in this process, and the clock is `elapsedRealtime`. Inert below FL_FETCH, so at level 6 or lower it sets
     * no timer and starts no thread; home feeds it [dev.nasawa.configlauncher.fetch.RefreshGates] and the file's sources.
     */
    val refresh by lazy {
        val pool by lazy { java.util.concurrent.Executors.newCachedThreadPool { r -> Thread(r, "reflow-fetch").apply { isDaemon = true } } }
        dev.nasawa.configlauncher.fetch.RefreshScheduler(
            starter = { req, done -> pool.execute { done(fetcher.fetch(req)) } },
            timer = { delayMs, task -> val job = scope.launch(kotlinx.coroutines.Dispatchers.Default) { kotlinx.coroutines.delay(delayMs); task.run() }; { job.cancel() } },
            clock = android.os.SystemClock::elapsedRealtime,
            clients = fetchClients,
            wall = System::currentTimeMillis,
        )
    }
    /** #300: providers, tiles and status for hosted widgets. */
    val widgets by lazy { dev.nasawa.configlauncher.hosted.WidgetRuntime(this, widgetHost, store.engine.bindings).also { store.engine.appWidgets = it } }
}

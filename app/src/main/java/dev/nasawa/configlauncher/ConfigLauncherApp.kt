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
    val store: ConfigStore by lazy {
        ConfigStore(this, scope, widgetHost).also { s ->
            // #367: the import prompt's warnings ride the engine's Warnings list and status.json; its checks run after each forced load.
            s.engine.extraWarnings = { secretImport.warnings() }
            s.afterForcedLoad = { secretImport.check(); httpSecretPrompts.retry() }   // #368: a cancelled http-secret prompt may ask again after a load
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
    /**
     * #368 RW-8: the fetch runtime, for the scheduler (RW-9). Built at the default feature level, so it is inert (nothing is
     * resolved, connected, prompted for or sent) until #370 raises `FEATURE_LEVEL` to 7. No runtime flag.
     */
    val fetcher by lazy {
        dev.nasawa.configlauncher.fetch.SourceFetcher(
            dev.nasawa.configlauncher.fetch.FetchClients { dev.nasawa.configlauncher.fetch.FetchClient() },
            secrets, httpSecretAcks, httpSecretPrompts,
        )
    }
    /** #300: providers, tiles and status for hosted widgets. */
    val widgets by lazy { dev.nasawa.configlauncher.hosted.WidgetRuntime(this, widgetHost, store.engine.bindings).also { store.engine.appWidgets = it } }
}

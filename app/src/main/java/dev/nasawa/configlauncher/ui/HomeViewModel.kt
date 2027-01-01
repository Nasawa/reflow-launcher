package dev.nasawa.configlauncher.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.nasawa.configlauncher.ConfigLauncherApp
import dev.nasawa.configlauncher.config.Elements
import dev.nasawa.configlauncher.consent.Consent
import dev.nasawa.configlauncher.fetch.SourcePlan
import dev.nasawa.configlauncher.model.InstalledApp
import dev.nasawa.configlauncher.model.Reconcile
import dev.nasawa.configlauncher.model.ResolvedLayout
import dev.nasawa.configlauncher.store.LoadState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

data class HomeUi(val layout: ResolvedLayout, val load: LoadState)

class HomeViewModel(app: Application) : AndroidViewModel(app) {
    private val graph = app as ConfigLauncherApp
    val apps = graph.apps
    val store = graph.store

    /**
     * Recheck 22 slice 9 (Grace #567 N5): the keyboard stop and touch-mode flag kept across a rotation or recreate.
     * Held here, not in rememberSaveable, so they survive a configuration change but not process death or a cold start.
     */
    var rotationFocusKey: String = ""
    var rotationTouchMode: Boolean = false
    /** #367: the `secrets.import.json` prompt. */
    val secretImport = graph.secretImport
    val httpSecretPrompts = graph.httpSecretPrompts
    /** RW-10: the secret rows, entry, Forget and the http OK follow-on. */
    val secretActions = graph.secretActions
    /** #371 TOFU M4: self-signed certificate pins, waiting states, actions and FIFO sheet queue. */
    val certPins = graph.certPins
    val certWaits = graph.certWaits
    val certPinActions = graph.certPinActions
    val certPinPrompts = graph.certPinPrompts
    /** #300: hosted widgets (providers, tiles, status). */
    val widgets = graph.widgets
    /** #474 S3: device-local active member per widgetStack. */
    val stackSelection = graph.stackSelection
    /** #369 RW-9: the refresh scheduler and the gates home feeds it. Both are inert below FL_FETCH (7). */
    val refresh = graph.refresh
    val refreshGates = dev.nasawa.configlauncher.fetch.RefreshGates(AndroidRefreshPlatform(app), refresh::setGates)

    private val installed = MutableStateFlow<List<InstalledApp>>(emptyList())
    val installedApps: StateFlow<List<InstalledApp>> = installed.asStateFlow()
    /** Home key pressed while home is already in front (MainActivity.onNewIntent): ux.md §1, §4.1. */
    val homePresses = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    // #329: home shows the file's model with the `+ Page` pages nothing has landed on yet (ConfigStore.drafts).
    val ui: StateFlow<HomeUi> = combine(store.state, store.drafts, installed) { load, drafts, inst ->
        val shown = load.copy(config = dev.nasawa.configlauncher.store.DraftPages.overlay(load.config, drafts))
        HomeUi(Reconcile.resolve(shown.config, inst), shown) }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.Eagerly, HomeUi(Reconcile.resolve(store.state.value.config, emptyList()), store.state.value))

    /** Home start: the host wasn't listening while stopped, so provider changes may have been missed. */
    fun refreshWidgets() { viewModelScope.launch(Dispatchers.IO) { widgets.refresh() } }

    /**
     * #369: the file's sources for the scheduler (cards the phone allows to fetch), and its sentences into status.json. Reads the consent
     * state again at each call, so home calls it on start; nothing is set up below FL_FETCH.
     */
    fun refreshSources() {
        if (Elements.FEATURE_LEVEL < Elements.FL_FETCH) return
        val allowed = store.engine.consentReport().filter { it.state == Consent.State.Allowed }.map { it.id }.toSet()
        val consent = store.engine.consent
        val sources = SourcePlan.sources(store.state.value.config, allowed = { it in allowed }, approved = { id -> consent?.approvedOrigins(id).orEmpty() },
            secrets = { name, url -> graph.secrets.getForUrl(name, url) })
        refresh.setSources(sources)
        // Grace's M3 follow-up: prune captured CertWaits for origins no card uses any more. Recheck 22 slice 2: "uses" means
        // declared by a card in the config, approved or not, not only the origins of active (allowed) sources: Forget approval
        // empties a card's approved origins, and the wait entry must survive it so detail can still offer `Trust certificate…`.
        // Every caller (config reload, source removal, approval changes including Forget approval) comes through here.
        // Grace #559 N1: also keep the approved origins of active (allowed) sources. The approved set is a ceiling that keeps
        // origins after the file narrows, and a redirect can still reach them, so a wait on such an origin stays too.
        val approvedActive = sources.flatMap { it.request.approvedOrigins + it.origin }.filter { it.isNotEmpty() }
        certWaits.retain(SourcePlan.declaredHttpsOrigins(store.state.value.config) + approvedActive)
    }

    init {
        if (Elements.FEATURE_LEVEL >= Elements.FL_FETCH) {
            store.engine.refetch = { id -> refresh.reload(id) }
            store.engine.fetched = { refresh.snapshots.value }
            viewModelScope.launch(Dispatchers.IO) { combine(store.state.map { it.config }.distinctUntilChanged(), store.engine.statusConfigLoads) { config, _ -> config }.collect { refreshSources() } }
            viewModelScope.launch(Dispatchers.IO) { refresh.warnings.collect { store.engine.setFetchWarnings(it) } }
            // A secret entered or forgotten, or an OK given: rebuild the sources so the resolved-secret fingerprint is current (a new value
            // resets the 60 s floor), then waiting sources look again (the first collect at start is harmless: nothing is waiting yet).
            viewModelScope.launch(Dispatchers.IO) { secretActions.version.collect { refreshSources(); refresh.unblock() } }
            // An approval given, turned off or forgotten changes which cards fetch and which origins they may reach: the scheduler's sources are rebuilt from the ceiling at once.
            store.engine.consent?.let { c -> viewModelScope.launch(Dispatchers.IO) { c.version.drop(1).collect { refreshSources() } } }
        }
        viewModelScope.launch(Dispatchers.IO) {
            installed.value = apps.load()
            // #309 review: providers refresh on every package event, not on the deduplicated list.
            apps.changes().collect { installed.value = apps.load(); widgets.refresh() }
        }
        // #54: keep .configlauncher/apps.json current on app changes and after a source switch;
        // #72: also when drawer.hidden or the Include hidden apps setting changes.
        viewModelScope.launch(Dispatchers.IO) {
            // #302: also when providers or the cell size change (apps.json widgets[]) or the grid does.
            combine(installed, store.state.map { Triple(it.sourceName, it.config.drawer?.hidden, it.config.effectiveGrid) }.distinctUntilChanged(), store.includeHiddenApps, widgets.version) { inst, _, incl, _ -> inst to incl }
                .filter { it.first.isNotEmpty() }
                .collect { (inst, incl) -> store.engine.writeApps(inst, includeHidden = incl, widgets = widgets.appsEntries(store.state.value.config.effectiveGrid)) }
        }
        // #300: providers come and go with packages (every LauncherApps event above, AppWidgetHost.onProvidersChanged
        // and home start), never on a timer.
        // Any provider, binding or cell-size change refreshes status.json `appWidgets` (deduplicated by the engine).
        viewModelScope.launch(Dispatchers.IO) { widgets.refresh() }
        viewModelScope.launch(Dispatchers.IO) { stackSelection.version.drop(1).collect { store.engine.refreshStatus() } }
        viewModelScope.launch(Dispatchers.IO) {
            combine(widgets.version, widgets.bindings?.version ?: flowOf(0)) { a, b -> a to b }.collect {
                store.engine.appWidgetsChanged()
                // Debug builds only: the providers this phone has, in cells, for the hands-on session.
                if (dev.nasawa.configlauncher.BuildConfig.DEBUG) widgets.debugProviders()?.let { store.engine.writeDebugSidecar(dev.nasawa.configlauncher.hosted.WidgetRuntime.DEBUG_FILE, it) }
            }
        }
    }
}

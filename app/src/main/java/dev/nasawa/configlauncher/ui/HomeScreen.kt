package dev.nasawa.configlauncher.ui

import androidx.compose.ui.res.stringResource
import dev.nasawa.configlauncher.R
import dev.nasawa.configlauncher.model.TitleBarModel
import dev.nasawa.configlauncher.model.TitleBarEdits
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.nasawa.configlauncher.apps.InstalledApps
import dev.nasawa.configlauncher.model.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import dev.nasawa.configlauncher.store.AgentDocs
import dev.nasawa.configlauncher.BuildConfig
import dev.nasawa.configlauncher.consent.ConsentUi
import dev.nasawa.configlauncher.card.CardSizing

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(vm: HomeViewModel) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    // #125: theme-colour contrast is measured with this phone's theme, at load and whenever the theme or the
    // wallpaper (dynamic) colours change; the engine adds the warnings to status.json.
    // #180 (§12.1): home follows the system light/dark setting; #156's `theme` key will pass its ThemeMode here.
    val themeDark = homeDark()
    // #150: measure the scheme home (and so the title bar) is drawn with, not the default one outside it.
    val homeScheme = HomeTheme.scheme(themeDark)
    val themeHex = remember(homeScheme) { TitleBarLayout.themeHex(homeScheme) }
    LaunchedEffect(themeDark, themeHex) { vm.store.engine.setPhoneTheme(themeDark, themeHex) }
    // #149: the title bar's overflow-ladder warning (§15.1 warn_titlebar_fit), reported by the bar as it lays out. The
    // engine adds it to status.json's warnings, so it reaches the list below through engine.warnings (once).
    var titleFit by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(titleFit) { vm.store.engine.setTitleBarFit(titleFit) }
    // #79/#159 (ux.md §15): the status.json `warnings` lines, taken from the engine so the list is the same
    // (count, order, text; phone-only and consent warnings included). None while a problem banner is up: that's the last-good layout.
    val statusWarnings by vm.store.engine.warnings.collectAsStateWithLifecycle()
    val warnings = if (ui.load.issue != null) emptyList() else statusWarnings
    // #262: a save temp kept as the only copy of an edit is named in the problem banner while one hides the list.
    val keptTemps by vm.store.engine.keptTemps.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    // #255: versionName from the APK, the same string as the GitHub Release tag without the v.
    val appVersionName = remember {
        runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull().orEmpty()
    }
    var openFolder by remember { mutableStateOf<ResolvedItem?>(null) }
    var drawerOpen by remember { mutableStateOf(false) }
    var backdrop by remember { mutableStateOf(vm.store.prefs.labelBackdrop) }
    var showSource by remember { mutableStateOf(vm.store.prefs.showSource) }
    var askMerge by remember { mutableStateOf(vm.store.prefs.askBeforeMerging) }
    var keyboardOnOpen by remember { mutableStateOf(vm.store.prefs.drawerKeyboard) }
    var agentDocs by remember { mutableStateOf(vm.store.prefs.agentDocs) }
    var includeHidden by remember { mutableStateOf(vm.store.prefs.includeHiddenApps) }
    // ux.md §7.1: Add vs Update label (null = app-only, hidden), read when the ⋮ menu opens; Replace confirm for an edited file.
    var agentAction by remember { mutableStateOf<AgentDocs.MenuAction?>(null) }
    var agentConfirm by remember { mutableStateOf(false) }
    var agentSnack by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    var folderInfo by remember { mutableStateOf<String?>(null) }   // "" = app-only
    var titleBarSheet by remember { mutableStateOf(false) }
    var warningsOpen by remember { mutableStateOf(false) }
    // ux.md §4.1 edit mode: entered from `Edit layout` or a drag; left on Done, Back, Home or 30 s idle.
    var editing by remember { mutableStateOf(false) }
    var pageList by remember { mutableStateOf(false) }
    var pageListRestore by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var sheetFor by remember { mutableStateOf<ResolvedItem?>(null) }
    var homeMenu by remember { mutableStateOf(false) }
    // #142 (S3-C): consent states for the file that's showing, recomputed whenever an approval changes.
    val consent = vm.store.engine.consent
    val consentVersion by (consent?.version ?: kotlinx.coroutines.flow.MutableStateFlow(0)).collectAsStateWithLifecycle()
    val consentReport = remember(ui.load.config, consentVersion) { consent?.report(ui.load.config).orEmpty() }
    fun consentTiles(pageId: String) = ConsentUi.tiles(ui.load.config, consentReport, pageId)
    // #362 RW-2: live card renderer state (data, clock tick, link taps, reload).
    val cards = rememberCardHost(vm.store.engine, consent, ui.load.config, fetched = vm.refresh.snapshots, fetchedAt = vm.refresh.fetchedAt, neverGood = vm.refresh.neverGood, secrets = vm.secretActions, certWaits = vm.certWaits)
    // #364 `ui.openDrawer`: a card's tap opens the drawer; its `keyboard` (true unless the file says false) beats the menu setting for this one open.
    var drawerKeyboard by remember { mutableStateOf<Boolean?>(null) }
    cards.openDrawer = { keyboard -> drawerKeyboard = keyboard; drawerOpen = true }
    var consentOpen by remember { mutableStateOf<ConsentUi.Opened?>(null) }
    var updateHint by remember { mutableStateOf(false) }
    var widgetSheet by remember { mutableStateOf<WidgetSheetFor?>(null) }
    // #300 NW-3: hosted widgets for the file that's showing; redrawn when providers, bindings or the cell size change.
    val widgets = vm.widgets
    val widgetsVersion by widgets.version.collectAsStateWithLifecycle()
    val bindingsVersion by (widgets.bindings?.version ?: kotlinx.coroutines.flow.MutableStateFlow(0)).collectAsStateWithLifecycle()
    val flowVersion by widgets.flow.version.collectAsStateWithLifecycle()
    val hostedAll = remember(ui.load.config, widgetsVersion, bindingsVersion, flowVersion) { widgets.tiles(ui.load.config) }
    val stackSelVersion by vm.stackSelection.version.collectAsStateWithLifecycle()
    if (BuildConfig.DEBUG) LaunchedEffect(hostedAll) {
        hostedAll.forEach { t -> dev.nasawa.configlauncher.hosted.WidgetRuntime.debug { "${t.id} ${t.state.key} ${t.pkg}/${t.cls} ${t.placement.w}x${t.placement.h}${t.range?.let { r -> " range(below=${r.below} ${r.limitW}x${r.limitH})" } ?: ""}" } }
    }
    var hostedSheet by remember { mutableStateOf<dev.nasawa.configlauncher.hosted.HostedWidgets.Tile?>(null) }
    var stackSheet by remember { mutableStateOf<WidgetStackUi.StackTile?>(null) }
    // #460: the sheet above was opened from a keyboard (held Enter) or with TalkBack on: it adds `Move to…`, and its `Resize` opens the stepper sheet.
    var sheetAssisted by remember { mutableStateOf(false) }
    val a11yManager = remember { ctx.getSystemService(android.content.Context.ACCESSIBILITY_SERVICE) as android.view.accessibility.AccessibilityManager }
    val assistedOpen = { LongSource.keyboard || a11yManager.isTouchExplorationEnabled }
    val hostedScope = rememberCoroutineScope()
    // #301 NW-4: tap to set up / allow / finish setup runs the bind flow; D1 silent binds follow every change.
    val bindPending by widgets.flow.pending.collectAsStateWithLifecycle()
    LaunchedEffect(hostedAll) { widgets.silentBind(ui.load.config) }
    // #302 ux.md §16.1: the picker (home menu `Widgets`, edit mode `+ Widget`). After the one AddElement write, the
    // new widget goes through the NW-4 flow: a silent bind if Android allows it, else the tap flow (user's own pick).
    var pickerOpen by remember { mutableStateOf(false) }
    var selectedElement by remember { mutableStateOf<String?>(null) }
    /** #304: a resize handle is held (the idle timer pauses). */
    var resizingElement by remember { mutableStateOf(false) }
    LaunchedEffect(editing) { if (!editing) selectedElement = null }
    var picked by remember { mutableStateOf<String?>(null) }
    var pickedPage by remember { mutableStateOf<String?>(null) }
    /** #329: the `+ Page` page to scroll to once it's in the pager. */
    var addedPage by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(hostedAll, picked) {
        val t = hostedAll.firstOrNull { it.id == picked } ?: return@LaunchedEffect
        when {
            t.hint == dev.nasawa.configlauncher.hosted.BindFlow.Hint.BINDING -> {}   // silent bind still to come
            t.state == dev.nasawa.configlauncher.hosted.HostedWidgets.State.NEEDS_SETUP ||
                t.state == dev.nasawa.configlauncher.hosted.HostedWidgets.State.NEEDS_CONFIG -> { picked = null; widgets.flow.tap(t.id, t.pkg, t.cls) }
            else -> picked = null
        }
    }
    fun hostedTap(t: dev.nasawa.configlauncher.hosted.HostedWidgets.Tile): (() -> Unit)? = when (t.state) {
        dev.nasawa.configlauncher.hosted.HostedWidgets.State.NOT_INSTALLED -> { { hostedSheet = t } }
        dev.nasawa.configlauncher.hosted.HostedWidgets.State.FAILED -> { { widgets.retry(t.id) } }
        dev.nasawa.configlauncher.hosted.HostedWidgets.State.NEEDS_SETUP,
        dev.nasawa.configlauncher.hosted.HostedWidgets.State.NEEDS_CONFIG -> { { widgets.flow.tap(t.id, t.pkg, t.cls) } }
        else -> null
    }
    var changedSnack by remember { mutableStateOf<String?>(null) }
    // #142 S3-C.2 (§17.4, §17.6): the review list, one widget's detail, and B9's "dismissed at" count.
    val reviewCount = ConsentUi.count(consentReport)
    var reviewOpen by remember { mutableStateOf(false) }
    var detailFor by remember { mutableStateOf<String?>(null) }
    // §17.6 Undo snackbars from the detail page. Held and timed here, not on the page, so leaving the page doesn't drop
    // the Undo (Grace #164 recheck (5)): it's shown over the review list or home until it times out or is used.
    val consentSnacks = rememberConsentSnackHost()
    // Persisted (Grace #164 review): a rotation, theme change or process death doesn't bring a dismissed B9 back.
    var b9DismissedAt by remember { mutableIntStateOf(vm.store.prefs.b9DismissedAt) }
    LaunchedEffect(b9DismissedAt) { if (vm.store.prefs.b9DismissedAt != b9DismissedAt) vm.store.prefs.b9DismissedAt = b9DismissedAt }
    LaunchedEffect(reviewCount, ui.load.origin) {
        b9DismissedAt = ConsentUi.B9.follow(reviewCount, b9DismissedAt, fromFile = ui.load.origin == dev.nasawa.configlauncher.store.Origin.FILE)
    }
    /** Grace #558 N1: the id of the card whose consent prompt `Allow` approved, for the focus restore when the prompt closes. */
    var allowedByPrompt by remember { mutableStateOf<String?>(null) }
    fun openPrompt(id: String) { allowedByPrompt = null; consentOpen = consent?.let { cs -> ConsentUi.open(ui.load.config, consentReport, cs::entry, id) } }
    var drawerSheet by remember { mutableStateOf<InstalledApp?>(null) }
    var hiddenSheet by remember { mutableStateOf(false) }
    // ux.md §14 R3/R8: one Undo snackbar at a time (folder removed, app hidden).
    var undoSnack by remember { mutableStateOf<UndoSnack?>(null) }
    var moveFor by remember { mutableStateOf<ResolvedItem?>(null) }
    val drag = remember { DragController({ vm.store.engine }, onCancel = { vm.store.pollNow() }, onStart = { editing = true }) { vm.store.edit(it) } }
    // #212: a refused drop springs back on this composition's frame clock (instant with reduced motion).
    drag.scope = rememberCoroutineScope(); drag.reducedMotion = { ReducedMotion.on(ctx) }
    WireDragHaptics(drag) // #281: a tick when a drag starts, per the system touch-feedback setting
    // #282: a target the engine would refuse (full dock, its own cell, a reserved cell) gets no highlight and springs back.
    drag.accepts = { e -> Edits.apply(vm.store.shownConfig(), e).applied }
    var cloudUri by remember { mutableStateOf<android.net.Uri?>(null) }
    var onboarded by remember { mutableStateOf(vm.store.prefs.onboarded) }
    // #61: default home app. Re-checked on every resume (the user may change it in system settings).
    var isHome by remember { mutableStateOf(dev.nasawa.configlauncher.apps.HomeRole.held(ctx)) }
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) { isHome = dev.nasawa.configlauncher.apps.HomeRole.held(ctx); onPauseOrDispose { } }
    var homePrompt by remember { mutableStateOf(false) }
    val roleLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        isHome = dev.nasawa.configlauncher.apps.HomeRole.held(ctx)
        if (res.resultCode != android.app.Activity.RESULT_OK && !isHome) vm.store.prefs.homeRoleDenials += 1
    }
    val becomeHome = {
        when (dev.nasawa.configlauncher.apps.HomeRole.route(dev.nasawa.configlauncher.apps.HomeRole.available(ctx), vm.store.prefs.homeRoleDenials)) {
            dev.nasawa.configlauncher.apps.HomeRole.Route.ROLE_REQUEST -> runCatching { roleLauncher.launch(dev.nasawa.configlauncher.apps.HomeRole.requestIntent(ctx)) }
                .onFailure { runCatching { ctx.startActivity(dev.nasawa.configlauncher.apps.HomeRole.settingsIntent()) } }
            dev.nasawa.configlauncher.apps.HomeRole.Route.HOME_SETTINGS -> runCatching { ctx.startActivity(dev.nasawa.configlauncher.apps.HomeRole.settingsIntent()) }
        }
        Unit
    }
    LaunchedEffect(onboarded) {
        if (dev.nasawa.configlauncher.apps.HomeRole.shouldPrompt(onboarded, isHome, vm.store.prefs.homePromptShown)) {
            homePrompt = true; vm.store.prefs.homePromptShown = true
        }
    }
    // true: the pick moves the layout (first run, menu); false: Reconnect just re-grants the folder.
    var moving by remember { mutableStateOf(false) }
    var folderProblem by remember { mutableStateOf<dev.nasawa.configlauncher.store.ConfigEngine.Inspection.Unreadable?>(null) }
    var moveAsk by remember { mutableStateOf<Pair<android.net.Uri, dev.nasawa.configlauncher.store.ConfigEngine.Inspection>?>(null) }
    val scope = rememberCoroutineScope()
    val proceed = { uri: android.net.Uri ->
        if (!moving) vm.store.useFolder(uri)
        else scope.launch {
            val ins = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { vm.store.inspectFolder(uri) }
            when (FolderPick.next(ins)) {
                // #74: never useMine here; if a file showed up since the inspect, moveTo adopts it.
                FolderPick.Next.CREATE -> { vm.store.moveToFolder(uri, useMine = false); onboarded = true }
                FolderPick.Next.ASK -> moveAsk = uri to ins
                FolderPick.Next.PROBLEM -> folderProblem = ins as dev.nasawa.configlauncher.store.ConfigEngine.Inspection.Unreadable
            }
        }
        Unit
    }
    var pickCancelled by remember { mutableStateOf(false) }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        pickCancelled = uri == null
        if (uri != null) { if (vm.store.isCloudFolder(uri)) cloudUri = uri else proceed(uri) }
    }
    if (!onboarded) {
        FirstRunScreen(
            onChooseFolder = { moving = true; pickFolder.launch(null) },
            onSkip = { vm.store.skipOnboarding(); onboarded = true },
            cancelled = pickCancelled,
            dark = themeDark,
        )
        cloudUri?.let { uri -> CloudDialog({ cloudUri = null; proceed(uri) }, { cloudUri = null }, { cloudUri = null; pickFolder.launch(null) }) }
        moveAsk?.let { (uri, ins) -> MoveDialog(ins, { moveAsk = null; vm.store.moveToFolder(uri, it); onboarded = true }, { moveAsk = null; vm.store.forgetFolder(uri) }) }
        folderProblem?.let { p -> FolderProblemDialog(p, { folderProblem = null; pickFolder.launch(null) }, { folderProblem = null }) }
        return
    }
    // Merge results use the in-app snackbar (ux.md §9.1); other one-shot notices are toasts.
    val res = androidx.compose.ui.platform.LocalResources.current
    val rtl = androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl
    fun bidi(@androidx.annotation.StringRes id: Int, vararg args: Any) = ResourceLocale.stringBidi(ctx, id, rtl, *args)
    // #440: Tab order links the page's stops (icons, cards) in TalkBack's order and then the dock.
    val homeTab = remember { HomeTab() }
    // Recheck 22 slice 9 (ux §1.5): the stop that had keyboard focus, kept across a rotation or recreate. Empty when
    // keyboard focus was not active (plain touch users), so no focus outline appears for them.
    var rotationFocusKey by remember { mutableStateOf(vm.rotationFocusKey) }
    /** Recheck 22 slice 9: the window was in touch mode when it last changed, so a recreate must not bring a focus outline back. */
    var rotationTouchMode by remember { mutableStateOf(vm.rotationTouchMode) }
    val rotationRestoreTouch = remember { rotationTouchMode }
    val rotationRestoreKey = remember { rotationFocusKey }
    val rotationRootView = androidx.compose.ui.platform.LocalView.current
    val rotationFocusManager = androidx.compose.ui.platform.LocalFocusManager.current
    homeTab.keyboardFocusChanged = { k -> rotationFocusKey = k ?: ""; vm.rotationFocusKey = rotationFocusKey }
    LaunchedEffect(Unit) {
        val want = rotationRestoreKey
        // Grace #567 B4: any key press after the recreate cancels the pending restore and its fallback.
        val keysAtStart = homeTab.keyCount()
        // Grace #567 B2: a touch after the recreate cancels the pending restore, so it never forces keyboard mode or
        // moves focus after the user touched the screen.
        val touchesAtStart = homeTab.touchCount()
        val touchAtStart = rotationRootView.isInTouchMode
        fun userTouched(): Boolean = homeTab.touchCount() != touchesAtStart || (rotationRootView.isInTouchMode && !touchAtStart) || homeTab.keyCount() != keysAtStart
        if (want.isEmpty()) {
            // Plain touch use: Android can hand input focus back to the touched item after a recreate. Clear it, so no
            // focus outline appears for someone who never used the keyboard.
            if (rotationRestoreTouch) {
                repeat(FOCUS_RESTORE_FRAMES) {
                    withFrameNanos { }
                    rotationFocusManager.clearFocus(force = true)
                }
            }
            return@LaunchedEffect
        }
        var target: String? = null
        var n = 0
        while (n++ < GONE_WAIT_FRAMES) {
            withFrameNanos { }
            if (userTouched()) return@LaunchedEffect
            if (homeTab.hasRotationStop(want) && (homeTab.inputEntry(want) != null || homeTab.hostView(want) != null)) { target = want; break }
        }
        if (userTouched()) return@LaunchedEffect
        if (target == null) {
            // The item is gone: fall back to the first grid item, as §1.5 says, if it is there.
            val first = homeTab.firstGridStop()
            if (first != null && homeTab.has(first)) target = first else return@LaunchedEffect
        }
        homeTab.toKeyboardMode()
        repeat(FOCUS_RESTORE_FRAMES) {
            withFrameNanos { }
            if (userTouched()) return@LaunchedEffect
            val k = target!!
            val widget = homeTab.hostView(k)
            val got = (widget != null && focusHostItself(widget)) ||
                homeTab.inputEntry(k)?.let { r -> runCatching { r.requestFocus() }.getOrDefault(false) } == true
            if (got) return@LaunchedEffect
        }
    }
    // #505 (row 195): follow keyboard focus into a hosted widget's own views (see [HomeTab.noteGlobalFocus]).
    val homeRootView = androidx.compose.ui.platform.LocalView.current
    androidx.compose.runtime.DisposableEffect(homeRootView, homeTab) {
        homeTab.rootView = homeRootView
        val listener = android.view.ViewTreeObserver.OnGlobalFocusChangeListener { old, new -> homeTab.noteGlobalFocus(old, new) }
        // #509 / #510: the window entering touch mode (a finger going down) is told before the framework moves or drops the
        // keyboard focus it had, so what had focus is read right there (see [HomeTab.touchModeChanged]).
        val touchMode = android.view.ViewTreeObserver.OnTouchModeChangeListener { inTouch -> homeTab.touchModeChanged(inTouch); rotationTouchMode = inTouch; vm.rotationTouchMode = inTouch }
        // #512: remove the listeners from the observer they were added to, and from the current one; a view's observer can be
        // replaced (merged into the window's on attach), and a listener left behind on a long-running process fires again.
        val observer = homeRootView.viewTreeObserver
        observer.addOnGlobalFocusChangeListener(listener)
        observer.addOnTouchModeChangeListener(touchMode)
        onDispose {
            listOf(observer, homeRootView.viewTreeObserver).distinct().filter { it.isAlive }.forEach {
                it.removeOnGlobalFocusChangeListener(listener)
                it.removeOnTouchModeChangeListener(touchMode)
            }
            if (homeTab.rootView === homeRootView) homeTab.rootView = null
        }
    }
    val homeFocusManager = androidx.compose.ui.platform.LocalFocusManager.current
    androidx.compose.runtime.SideEffect { homeTab.clearFocus = { homeFocusManager.clearFocus(force = true) } }
    // #509: while nothing may be focused (see [HomeTab.holdingNothing]), focus that turns up anyway is cleared a moment later,
    // outside the focus callback that reported it: Compose's, and a hosted widget's view's.
    val holdScope = androidx.compose.runtime.rememberCoroutineScope()
    // Grace #520 nit (mutant M21): at most one clear is queued or running at a time. If a broken touch-mode check let a
    // clear hand focus on, which asks for another clear, the clears can't pile up without bound (it ran out of memory);
    // the loop stops and the test fails on its assertion instead.
    val holdClearing = remember { booleanArrayOf(false) }
    androidx.compose.runtime.SideEffect {
        homeTab.holdNothingClear = {
            if (!holdClearing[0]) {
                holdClearing[0] = true
                holdScope.launch {
                    try {
                        if (homeTab.holdingNothing()) {
                            homeFocusManager.clearFocus(force = true)
                            homeRootView.rootView.findFocus()?.takeIf { it !== homeRootView && it.isFocused }?.clearFocus()
                        }
                    } finally { holdClearing[0] = false }
                }
            }
        }
    }
    androidx.compose.runtime.SideEffect { HomeTab.focusManagerSeen?.invoke(homeFocusManager) }
    androidx.compose.runtime.SideEffect { HomeTab.homeTabSeen?.invoke(homeTab) }
    // #448: focus that was on the Undo snackbar when it left (dismissed or timed out, not undone) goes on to Apps.
    // This lives here, not in the snackbar: an effect inside the snackbar is cancelled when the snackbar leaves, so it
    // never ran, and the platform's own focus search picked the next focusable (Grace saw More options on a device).
    LaunchedEffect(homeTab.snackShown) {
        if (!homeTab.snackShown && homeTab.snackHeldFocus) {
            homeTab.snackHeldFocus = false
            withFrameNanos { }
            homeTab.snackLeaveTo(homeTab.top)
        }
    }
    // #469 / #491: the permissions banner's dismiss button was used and the banner is gone. Keyboard focus was on the banner:
    // it goes on to the page. Focus was elsewhere: it stays there, even if the touch on the button took it. Each handoff clears
    // its flag first, so a banner that comes back and leaves again does not move focus.
    LaunchedEffect(homeTab.bannerShown) {
        if (homeTab.bannerShown) { homeTab.bannerHanding = false; return@LaunchedEffect }
        homeTab.bannerHanding = true
        if (homeTab.bannerKeepNothing) {
            homeTab.bannerKeepNothing = false
            // #509 (rows 220, 221): nothing had focus at the × touch's first down, so nothing is focused afterwards.
            // The × touch has put the window in touch mode, where clearing focus stays cleared. No hidden API is used.
            // If the × took focus itself and the window is not in touch mode (focus arrived by keyboard or accessibility),
            // clearing focus does not stay cleared: the framework hands focus on, e.g. to the page label once the page label
            // is composed anew as the count chip leaves. For those frames, while nothing may take focus, the window's views
            // other than the root can't be focused (public View API, no hidden call).
            val keepRoot = homeRootView.rootView
            val keepGroup = (keepRoot as? android.view.ViewGroup)?.takeIf { !keepRoot.isInTouchMode }
            val keepWas = keepGroup?.descendantFocusability
            try {
                if (keepGroup != null && keepWas != null) {
                    keepRoot.clearFocus()
                    keepGroup.descendantFocusability = android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS
                }
                repeat(FOCUS_RESTORE_FRAMES) {
                    homeFocusManager.clearFocus(force = true)
                    if (keepGroup != null && !keepRoot.isInTouchMode && keepGroup.descendantFocusability != android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS) {
                        keepGroup.descendantFocusability = android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS
                    }
                    withFrameNanos { }
                }
            } finally {
                if (keepGroup != null && keepWas != null) keepGroup.descendantFocusability = keepWas
            }
            homeTab.bannerBlocksFocus = false
            homeTab.bannerHanding = false
            return@LaunchedEffect
        }
        val to = when {
            homeTab.bannerHeldFocus -> HomeTab.BannerFocus.PAGE
            homeTab.bannerKeepFocus -> HomeTab.BannerFocus.KEEP
            else -> { homeTab.bannerHanding = false; return@LaunchedEffect }
        }
        homeTab.bannerHeldFocus = false
        homeTab.bannerKeepFocus = false
        try {
            withFrameNanos { }
            homeTab.bannerHandOff(to)
        } finally {
            homeTab.bannerHanding = false
        }
    }
    // #491 (the #488 nit): the review list opened from the banner's Review button closes (Back or the arrow): focus goes to the
    // page (same stop as dismissing), or stays where it was when the touch was on Review with focus elsewhere. Not Apps.
    LaunchedEffect(reviewOpen) {
        if (reviewOpen) return@LaunchedEffect
        val to = homeTab.reviewReturn.takeIf { it != HomeTab.BannerFocus.NONE } ?: return@LaunchedEffect
        homeTab.reviewReturn = HomeTab.BannerFocus.NONE
        withFrameNanos { }
        homeTab.bannerHandOff(to, persist = true)
    }
    var focusReturn by remember { mutableStateOf<FocusReturn?>(null) }
    var focusWasOpen by remember { mutableStateOf(false) }
    val inputMode = androidx.compose.ui.platform.LocalInputModeManager.current
    homeTab.toKeyboardMode = { inputMode.requestInputMode(androidx.compose.ui.input.InputMode.Keyboard) }
    val restoreFocusTo: suspend (FocusReturn) -> Unit = { fr ->
        val am = ctx.getSystemService(android.content.Context.ACCESSIBILITY_SERVICE) as android.view.accessibility.AccessibilityManager
        // Recheck 21 slice 2: input focus (and so the focus outline) comes back only for TalkBack touch exploration or a keyboard,
        // not for any other accessibility service that happens to be on.
        // Recheck 23 group 6 (Claw 451): after a keyboard was used earlier in this run, focus still goes back to the
        // approved card after a touch on Allow, even though the window is in touch mode. The outline itself follows the
        // current input mode (see CardTile), so touch mode shows none.
        homeTab.restoreFocus(fr, accessibility = am.isEnabled, inputFocus = am.isTouchExplorationEnabled || inputMode.inputMode == androidx.compose.ui.input.InputMode.Keyboard ||
            (homeTab.keyboardEverUsed && fr.key.startsWith("l:")))
    }
    // #517: focus taken off a widget that a layout write removed goes on by the usual rules (next stop, previous, page label, top).
    // Recheck 23 group 5 (Claw 463): the focused hosted member of a stack was replaced or removed by a reload. Park focus on
    // the stack container while the stack is still on the page.
    val stacksNow by rememberUpdatedState(ui.load.config)
    // Member id -> stack id, kept for members a reload removed or replaced (never pruned).
    val memberStacks = remember { HashMap<String, String>() }
    androidx.compose.runtime.SideEffect {
        val c = stacksNow
        // Read the members straight from the config: WidgetStackUi.stacks drops a stack whose active hosted member has no tile.
        c.elements.orEmpty().filter { (it["type"] as? kotlinx.serialization.json.JsonPrimitive)?.content == "widgetStack" }.forEach { e ->
            val sid = (e["id"] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: return@forEach
            (e["members"] as? kotlinx.serialization.json.JsonArray).orEmpty().forEach { m ->
                ((m as? kotlinx.serialization.json.JsonObject)?.get("id") as? kotlinx.serialization.json.JsonPrimitive)?.content?.let { memberStacks[it] = sid }
            }
        }
    }
    // Recheck 24 group 1: the stops around each stack on the page, noted while the stack is still in the Tab chain, for
    // when a reload removes the whole stack and its container is no longer in the chain.
    val stackNeighbours = remember { HashMap<String, List<String>>() }
    androidx.compose.runtime.SideEffect {
        memberStacks.values.toSet().forEach { sid -> homeTab.neighbours("s:" + sid).takeIf { it.isNotEmpty() }?.let { stackNeighbours[sid] = it } }
    }
    fun stackOnPage(stackId: String) = stacksNow.elements.orEmpty().any { (it["id"] as? kotlinx.serialization.json.JsonPrimitive)?.content == stackId &&
        (it["type"] as? kotlinx.serialization.json.JsonPrimitive)?.content == "widgetStack" }
    /**
     * Recheck 24 group 1 (Claw 463): a reload that replaces or removes the focused hosted member of a stack releases that
     * member as a leaving widget, before its views detach, so the rebuild restore never runs for it. The leaving return was
     * keyed by the member (h:<id>), whose neighbours are only known while the old chain is still registered. Key it by id
     * instead: while the stack is still on the page, focus goes to the stack container (s:<stack>); once the whole stack is
     * gone, to the stack's neighbour, and to the page label only when no neighbour is left.
     */
    fun stackReturnFor(fr: FocusReturn): FocusReturn {
        if (!fr.key.startsWith("h:")) return fr
        val stackId = memberStacks[fr.key.removePrefix("h:")] ?: return fr
        val stackKey = "s:" + stackId
        if (stackOnPage(stackId)) {
            // The container first; if it cannot take focus, the usual neighbours, then the page label.
            val around = homeTab.neighbours(stackKey).ifEmpty { fr.neighbours }.filter { it != stackKey && it != fr.key }
            return FocusReturn(stackKey, around)
        }
        val around = homeTab.neighbours(stackKey).ifEmpty { stackNeighbours[stackId].orEmpty() }.ifEmpty { fr.neighbours }
            .filter { it != stackKey && it != fr.key && memberStacks[it.removePrefix("h:")] != stackId }
        return FocusReturn(stackKey, around, removed = true)
    }
    // #517: focus taken off a widget that a layout write removed goes on by the usual rules (next stop, previous, page label, top).
    homeTab.leavingFocusReturn = { fr -> val to = stackReturnFor(fr); scope.launch { restoreFocusTo(to) } }
    run { val prev = homeTab.leavingFocusReturn; homeTab.leavingFocusReturn = { fr -> java.io.File("/workspace/sprite/tmp/r24-trace.txt").appendText("LEAVINGRETURN " + fr.key + "\n"); prev(fr) } }
    // Recheck 24 group 1 (Claw 463): after each config load, if the hosted member that last held keyboard focus is gone
    // and no key or touch came since, apply the same rule by id. This covers a member whose view was already detached or
    // unregistered when the reload released leaving widgets, so neither the leaving return nor the rebuild restore ran.
    androidx.compose.runtime.LaunchedEffect(stacksNow) {
        val key = homeTab.heldHostMember() ?: return@LaunchedEffect
        val memberId = key.removePrefix("h:")
        val stillThere = stacksNow.elements.orEmpty().any { e ->
            (e["id"] as? kotlinx.serialization.json.JsonPrimitive)?.content == memberId ||
                (e["members"] as? kotlinx.serialization.json.JsonArray).orEmpty().any { m ->
                    ((m as? kotlinx.serialization.json.JsonObject)?.get("id") as? kotlinx.serialization.json.JsonPrimitive)?.content == memberId
                }
        }
        if (stillThere || memberId !in memberStacks) return@LaunchedEffect
        homeTab.clearHeldHostMember()
        val to = stackReturnFor(FocusReturn(key, homeTab.neighbours(key), removed = true))
        if (to.key != key) restoreFocusTo(to)
    }
    homeTab.stackMemberGone = { key ->
        val to = stackReturnFor(FocusReturn(key, homeTab.neighbours(key), removed = true))
        if (to.key != key) scope.launch { restoreFocusTo(to) }
    }
    /** Recheck 22 slice 8 (row 461): height of the temporary banner slot above the pager, in px (0 when none). */
    val restingHolder = remember { RestingCellsHolder() }
    // §1.4: the part of the system-gesture inset not already covered by safeDrawing padding.
    val density = androidx.compose.ui.platform.LocalDensity.current
    val gestureBottomPx = (WindowInsets.systemGestures.getBottom(density) - WindowInsets.navigationBars.getBottom(density)).coerceAtLeast(0).toFloat()
    LaunchedEffect(ui.load.notice) { ui.load.notice?.let { Toast.makeText(ctx, it.resolve(ctx), Toast.LENGTH_LONG).show(); vm.store.engine.consumeNotice() } }
    val toast = { msg: String -> Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show() }
    LaunchedEffect(menuOpen) { if (menuOpen) agentAction = withContext(Dispatchers.IO) { vm.store.agentDocsMenuAction() } }
    val runAgentUpdate = { confirmed: Boolean ->
        scope.launch {
            when (val o = withContext(Dispatchers.IO) { vm.store.updateAgentDocs(confirmed) }) {
                AgentDocs.Update.UPDATED -> agentSnack = true
                AgentDocs.Update.NEEDS_CONFIRM -> agentConfirm = true
                AgentDocs.Update.ADDED -> Unit
                // #262: Replace used to swallow FAILED; the toast says why and (for a hidden folder) how to fix it.
                AgentDocs.Update.FAILED, AgentDocs.Update.FAILED_HIDDEN ->
                    Toast.makeText(ctx, o.message()!!.resolve(ctx), Toast.LENGTH_LONG).show()
            }
        }
        Unit
    }
    val launchApp = { app: InstalledApp -> if (!vm.apps.launch(app)) toast(res.getString(R.string.open_failed, Labels.clean(app.label))) }

    val onOpen: (ResolvedItem) -> Unit = { r ->
        when (val item = r.item) {
            is FolderItem -> openFolder = r
            is ShortcutItem -> when {
                r.workDisabled -> toast(res.getString(R.string.work_disabled))
                !vm.apps.launch(item) -> toast(res.getString(R.string.shortcut_gone))
            }
            is AppItem -> when {
                r.workDisabled -> toast(res.getString(R.string.work_disabled))
                r.app == null -> toast(res.getString(R.string.not_installed))
                else -> launchApp(r.app)
            }
        }
    }

    val onLong: (ResolvedItem) -> Unit = { sheetFor = it }
    // §14 R4/R5: every way out of edit mode saves pending edits and drops empty pages in that write.
    val leaveEdit = { if (editing) { editing = false; vm.store.leaveEditMode() } }
    androidx.activity.compose.BackHandler(editing) { leaveEdit() }
    // §14 R3: a folder goes with one write and an Undo snackbar, no confirm dialog (sheet and TalkBack action alike).
    // #445: an icon gets the same `Removed "…" from home.` and Undo as a folder or a card (existing strings).
    // #443: focus goes to the next stop on the page once the icon is gone (see [FocusReturn.order]).
    val homeView = androidx.compose.ui.platform.LocalView.current
    // #492 item 4: [fromSheet] is the item sheet's Remove (the keyboard's, or a long-press's). With TalkBack on, the snackbar's live region
    // fires while the sheet's window is still closing and focus is moving, and TalkBack drops it (Claw: 3 of 3 silent on the A51). So
    // that line is not a live region there: it is said once, here, after the sheet's window has gone and focus has landed. The
    // TalkBack action and a touch (no sheet) keep the live region and say nothing else, as for a card (#457).
    fun removeItem(r: ResolvedItem, fromSheet: Boolean = false) {
        // #449: a dock item is a focus-return stop too (`d:<id>`): next dock item, else previous, else the #447 fallbacks.
        val dockKey = HomeTab.DOCK + r.item.id
        val key = if (ui.layout.dock.any { it.item.id == r.item.id }) dockKey else "i:" + r.item.id
        val back = if (homeTab.has(key)) homeTab.focusReturnFor(key).removing() else null
        val undo = Edits.undoRemove(vm.store.shownConfig(), r.item.id)
        vm.store.edit(Edit.Remove(r.item.id))
        val name = Labels.clean(r.title)
        val text = bidi(if (r.item is FolderItem) R.string.removed_folder else R.string.removed_element, name)
        val speak = fromSheet && undo != null && (ctx.getSystemService(android.content.Context.ACCESSIBILITY_SERVICE) as android.view.accessibility.AccessibilityManager).isEnabled
        val snack = undo?.let { UndoSnack(text, it, name, live = !speak) }
        if (snack != null) undoSnack = snack
        if (back != null || speak) scope.launch {
            if (back != null) restoreFocusTo(back)
            if (speak) {
                // The sheet's window is gone once the launcher has window focus again; then focus has had its frames to land.
                var waited = 0
                while (!homeView.hasWindowFocus() && waited++ < GONE_WAIT_FRAMES) withFrameNanos { }
                repeat(FOCUS_RESTORE_FRAMES) { withFrameNanos { } }
                if (undoSnack === snack) homeView.announceForAccessibility(text)
            }
        }
    }
    // §14 R8: Hide gets an Undo snackbar.
    val hideApp = { pkg: String, label: String ->
        vm.store.edit(Edit.Hide(pkg))
        undoSnack = UndoSnack(bidi(R.string.app_hidden, label), Edit.Unhide(pkg), label)
    }
    // #303 NW-6 ux.md §16.4, §16.7.1–§16.7.3: Remove (+ Undo with the device-local hold), Move to…, Resize… for widgets
    // and cards. Holds go on before the Remove write (ElementUndo); the window's release runs on the store's scope.
    val view = androidx.compose.ui.platform.LocalView.current
    val elementUndo = remember(widgets, consent) {
        val holds = listOfNotNull(
            widgets.bindings?.let { b -> object : ElementUndo.Hold {
                override fun hold(id: String) = b.hold(id); override fun restore(id: String) = b.restore(id); override fun release(id: String) = b.release(id)
                override fun holdToken(id: String) = b.holdToken(id); override fun release(id: String, token: Long) = b.release(id, token)
                override fun setAside(id: String) = b.setAside(id) } },
            consent?.let { cs -> object : ElementUndo.Hold {
                override fun hold(id: String) = cs.hold(id); override fun restore(id: String) = cs.restore(id); override fun release(id: String) = cs.release(id)
                override fun holdToken(id: String) = cs.holdToken(id); override fun release(id: String, token: Long) = cs.release(id, token)
                override fun setAside(id: String) = cs.setAside(id) } },
        )
        ElementUndo({ vm.store.shownConfig() }, { e -> vm.store.tryEdit(e) }, holds) { e, onKept, onUnkept -> vm.store.editKept(e, onKept, onUnkept) }
    }
    var elementSnack by remember { mutableStateOf<ElementSnack?>(null) }
    var memberSnack by remember { mutableStateOf<Pair<ElementUndo.RemovedMember, String>?>(null) }
    var elementNote by remember { mutableStateOf<ElementNote?>(null) }
    /** #314 GO follow-up: the Undo in flight is waiting on B5 / B6 ([ElementUndo.waitsOn]); shown until it finishes. */
    var undoWaiting by remember { mutableStateOf<String?>(null) }
    var elementMove by remember { mutableStateOf<Pair<String, String>?>(null) }     // id to name
    var elementResize by remember { mutableStateOf<Pair<String, String>?>(null) }
    val undoWindowMs = remember { ElementSnack.windowMs(ctx) }
    fun note(text: String) { elementNote = ElementNote(text); view.announceForAccessibility(text) }
    fun elementName(id: String) = ElementInfo.name(vm.store.shownConfig(), id, hostedAll.firstOrNull { it.id == id }?.label)
    fun pageName(pageId: String): String {
        val i = ui.layout.pages.indexOfFirst { it.id == pageId }
        return ui.layout.pages.getOrNull(i)?.let(PageList::title) ?: ResourceLocale.string(ctx, R.string.page_untitled, i + 1)
    }
    /**
     * #489: the Undo window of [snack] is over (the snackbar timed out, was dismissed, was replaced, or home went away): free its
     * held binding unless an Undo succeeded or is still writing ([ElementSnack.windowEnded], [ElementSnack.endUndo]). The window is
     * exactly the time the snackbar is on screen. It used to have a 10 s timer of its own on the store's scope that kept running
     * while the snackbar's own timeout was paused by focus on Undo or ✕, so a later Undo found the widget's id already deleted and
     * restored a `Tap to set up` placeholder. Runs on the store's scope (a binder call and a file write).
     */
    fun endUndoWindow(snack: ElementSnack) {
        if (!snack.windowEnded()) return
        elementWindowReleaseSeen?.invoke(snack.removed.id)
        vm.store.launch { elementUndo.release(snack.removed) }
    }
    // Home leaves the composition (the activity is recreated): its snackbar goes with it, so the window ends too.
    fun endMemberUndoWindow(pair: Pair<ElementUndo.RemovedMember, String>) {
        vm.store.launch { elementUndo.releaseMember(pair.first) }
    }
    fun removeStackMember(stackId: String, memberId: String, memberName: String) {
        homeTab.releaseHostFocus("h:" + memberId)
        vm.store.launch {
            val rm = elementUndo.removeMember(stackId, memberId) ?: return@launch
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                memberSnack?.let(::endMemberUndoWindow)
                memberSnack = rm to memberName
            }
        }
    }
    fun undoStackMember(pair: Pair<ElementUndo.RemovedMember, String>) {
        memberSnack = null
        vm.store.launch {
            val out = elementUndo.undoMember(pair.first)
            if (out != ElementUndo.MemberUndone.Restored) elementUndo.releaseMember(pair.first)
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                when (out) {
                    ElementUndo.MemberUndone.Restored -> {}
                    ElementUndo.MemberUndone.Back -> note(bidi(R.string.undo_element_back, pair.second))
                    ElementUndo.MemberUndone.Unavailable -> note(bidi(R.string.undo_element_no_room, pair.second))
                }
            }
        }
    }
    DisposableEffect(Unit) { onDispose { elementSnack?.let(::endUndoWindow); memberSnack?.let(::endMemberUndoWindow) } }
    /**
     * #449: a Remove from the card or hosted sheet is in flight. Its close does not restore focus yet; the result does:
     * removed (or already gone) marks the stop removed, any other failure leaves it, so focus stays on the item.
     */
    var sheetRemovePending by remember { mutableStateOf(false) }
    /** [key]: the stop to move focus away from when Remove came from a custom action on it (a sheet's own close restores focus). */
    /** Archimedes ruling (#474): a removed stack is named by its active member everywhere it can be removed (activeLabel rule). */
    /** Last active-member name seen for a stack, so a drag note can still name it if the stack left the config. */
    val stackNames = remember { mutableMapOf<String, String>() }
    val stackNameConfig = vm.store.shownConfig()
    androidx.compose.runtime.SideEffect {
        val held = dev.nasawa.configlauncher.config.Elements.allIds(stackNameConfig)
        // Drop a remembered name only when that id is now held by something that is not a stack.
        val stacks = stackNameConfig.elements.orEmpty().filter {
            (it["type"] as? kotlinx.serialization.json.JsonPrimitive)?.content == "widgetStack"
        }.mapNotNull { (it["id"] as? kotlinx.serialization.json.JsonPrimitive)?.content }.toSet()
        stackNames.keys.retainAll { it !in held || it in stacks }
    }
    fun removedName(id: String): String {
        val c = vm.store.shownConfig()
        val E = dev.nasawa.configlauncher.config.Elements
        val page = c.elements.orEmpty().firstOrNull {
            (it["id"] as? kotlinx.serialization.json.JsonPrimitive)?.content == id && (it["type"] as? kotlinx.serialization.json.JsonPrimitive)?.content == "widgetStack"
        }?.let(E::placement)?.page
        val stack = page?.let { pg ->
            WidgetStackUi.stacks(c, consent?.report(c).orEmpty(), widgets.tiles(c), pg, activeFor = vm.stackSelection::active).firstOrNull { it.id == id }
        }
        if (stack != null) {
            val label = WidgetStackUi.activeLabel(stack.active, stack.id, ctx.getString(R.string.stack_member_not_installed))
            stackNames[id] = label
            return label
        }
        // Grace #564: a remembered stack name is only for an id that has left the config. If something else now holds
        // the id (a card that reused it), name that element instead.
        val held = dev.nasawa.configlauncher.config.Elements.allIds(c)
        if (id in held) { stackNames.remove(id); return elementName(id) }
        return stackNames[id] ?: elementName(id)
    }

    fun removeElement(id: String, key: String? = null, fromSheet: Boolean = false) {
        val name = removedName(id)
        val back = key?.takeIf { homeTab.has(it) }?.let { homeTab.focusReturnFor(it).removing() }
        if (fromSheet) sheetRemovePending = true
        // #478: a hosted widget's own views must not hold focus when the write removes it (see HomeTab.releaseHostFocus).
        val releasedFocus = homeTab.releaseHostFocus("h:" + id)
        vm.store.launch {
            val wasThere = ElementEdits.index(vm.store.shownConfig(), id) >= 0
            val removed = if (wasThere && !ElementRemoveFailure.failNext) elementUndo.remove(id) else null
            if (fromSheet) kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                // Removed, or already gone: a removal. Otherwise the write failed and the item stays: keep focus on it.
                if (removed != null || !wasThere) focusReturn = focusReturn?.removing()
                sheetRemovePending = false
            }
            if (removed == null) {
                // #479: the write failed (or the item was already gone) and [releaseHostFocus] had taken focus off the widget:
                // put it back on the widget (the sheet's own close does that for the sheet path), or on a neighbour if it is gone.
                val again = if (wasThere) key?.let { homeTab.focusReturnFor(it) } else back
                if (!fromSheet && releasedFocus && again != null) kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { scope.launch { restoreFocusTo(again) } }
                return@launch
            }
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                if (back != null) scope.launch { restoreFocusTo(back) }
                // Recheck 24 group 5 (N): removing a whole stack says the stack was removed.
                val isStack = (removed.element["type"] as? kotlinx.serialization.json.JsonPrimitive)?.content == "widgetStack"
                val snack = ElementSnack(removed, name, if (isStack) bidi(R.string.removed_widget_stack, name) else bidi(R.string.removed_element, name))
                // A snackbar this one replaces can no longer be undone: its window ends now (#489).
                elementSnack?.let(::endUndoWindow)
                elementSnack = snack
                // #457: the snackbar's polite live region reads `Removed "…" from home.`, as it does for an icon, a folder or a dock item; no second, different announcement.
                // #489: the window ends with the snackbar (see [endUndoWindow]), never on a clock of its own.
            }
        }
    }
    fun undoElement(snack: ElementSnack) {
        elementSnack = null
        snack.beginUndo()
        val waiting = scope.launch {
            vm.store.engine.state.first(ElementUndo::waitsOn)
            val t = bidi(R.string.undo_element_waiting, snack.name)
            undoWaiting = t; view.announceForAccessibility(t)
        }
        vm.store.launch {
            val out = try { elementUndo.undo(snack.removed) }
                finally { kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable + kotlinx.coroutines.Dispatchers.Main) { waiting.cancel(); undoWaiting = null } }
            val restored = out is ElementUndo.Undone.Same || out is ElementUndo.Undone.Moved
            // The window may have ended while the Undo waited for its write: release now unless it was kept.
            if (snack.endUndo(restored)) { elementWindowReleaseSeen?.invoke(snack.removed.id); elementUndo.release(snack.removed) }
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                when (out) {
                    ElementUndo.Undone.Same -> {
                        // #469 nit 1: the card is back on this page: TalkBack (or the keyboard) goes to it, not to the top bar.
                        val id = snack.removed.id
                        scope.launch { restoreFocusTo(FocusReturn("l:$id", listOf("s:$id", "t:$id", "h:$id"), arriving = true)) }
                    }
                    is ElementUndo.Undone.Moved -> { note(bidi(R.string.undo_element_moved, snack.name, pageName(out.pageId))) }
                    ElementUndo.Undone.Back -> note(bidi(R.string.undo_element_back, snack.name))
                    ElementUndo.Undone.NoRoom -> note(bidi(R.string.undo_element_no_room, snack.name))
                }
            }
        }
    }
    /** The page (id) holding grid item or element [id] now, or null (the dock, or gone). */
    fun homePageOf(id: String): String? = vm.store.shownConfig().let { c ->
        c.pages.firstOrNull { p -> p.items.any { it.id == id } }?.id
            ?: ElementEdits.element(c, id)?.let(dev.nasawa.configlauncher.config.Elements::placement)?.page
    }
    fun moveElement(id: String, key: String? = null) {
        if (ElementInfo.pagesWithRoom(vm.store.shownConfig(), id).isEmpty()) note(res.getString(R.string.move_element_no_room_any))
        else { key?.let { focusReturn = homeTab.focusReturnFor(it) }; elementMove = id to removedName(id) }
    }
    fun writeMove(id: String, name: String, pageId: String, x: Int, y: Int) {
        vm.store.launch {
            if (!vm.store.tryEdit(Edit.MoveElement(id, pageId, x, y)))
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { note(res.getString(R.string.move_element_taken, name)) }
        }
    }
    /** #304: a handle release; one write of `w`/`h` (and `x`/`y` for a start or top handle). Taken by then → no write. */
    fun writeResize(id: String, name: String, r: ResizeMath.Rect) {
        vm.store.launch {
            if (!vm.store.tryEdit(Edit.ResizeElement(id, r.w, r.h, r.x, r.y)))
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { note(res.getString(R.string.resize_element_taken, name)) }
        }
    }
    val elementActions: (String, ElementKind) -> List<CustomAccessibilityAction> = { id, kind ->
        val noRoom = ElementInfo.pagesWithRoom(ui.load.config, id).isEmpty()
        // Recheck 23 group 5 (Claw D): a stack's stop is s:<id>, whatever its active member is. With the member's key the
        // return found no stop, so after TalkBack's Remove from home focus fell to the folder or the page label.
        val key = if (homeTab.has("s:$id")) "s:$id" else when (kind) { ElementKind.LIVE_CARD -> "l:$id"; ElementKind.APP_WIDGET -> "h:$id"; ElementKind.CONSENT_TILE -> "t:$id" }
        ElementActionList.of(kind).map { a ->
            when (a) {
                ElementAction.RESIZE -> CustomAccessibilityAction(res.getString(R.string.action_resize)) { focusReturn = homeTab.focusReturnFor(key); elementResize = id to removedName(id); true }
                ElementAction.MOVE_TO -> CustomAccessibilityAction(res.getString(if (noRoom) R.string.a11y_move_to_no_room else R.string.a11y_move_to)) { moveElement(id, key); true }
                ElementAction.REMOVE -> CustomAccessibilityAction(res.getString(R.string.action_remove_home)) { removeElement(id, key); true }
            }
        }
    }
    /**
     * #460 (§16.4): the item sheet's `Resize`. With a keyboard or TalkBack it opens the Width/Height stepper sheet (the
     * `Resize…` custom action's); by touch it enters edit mode with the element selected and its handles showing.
     */
    fun resizeFromSheet(id: String, assisted: Boolean) {
        if (assisted) elementResize = id to removedName(id) else { editing = true; selectedElement = id }
    }
    // §4.1 30 s idle exit. #313 nit 1: paused while the picker or an edit sheet/dialog is up, or a handle is held;
    // closing it starts a fresh 30 s (the key changes). One timer (a stale duplicate left edit mode without saving).
    // #315 GO follow-up: also while a bind flow is running (Android's bind dialog or the widget's setup screen is up).
    val editPaused = EditIdle.paused(pickerOpen, hostedSheet != null, widgetSheet != null, stackSheet != null, sheetFor != null, moveFor != null,
        elementMove != null, elementResize != null, homeMenu, resizingElement, EditIdle.bindUp(bindPending))
    // #469 nit 3: a key press in edit mode (Tab, Shift+Tab, arrows) is activity: it restarts the idle window.
    var editKeyTick by remember { mutableStateOf(0) }
    LaunchedEffect(editing, ui.load.config, editPaused, editKeyTick) {
        if (editing && !editPaused) { kotlinx.coroutines.delay(EditIdle.MS); if (drag.dragged == null) leaveEdit() }
    }
    // ux.md §12: drag-free editing through TalkBack custom actions, one write each.
    val a11y: (ResolvedItem, TilePlace) -> List<CustomAccessibilityAction> = { r, place ->
        val pkg = (r.item as? AppItem)?.packageName
        TileActions.of(place, dockFull = ui.layout.dock.size >= Edits.MAX_DOCK, canHide = pkg != null).map { a ->
            when (a) {
                TileAction.MOVE_TO -> CustomAccessibilityAction(res.getString(R.string.a11y_move_to)) { if (homeTab.has("i:" + r.item.id)) focusReturn = homeTab.focusReturnFor("i:" + r.item.id); moveFor = r; true }
                TileAction.MOVE_TO_DOCK -> CustomAccessibilityAction(res.getString(R.string.a11y_move_to_dock)) { vm.store.edit(Edit.MoveToDock(r.item.id, Int.MAX_VALUE)); true }
                TileAction.REMOVE -> CustomAccessibilityAction(res.getString(R.string.action_remove_home)) { removeItem(r); true }
                TileAction.HIDE -> CustomAccessibilityAction(res.getString(R.string.action_hide)) { hideApp(pkg!!, Labels.clean(r.app?.label ?: r.title)); true }
            }
        }
    }

    val winConfig = androidx.compose.ui.platform.LocalConfiguration.current
    // §1.5 Foldables: a separating hinge puts home in one half, laid out as if that half were the window.
    val fold = rememberFoldSplit()
    val foldDensity = androidx.compose.ui.platform.LocalDensity.current
    val book = fold as? FoldSplit.Book
    val tabletop = fold as? FoldSplit.Tabletop
    val winW = book?.let { with(foldDensity) { it.startPx.toDp().value } } ?: winConfig.screenWidthDp.toFloat()
    val winH = winConfig.screenHeightDp.toFloat()
    // Tabletop: the dock is a bottom bar in the bottom half, never a rail.
    val useRail = tabletop == null && HomeGeometry.useRail(winW, winH)
    val widthClass = HomeGeometry.widthClass(winW)
    drag.dockVertical = useRail
    // §1.5 RTL (#187): drop math mirrors columns and the bottom dock; the rail itself is placed by the Row.
    drag.rtl = androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl

    val pages = ui.layout.pages
    // #188: kept by page id across recreation (rotate/fold/resize) and reloads, not by index.
    // #214: remembered here, above the rail / bottom-dock branch. HomeBody has two call sites, and saved state is
    // keyed by composition position, so a pager remembered inside it lost its page whenever useRail flipped.
    val pager = rememberPagerById(pages.map { it.id })
    homeTab.currentPage = { pages.getOrNull(pager.currentPage)?.id }
    /**
     * #535 item 1: `Allow` turns the consent tile (`t:<id>`) into the live card (`l:<id>`), so the stop the prompt was opened
     * from is gone and focus went on to a neighbouring card, which then kept a keyboard-style outline in touch mode. The
     * approved card is the same widget, so focus goes back to it (waiting for it to arrive, as an Undo does). A prompt closed
     * any other way leaves the tile there, and a removed widget has neither stop, so both keep the usual rules.
     */
    fun afterConsent(fr: FocusReturn): FocusReturn {
        // Recheck 22 slice 1: an allowed card goes to its live card even while its tile is still attached.
        // Grace #558 N1: "allowed" is what `Allow` itself returned, recorded for this restore, not a second read of the
        // consent state, which checks the card against the config the screen has loaded and can disagree with the engine's
        // config if a file poll changed the card in between. Used once.
        val allowed = fr.key.startsWith("t:") && allowedByPrompt == fr.key.removePrefix("t:")
        allowedByPrompt = null
        return afterConsentReturn(fr, homeTab.holder(fr.key).attached, allowed)
    }
    // #439/#443: a sheet, detail page, prompt, or Move/Resize dialog closing returns focus to the stop that opened it.
    val focusOpen = focusReturn != null && (widgetSheet != null || hostedSheet != null || stackSheet != null || detailFor != null || consentOpen != null ||
        elementMove != null || elementResize != null || moveFor != null || sheetRemovePending)
    LaunchedEffect(focusOpen) {
        val was = focusWasOpen
        focusWasOpen = focusOpen
        val fr = focusReturn
        if (!was || focusOpen || fr == null) return@LaunchedEffect
        focusReturn = null
        restoreFocusTo(afterConsent(fr))
    }
    // Grace #558 N1: a prompt that closes with no captured return (opened from the review list) restores nothing, so the
    // recorded Allow result is dropped once the prompt is gone rather than left for a later sheet close.
    LaunchedEffect(consentOpen, focusReturn) { if (consentOpen == null && focusReturn == null) allowedByPrompt = null }
    // #302: show the page the picker placed the widget on, once that page is in the pager.
    LaunchedEffect(pages, pickedPage) {
        val i = pages.indexOfFirst { it.id == pickedPage }.takeIf { it >= 0 } ?: return@LaunchedEffect
        // #329: scroll before clearing; clearing first restarted this effect and cancelled the scroll it had just begun.
        if (i < pager.pageCount && i != pager.currentPage) pager.animateScrollToPage(i)
        pickedPage = null
    }
    // #329 ux.md §4.2 `+ Page`: an empty page after the current one (nothing written yet), then go there (a jump with
    // reduced motion), announced as `Page N of M`. At 20 pages: `home_full`, nothing added.
    val addPageAfter = { after: String? ->
        val id = vm.store.addPage(after)
        if (id == null) note(res.getString(R.string.home_full)) else addedPage = id
        id != null
    }
    val addPage = { addPageAfter(pages.getOrNull(pager.settledPage)?.id); Unit }
    // #328 ux.md §4.2: a dragged item held 600 ms at the window's start/end edge turns to the previous/next page (a jump
    // with reduced motion) and keeps turning while held. Past the last page it adds one empty page there (the `+ Page`
    // draft: nothing written until the drop lands on it); on that new page it stops, as at the first page or at 20.
    drag.onEdgeHold = { dir ->
        val at = pager.targetPage // where a turn still animating is going
        val to = at + dir
        when {
            to < 0 -> false
            to < pages.size -> { scope.launch { if (ReducedMotion.on(ctx)) pager.scrollToPage(to) else pager.animateScrollToPage(to) }; true }
            vm.store.drafts.value.any { it.id == pages.getOrNull(at)?.id } -> false // already on a new empty page
            else -> { addPageAfter(pages.getOrNull(at)?.id); false }
        }
    }
    // #328: after a turn, the cell under a resting finger is on the new page.
    LaunchedEffect(pager) { androidx.compose.runtime.snapshotFlow { pager.settledPage }.collect { drag.refreshTarget() } }
    // #479: a page turn (swipe, jump or animation) takes pages out of the tree. A bound widget's view that still holds focus
    // when its page leaves makes the platform move focus mid-detach (LayoutNode should be attached to an owner), so every
    // widget's focus is released as soon as a turn starts; focus comes back through the usual page-label restore.
    LaunchedEffect(pager) {
        androidx.compose.runtime.snapshotFlow { pager.isScrollInProgress || pager.targetPage != pager.settledPage || pager.currentPage != pager.settledPage }
            .collect { turning -> if (turning) homeTab.releaseAllHostFocus() }
    }
    // #369 RW-9: what the fetch scheduler needs to know. Home started is the lifecycle; the page is the one that has settled; covered is the drawer or any sheet.
    androidx.lifecycle.compose.LifecycleStartEffect(vm) {
        vm.refreshGates.start(); vm.refreshSources()
        // Grace #554 N1: leaving the app ends the post-Allow first-pin expectation, so no sheet pops on a later refresh.
        onStopOrDispose { vm.refreshGates.stop(); vm.certPinPrompts.onLeftApp() }
    }
    LaunchedEffect(pager.settledPage, pages) { vm.refreshGates.setPage(pages.getOrNull(pager.settledPage)?.id) }
    val httpPromptShowing = vm.httpSecretPrompts.current.collectAsStateWithLifecycle().value != null
    val certPromptShowing = vm.certPinPrompts.current.collectAsStateWithLifecycle().value != null
    val covered = drawerOpen || widgetSheet != null || hostedSheet != null || stackSheet != null || drawerSheet != null || hiddenSheet || titleBarSheet || pageList || warningsOpen || reviewOpen ||
        consentOpen != null || sheetFor != null || menuOpen || homeMenu || pickerOpen || detailFor != null || httpPromptShowing || certPromptShowing
    LaunchedEffect(covered) { vm.refreshGates.setCovered(covered) }
    // `+ Page` pages exist only in edit mode: whatever ends it (or a recreate that starts outside it) drops the unwritten ones.
    LaunchedEffect(editing) { if (!editing) vm.store.drafts.value = emptyList() }
    LaunchedEffect(pages, addedPage) {
        val i = pages.indexOfFirst { it.id == addedPage }.takeIf { it >= 0 } ?: return@LaunchedEffect
        // Scroll first: clearing [addedPage] restarts this effect, which would cancel a scroll still running.
        if (i < pager.pageCount && i != pager.currentPage) { if (ReducedMotion.on(ctx)) pager.scrollToPage(i) else pager.animateScrollToPage(i) }
        // The page dots announce `Page N of M` themselves (polite live region); they only appear at 2 pages, so say it then.
        // #436: digits follow the resolved resource (#431), so the English fallback says `Page 1 of 2` in Latin digits.
        if (pages.size == 2) view.announceForAccessibility(ResourceLocale.string(ctx, R.string.page_of, i + 1, pages.size))
        addedPage = null
    }
    val addPageSaid = stringResource(R.string.edit_add_page_a11y)
    // §1.5: a posture change cancels a drag with nothing written (the layout under the finger moved).
    LaunchedEffect(fold) { if (drag.dragged != null) drag.cancel() }
    // ux.md §1 / §14 R4: Home on home leaves edit mode (saving first), closes drawer and folder, goes to page 1.
    LaunchedEffect(Unit) {
        vm.homePresses.collect {
            leaveEdit(); drawerOpen = false; openFolder = null; hiddenSheet = false
            sheetFor = null; homeMenu = false; drawerSheet = null
            if (pager.pageCount > 0) pager.animateScrollToPage(0)
        }
    }

    HomeThemed(themeDark) {
        // Transparent over the system wallpaper (theme windowShowWallpaper, #58).
        Surface(Modifier.fillMaxSize(), color = Color.Transparent) {
            // §1.5: measure Apps/Done at the current font scale and locale; grow the rail past 80 dp when needed.
            val density = androidx.compose.ui.platform.LocalDensity.current
            val headMeasurer = androidx.compose.ui.text.rememberTextMeasurer()
            val headStyle = MaterialTheme.typography.labelLarge
            val appsLabel = stringResource(R.string.apps)
            val doneLabel = stringResource(R.string.done)
            val headLabelWidthDp = run {
                val appsW = headMeasurer.measure(appsLabel, headStyle, maxLines = 1, softWrap = false).size.width
                val doneW = headMeasurer.measure(doneLabel, headStyle, maxLines = 1, softWrap = false).size.width
                val textDp = with(density) { maxOf(appsW, doneW).toDp().value }
                // Label backdrop adds 6 dp a side around the text inside the button.
                textDp + if (backdrop) 12f else 0f
            }
            // #482: the chrome width is worked out inside HomeBody from the measured page column (the pager slot), not here
            // from screenWidthDp less the insets and the rail, which drifted from the grid by the bars and cutout.

            // Book: the start half only; the window otherwise. Tabletop splits inside HomeBody.
            val rootMod = (if (book != null) Modifier.fillMaxHeight().width(with(density) { book.startPx.toDp() }) else Modifier.fillMaxSize())
                .windowInsetsPadding(homeDrawingInsets).onPreviewKeyEvent { if (editing) editKeyTick++; false }.swipeUpToOpen(
                // §1.4: off in edit mode and while dragging; the bottom system-gesture strip belongs to the system.
                // Insets are safeDrawing without the keyboard (§1.5, #454); the gesture strip is still nav-bar-relative.
                { !editing && drag.dragged == null && !drawerOpen }, { gestureBottomPx }) { drawerOpen = true }
            // Local body so the rail Row and the bottom-dock Column share the same chrome.
            @Composable
            fun HomeBody(mod: Modifier, railHead: Boolean) {
                homeTab.rail = railHead
                homeTab.hasDock = ui.layout.dock.isNotEmpty()
            // Measure the page column (window − rail after safeDrawing) so title-bar padding
            // keys off the laid-out height, not Configuration.screenHeightDp (Pragma #201).
            BoxWithConstraints(mod) {
            // Unbounded maxHeight is Dp.Infinity; treat as short so title-bar pad still absorbs.
            // Tabletop: everything down to the grid ends at the hinge (root sits below the safeDrawing top inset).
            val topInsetPx = homeDrawingInsets.getTop(density)
            val topHalf = tabletop?.let { with(density) { (it.hingeTopPx - topInsetPx).coerceAtLeast(0).toDp() } }
            val pageColH = topHalf?.value ?: maxHeight.value.let { if (it.isFinite()) it else 0f }
            // #482: the page column's measured width is the pager slot's width (the pager fills it), so the chrome is exactly as wide
            // as the grid (columns x the grid's cell pitch). Compact keeps the full width (null).
            val chromeContent = HomeGeometry.chromeWidthDp(maxWidth.value.let { if (it.isFinite()) it else 0f }, ui.layout.grid.columns, widthClass)
            // #480: in landscape (the rail) the snackbars overlay the bottom of the page column instead of taking height from
            // it, so the grid's cells keep their size while one is up and nothing in the grid is clipped or re-created when it leaves.
            Box(Modifier.fillMaxSize()) {
            // #481: the landscape overlay is a sibling of the page column, outside the page column's traversal group (1),
            // so the snackbars' own group (3) is sorted with the rail head (0), the page column (1) and the rail dock (2):
            // right after the dock. Inside the group they would be read with the page, before the dock.
            val snackbars: @Composable () -> Unit = {
                // #481: one TalkBack traversal group right after the dock (2), matching the Tab order: the message, Undo, then ×.
                ContentWidthBox(chromeContent, Modifier.homeTraversalGroup(HOME_SNACKBAR_TRAVERSAL)) {
                    ui.load.merge?.let { m ->
                        MergeSnackbar(m, onUndo = { vm.store.undoMerge() }.takeIf { m.undo && ui.load.mergeUndo },
                            onDismiss = { vm.store.engine.dismissMergeUndo() })
                    }
                    if (agentSnack) AgentDocsSnackbar { agentSnack = false }
                    cards.SnackbarHost()
                    changedSnack?.let { t ->
                        // #142: Allow was refused because the card changed while the sheet was open. Polite live region (TalkBack).
                        LaunchedEffect(t) { kotlinx.coroutines.delay(SHORT_SNACK_MS); if (changedSnack == t) changedSnack = null }
                        // Over the review list or detail page when one is open (they're full-screen dialogs), else here.
                        if (!reviewOpen && detailFor == null) Snackbar(Modifier.padding(8.dp).semantics { liveRegion = LiveRegionMode.Polite }) { Text(t) }
                    }
                    consentSnacks.forHome(detailFor, reviewOpen)?.let { ConsentSnackbar(it, consentSnacks::undo, Modifier.padding(8.dp)) }
                    elementNote?.let { n ->
                        LaunchedEffect(n) { kotlinx.coroutines.delay(SHORT_SNACK_MS); if (elementNote == n) elementNote = null }
                        Snackbar(Modifier.padding(8.dp)) { Text(n.text) }
                    }
                    undoWaiting?.let { t -> Snackbar(Modifier.padding(8.dp).semantics { liveRegion = LiveRegionMode.Polite }) { Text(t) } }
                    elementSnack?.let { u ->
                        ElementUndoSnackbar(u, undoWindowMs, tab = homeTab, onUndo = { homeTab.snackUndone = true; undoElement(u) },
                            onDismiss = { if (elementSnack == u) { elementSnack = null; endUndoWindow(u) } })
                    }
                    memberSnack?.let { ms ->
                        MemberUndoSnackbar(
                            key = ms,
                            text = bidi(R.string.removed_stack_member, ms.second),
                            windowMs = undoWindowMs,
                            tab = homeTab,
                            onUndo = { homeTab.snackUndone = true; undoStackMember(ms) },
                            onDismiss = { if (memberSnack == ms) { memberSnack = null; endMemberUndoWindow(ms) } },
                        )
                    }
                    undoSnack?.let { u ->
                        UndoSnackbar(u, tab = homeTab, onUndo = {
                            undoSnack = null
                            // #448: Undo pressed from the snackbar: focus goes to the restored item, not on to Apps.
                            val undoFromSnack = homeTab.snackShown
                            homeTab.snackUndone = true
                            // Restore only fails when home has no room left; say so instead of doing nothing (Grace, #70).
                            // #469 item 4: Undo reads the file as it is now (after a reload too). Already-back is the
                            // existing path and changes nothing; otherwise Restore applies to this file, never rewriting others.
                            val cfg = vm.store.shownConfig()
                            val undo = u.undo
                            when {
                                undo !is Edit.Restore || Edits.apply(cfg, undo).applied -> vm.store.edit(undo)
                                cfg.allItems().none { it.id == undo.item.id } -> toast(res.getString(R.string.undo_no_room, u.label))
                                else -> note(bidi(R.string.undo_element_back, u.label))
                            }
                            val r = undo as? Edit.Restore
                            if (undoFromSnack && r != null) {
                                val k = if (r.dockIndex != null) HomeTab.DOCK + r.item.id else "i:" + r.item.id
                                scope.launch { restoreFocusTo(FocusReturn(k, if (r.dockIndex != null) emptyList() else listOf("i:" + r.item.id), arriving = true)) }
                            }
                        }, onDismiss = { if (undoSnack == u) undoSnack = null })
                    }
                }
            }
            Column(if (railHead) Modifier.fillMaxSize().homeTraversalGroup(HOME_PAGER_TRAVERSAL) else Modifier.fillMaxSize()) {
            // Same structure in every posture (only modifiers change), so saved state keeps its keys.
            Column(if (topHalf != null) Modifier.fillMaxWidth().height(topHalf) else Modifier.fillMaxWidth().weight(1f)) {
                // #75: the edit bar takes the top row's place at the same height, so the grid doesn't jump under the finger.
                // §1.5 rail: Apps/Done and ⋮ move onto the rail head; the source note and "Editing layout" are omitted.
                if (!railHead) Box(Modifier.fillMaxWidth().height(48.dp).homeTraversalGroup(HOME_TOP_BAR_TRAVERSAL), contentAlignment = Alignment.CenterStart) {
                if (editing) Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    // #182: on the wallpaper like Done, so white with the label shadow (and the scrim with Label backdrop on).
                    Box(Modifier.weight(1f)) { WallpaperText(stringResource(R.string.editing_layout), backdrop) }
                    WallpaperTextButton({ pickerOpen = true }, backdrop, homeTab.topStop()) { Text(stringResource(R.string.action_add_widget)) }
                    WallpaperTextButton(addPage, backdrop, Modifier.semantics { contentDescription = addPageSaid }) { Text(stringResource(R.string.edit_add_page)) }
                    WallpaperTextButton(leaveEdit, backdrop, homeTab.headLastStop()) { Text(stringResource(R.string.done)) }
                } else Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    // #217: hidden by `Show config location`, but always back while the source needs attention (any banner issue).
                    if (showSource || ui.load.issue != null)
                        Text(if (ui.load.reconnectable) stringResource(R.string.source_folder, ui.load.sourceName.removePrefix("Folder: ")) else stringResource(R.string.source_app_storage), style = MaterialTheme.typography.labelSmall, color = Color.Gray, modifier = Modifier.weight(1f))
                    else Spacer(Modifier.weight(1f))
                    // §1.4: the Apps button is the tap path (hint "open app list"); hidden in edit mode.
                    val hint = stringResource(R.string.a11y_open_drawer_hint)
                    WallpaperTextButton({ drawerOpen = true }, backdrop, homeTab.topStop().semantics { onClick(label = hint) { drawerOpen = true; true } }) { Text(stringResource(R.string.apps)) }
                    Box {
                        // §17.4: a ⋮ icon by itself only gets a dot, never a number.
                        val dotSaid = stringResource(R.string.menu_dot_a11y)
                        val more = stringResource(R.string.drawer_menu)
                        WallpaperTextButton({ menuOpen = true }, backdrop, Modifier.then(homeTab.headLastStop()).semantics { contentDescription = more }) {
                            BadgedBox(badge = { if (reviewCount > 0) Badge(Modifier.semantics { contentDescription = dotSaid }) }) { Text("⋮", Modifier.clearAndSetSemantics { }) }
                        }
                        DropdownMenu(menuOpen, { menuOpen = false }) {
                            // #79: on/off and slot preset; hidden when the file's title bar is one this version can't show.
                            if (TitleBarEdits.state(ui.load.config) != TitleBarEdits.State.Unavailable)
                                DropdownMenuItem({ Text(stringResource(R.string.titlebar_title)) }, { menuOpen = false; titleBarSheet = true })
                            DropdownMenuItem({ Text(stringResource(R.string.menu_config_folder)) }, { menuOpen = false; folderInfo = vm.store.engine.source.location ?: "" })
                            DropdownMenuItem({ Text(stringResource(R.string.menu_pick_folder)) }, { menuOpen = false; moving = true; pickFolder.launch(null) })
                            DropdownMenuItem({ Text(stringResource(R.string.menu_use_phone_storage)) }, { menuOpen = false; vm.store.useAppStorage() })
                            DropdownMenuItem({ Text(stringResource(R.string.menu_label_backdrop)) }, {
                                backdrop = !backdrop; vm.store.prefs.labelBackdrop = backdrop
                            }, trailingIcon = { Checkbox(backdrop, null) })
                            DropdownMenuItem({ Text(stringResource(R.string.menu_show_source)) }, {
                                showSource = !showSource; vm.store.prefs.showSource = showSource
                            }, Modifier.semantics { role = Role.Checkbox; toggleableState = androidx.compose.ui.state.ToggleableState(showSource) },
                                trailingIcon = { Checkbox(showSource, null) })
                            DropdownMenuItem({ Text(stringResource(R.string.menu_ask_before_merging)) }, {
                                askMerge = !askMerge; vm.store.setAskBeforeMerging(askMerge)
                            }, trailingIcon = { Checkbox(askMerge, null) })
                            DropdownMenuItem({ Text(stringResource(R.string.menu_open_keyboard)) }, {
                                keyboardOnOpen = !keyboardOnOpen; vm.store.prefs.drawerKeyboard = keyboardOnOpen
                            }, trailingIcon = { Checkbox(keyboardOnOpen, null) })
                            // #72: apps.json exists only in folder mode; the toggle rewrites it silently.
                            if (ui.load.reconnectable) {
                                val label = stringResource(R.string.menu_include_hidden_apps)
                                val spoken = label + ". " + stringResource(R.string.menu_include_hidden_apps_desc)
                                DropdownMenuItem({ Text(label) }, {
                                    includeHidden = !includeHidden; vm.store.setIncludeHiddenApps(includeHidden)
                                }, Modifier.semantics {
                                    // TalkBack: label, Pragma's description, and the checked state.
                                    contentDescription = spoken
                                    toggleableState = androidx.compose.ui.state.ToggleableState(includeHidden)
                                }, trailingIcon = { Checkbox(includeHidden, null) })
                            }
                            // ux.md §7.1: setting + action, folder mode only (no Settings screen yet, §14 R10).
                            if (agentAction != null) {
                                DropdownMenuItem({ Text(stringResource(R.string.menu_agent_docs)) }, {
                                    agentDocs = !agentDocs; vm.store.prefs.agentDocs = agentDocs
                                }, trailingIcon = { Checkbox(agentDocs, null) })
                                DropdownMenuItem({ Text(stringResource(if (agentAction == AgentDocs.MenuAction.ADD) R.string.agent_docs_add else R.string.agent_docs_update)) },
                                    { menuOpen = false; runAgentUpdate(false) })
                            }
                            // §17.4: `Widget permissions`, or `Review cards · N` while some wait (R10 interim ⋮ item).
                            if (consent != null) DropdownMenuItem({ Text(if (reviewCount > 0) localQuantity(R.plurals.menu_widgets_review, reviewCount) else stringResource(R.string.review_title)) },
                                { menuOpen = false; reviewOpen = true })
                            DropdownMenuItem({ Text(stringResource(R.string.menu_reload)) }, { menuOpen = false; vm.store.pollNow() })
                            if (!isHome) DropdownMenuItem({ Text(stringResource(R.string.home_role_button)) }, { menuOpen = false; becomeHome() })
                            // #255 / ux.md §14 R11: version only in the ⋮ menu is fine.
                            DropdownMenuItem({ Text(stringResource(R.string.menu_version, appVersionName)) }, { menuOpen = false })
                        }
                    }
                }
                }
                // The banner slot. The collapsed count chip isn't here: it goes in the §6.1 notice row with the page label
                // (#173 L1, #175), so the banners keep the full width and the chip costs no grid height.
                // §1.5: banner / notice / title are content-width centred in the page column (window − rail).
                val b9 = ConsentUi.B9.visible(reviewCount, b9DismissedAt, otherBanner = ui.load.conflict || ui.load.issue != null)
                val countChip = !b9 && reviewCount > 0
                // Recheck 22 slice 8 (row 461): the banner slot's height, so cards can tell their resting size while a
                // temporary banner (needs-OK, conflict or issue) squeezes the grid.
                ContentWidthBox(chromeContent, Modifier.onSizeChanged { restingHolder.bannerSlotPx = it.height }) {
                    if (ui.load.conflict) ConflictBanner(ui.load.pendingEdits, onUseFile = vm.store::useFile, onKeepMine = vm.store::keepMine)
                    // B9 is the lowest-priority notice: only when no other banner is up. `×` collapses it to the chip.
                    // #469: Review and × are Tab stops (HomeTab); × pressed from the keyboard hands focus on to the page.
                    if (b9) B9Banner(reviewCount, onReview = { homeTab.bannerReviewOpened(); b9DismissedAt = reviewCount; reviewOpen = true },
                        onDismiss = { homeTab.bannerDismissed(); b9DismissedAt = reviewCount }, tab = homeTab)
                    ui.load.issue?.let { IssueBanner(it, ui.load.reconnectable, kept = BannerNotes.keptTemps(it, keptTemps), locate = vm.store.engine::locateErrors, onReconnect = { moving = false; pickFolder.launch(null) }, onCreate = vm.store::createFromCurrentLayout, onUseAppStorage = { vm.store.useAppStorage() }, onRetry = vm.store::retrySave) }
                }
                pages.getOrNull(pager.currentPage).let { p ->
                    drag.currentPageId = p?.id
                }
                drag.grid = ui.layout.grid
                drag.dockCount = ui.layout.dock.size
                CompositionLocalProvider(LocalLabelBackdrop provides backdrop) {
                // #79: a title bar in the file replaces the §1.3 page label on pages where it's enabled.
                val titleBar = TitleBarModel.forPage(ui.load.config, pages.getOrNull(pager.settledPage)?.id)
                homeTab.labelStop = titleBar == null && PageList.tappable(pages)
                // pageLabel is attached only when a tappable {page} slot is composed (not a date/time-only bar).
                homeTab.pageSlot = titleBar != null && PageList.tappable(pages) &&
                    titleBar.slots.values.any { TitleBarModel.hasPage(it) }
                // §6.1 notice row (#173 L1): the collapsed chips (the §17.4 count chip; the B-banner ▲ chip once built) at the
                // end, the page label centred in the same row. A title bar keeps its own row, so the chips get one above it.
                // #512: the collapsed count chip comes and goes with the banner; when it does, the page label moves between the
                // notice row and its own row and is composed anew. If it held focus, it gets focus back.
                androidx.compose.runtime.LaunchedEffect(countChip) {
                    if (!homeTab.pageLabelRefocus) return@LaunchedEffect
                    homeTab.pageLabelRefocus = false
                    repeat(3) {
                        androidx.compose.runtime.withFrameNanos { }
                        // #512: the count chip leaves as the banner collapses; focus on the page label got this far and stays
                        // or returns there, unless the banner's hand-off is still deciding where focus goes.
                        if (homeTab.bannerHandOffPending()) return@LaunchedEffect
                        // Something else took focus meanwhile (a hosted widget's control, a card's button, the user moved on):
                        // leave it there. Widget views and card buttons are not Compose stops, so check every kind of focus.
                        if (homeTab.anythingFocusedPublic() && !homeTab.pageLabelHasFocus() && !homeTab.topHasFocus()) return@LaunchedEffect
                        if (runCatching { homeTab.pageLabel.requestFocus() }.isSuccess && homeTab.pageLabelFocused) return@LaunchedEffect
                    }
                }
                val chips: @Composable RowScope.() -> Unit = { ReviewCountChip(reviewCount, { reviewOpen = true }) }
                ContentWidthBox(chromeContent, Modifier.homeTraversalGroup(HOME_TOP_BAR_TRAVERSAL)) {
                    if (titleBar != null) {
                        if (countChip) NoticeRow(null, chips = chips)
                        TitleBarRow(titleBar, pages, pager.settledPage, enabled = drag.dragged == null, labelBackdrop = backdrop, pageColumnHeightDp = pageColH,
                            // #459 / #443: the first `{page}` button is the PAGE stop when there is no page label.
                            // #461: its previous is `⋮`/`Done`, so a rail (head after the pager) still Shift+Tabs to the head.
                            pageFocus = Modifier.focusProperties { previous = homeTab.beforePage() }
                                .focusRequester(homeTab.pageLabel).onFocusChanged { homeTab.noteFocus(homeTab.pageLabel, it.isFocused) }.semanticsId(homeTab.holder(HomeTab.PAGE)),
                            onFit = { titleFit = it }) { pageList = true }
                    } else {
                        LaunchedEffect(Unit) { titleFit = null }
                        if (countChip) NoticeRow(if (PageList.showLabel(pages)) { { PageLabelButton(pages, pager.settledPage, enabled = drag.dragged == null, backdrop = backdrop, modifier = homeTab.pageStop()) { pageList = true } } } else null, chips = chips)
                        else PageLabel(pages, pager.settledPage, enabled = drag.dragged == null, backdrop = backdrop, stop = homeTab.pageStop()) { pageList = true }
                    }
                }
                val listPages = stringResource(R.string.pages_action)
                val openAppList = stringResource(R.string.a11y_open_drawer)
                HorizontalPager(
                    pager, Modifier.weight(1f).fillMaxWidth().keepPageWhenCollapsed()
                        // §1.4 "Open app list" and §1.3 "List pages" (≥ 2 pages) custom actions on the home grid.
                        // #424: the title bar (and the 48 dp chrome row) are traversalIndex 0, so TalkBack reaches them before the cards.
                        .homeTraversalGroup(HOME_PAGER_TRAVERSAL)
                        // #429: a traversal group, so grid items are ordered inside the page, after the top bar (0)
                        // and before the dock (2). Nested card content indices stay inside the card.
                        .semantics {
                            customActions = listOfNotNull(
                                CustomAccessibilityAction(openAppList) { drawerOpen = true; true },
                                if (pages.size >= 2) CustomAccessibilityAction(listPages) { pageList = true; true } else null,
                            )
                        }, key = { pages.getOrNull(it)?.id ?: it },
                    userScrollEnabled = drag.dragged == null && drag.elementDragging == null,
                    // #328: while dragging, every page stays composed, so the lifted tile's gesture (on its own page) survives
                    // an edge page turn and keeps the drag alive. #344: the same for a widget or card dragged by its span.
                    beyondViewportPageCount = if (drag.dragged != null || drag.elementDragging != null) pages.size else 0,
                ) { index ->
                    pages.getOrNull(index)?.let { PageGrid(it, ui.layout.grid, vm.apps, drag, editing, onOpen, onLong, a11y, onEmptyLong = { homeMenu = true },
                        tiles = consentTiles(it.id),
                        onTile = { t -> if (t.reason == ConsentUi.Reason.Update) updateHint = true else { focusReturn = homeTab.focusReturnFor(WidgetSheetFor(t, null).stopKey()); openPrompt(t.id ?: "") } },
                        live = ConsentUi.live(ui.load.config, consentReport, it.id),
                        cards = cards,
                        onWidgetLong = { s -> sheetAssisted = assistedOpen(); focusReturn = homeTab.focusReturnFor(s.stopKey()); widgetSheet = s },
                        onPermissions = { id -> focusReturn = homeTab.focusReturnFor("l:$id"); detailFor = id }, windowWidthClass = widthClass, tab = homeTab,
                        hosted = hostedAll.filter { t -> t.stackId == null && t.placement.page == it.id },
                        stacks = remember(ui.load.config, consentReport, hostedAll, it.id, stackSelVersion) {
                            WidgetStackUi.stacks(ui.load.config, consentReport, hostedAll, it.id, activeFor = vm.stackSelection::active)
                        }.also { shown -> shown.forEach { st -> stackNames[st.id] = WidgetStackUi.activeLabel(st.active, st.id, ctx.getString(R.string.stack_member_not_installed)) } },
                        onStackSelect = { sid, mid -> vm.stackSelection.select(sid, mid) },
                        onStackLong = { s -> sheetAssisted = assistedOpen(); if (homeTab.has("s:" + s.id)) focusReturn = homeTab.focusReturnFor("s:" + s.id); stackSheet = s },
                        memberLabel = { mid -> elementName(mid) },
                        runtime = widgets,
                        onHostedLong = { t -> sheetAssisted = assistedOpen(); if (homeTab.has("h:" + t.id)) focusReturn = homeTab.focusReturnFor("h:" + t.id); hostedSheet = t }, onHostedTap = ::hostedTap,
                        onCell = { w, h -> if (widgets.setCell(w, h)) hostedScope.launch(kotlinx.coroutines.Dispatchers.IO) { vm.store.engine.appWidgetsChanged() } },
                        elementActions = elementActions, selected = selectedElement,
                        // #344: the page is the one shown at the drop (an edge hold may have turned it).
                        canDropElement = { id, pg, x, y -> ElementEdits.fits(vm.store.shownConfig(), pg, x, y,
                            ElementEdits.element(vm.store.shownConfig(), id)?.let(dev.nasawa.configlauncher.config.Elements::placement)?.w ?: 1,
                            ElementEdits.element(vm.store.shownConfig(), id)?.let(dev.nasawa.configlauncher.config.Elements::placement)?.h ?: 1, ignore = id) },
                        onDropElement = { id, pg, x, y -> writeMove(id, removedName(id), pg, x, y) },
                        onSelectElement = { id -> selectedElement = id },
                        resizeBounds = { id -> ElementInfo.sizeBounds(ui.load.config, id,
                            hostedAll.firstOrNull { t -> t.id == id }?.let { t -> widgets.info(t.pkg, t.cls)?.let(widgets::facts) }) },
                        canResize = { id, x, y, w, h -> ElementEdits.fits(vm.store.shownConfig(), it.id, x, y, w, h, ignore = id) },
                        onResizeElement = { id, r -> writeResize(id, removedName(id), r) },
                        onResizeActive = { a -> resizingElement = a }, reducedMotion = ReducedMotion.on(ctx), onPage = index == pager.settledPage) }
                }
                } // LocalLabelBackdrop
            } // top part (the top half on a tabletop)
                // Tabletop: skip the hinge; dots and dock sit at the bottom of the bottom half.
                Spacer(if (topHalf != null) Modifier.weight(1f) else Modifier)
                CompositionLocalProvider(LocalLabelBackdrop provides backdrop) {
                if (pages.size > 1) ContentWidthBox(chromeContent, Modifier.homeTraversalGroup(HOME_PAGE_DOTS_TRAVERSAL)) { PageDots(pages.size, pager.settledPage, Modifier.semanticsId(homeTab.holder(HomeTab.DOTS))) }
                // ux.md §1.3: page label → page list → jump. Nothing is written.
                if (pageList) PageListSheet(PageList.rows(pages, pager.settledPage), onPick = { i ->
                    pageList = false
                    // #459: focus goes to the page label (or the title bar's first `{page}` button, the same PAGE stop),
                    // not to whatever TalkBack finds first on the new page. A newer pick cancels this wait; a timeout
                    // drops it so an interrupted turn cannot jump focus later.
                    pageListRestore = PageListFocus.start(scope, pageListRestore) {
                        if (i != pager.settledPage) { if (ReducedMotion.on(ctx)) pager.scrollToPage(i) else pager.animateScrollToPage(i) }
                        // The label changes its text once the page has settled; ask after that, or it clears the focus.
                        if (PageListFocus.awaitSettled({ pager.settledPage }, i)) restoreFocusTo(FocusReturn(HomeTab.PAGE, emptyList()))
                    }
                }, onDismiss = { pageList = false })
                }
                if (!railHead) Box(Modifier.homeTraversalGroup(HOME_DOCK_TRAVERSAL)) {
                    BottomDock(
                        ui.layout.dock, vm.apps, drag, onOpen, onLong, a11y,
                        contentWidthDp = chromeContent, tab = homeTab,
                    )
                }
                // §1.5: snackbars sit at the bottom of the page column (content-width on Medium/Expanded).
                if (!railHead) snackbars()
            }
            if (railHead) Box(Modifier.align(Alignment.BottomCenter)) { snackbars() }
            } // overlay Box
            } // BoxWithConstraints (page column measure)
            } // HomeBody

            // #497: every finger-down is counted (after the banner's button has seen it), so a stop that lost focus to THIS touch can be told from one that lost it to an earlier one.
            // Grace #516 should-fix 1: any keyboard focus inside home, so a focused control with no record of its own (edit mode's
            // + Page, a title-bar page button) is still seen as held.
            // #535 item 5: cards report the nodes their layout left out for space, for a status.json note.
            androidx.compose.runtime.CompositionLocalProvider(LocalDroppedRowsReport provides vm.store.engine::reportDroppedRows, LocalRestingCells provides restingHolder.cells, LocalRestingCellsHolder provides restingHolder) {
            Box(Modifier.fillMaxSize().countTouches(homeTab).onPreviewKeyEvent { e ->
                if (e.type == androidx.compose.ui.input.key.KeyEventType.KeyDown) { homeTab.keyStarted(); homeTab.noteKeyboardKey() }
                // Recheck 23 group 1 (Claw G): on home with nothing focused, the first key press only shows focus on the
                // first grid item and never acts; the rest of that press (repeats, up) is consumed too.
                homeTab.revealFocusOnFirstKey(e.nativeKeyEvent)
            }.onFocusChanged { homeTab.noteHomeFocus(it.hasFocus) }) {
            if (useRail) {
                Row(rootMod) {
                    HomeBody(
                        // #481: the page column's group (1) is on the inner Column, so the landscape snackbar overlay beside it
                        // is not inside it.
                        Modifier.weight(1f).fillMaxHeight(),
                        railHead = true,
                    )
                    val hint = stringResource(R.string.a11y_open_drawer_hint)
                    val dotSaid = stringResource(R.string.menu_dot_a11y)
                    val more = stringResource(R.string.drawer_menu)
                    DockRail(
                        ui.layout.dock, vm.apps, drag, onOpen, onLong, a11y,
                        headLabelWidthDp = headLabelWidthDp, tab = homeTab,
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            if (editing) {
                                // Never clip/ellipsize/hide Apps/Done — the rail grows to fit (§1.5).
                                WallpaperTextButton(leaveEdit, backdrop, homeTab.topStop()) {
                                    Text(stringResource(R.string.done), maxLines = 1, softWrap = false, overflow = TextOverflow.Visible)
                                }
                            } else {
                                WallpaperTextButton({ drawerOpen = true }, backdrop, homeTab.topStop().semantics { onClick(label = hint) { drawerOpen = true; true } }) {
                                    Text(stringResource(R.string.apps), maxLines = 1, softWrap = false, overflow = TextOverflow.Visible)
                                }
                            }
                            Box {
                                WallpaperTextButton({ menuOpen = true }, backdrop, Modifier.then(homeTab.headLastStop()).semantics { contentDescription = more }) {
                                    BadgedBox(badge = { if (reviewCount > 0) Badge(Modifier.semantics { contentDescription = dotSaid }) }) { Text("⋮", Modifier.clearAndSetSemantics { }) }
                                }
                                // Menu items live on the top-row DropdownMenu when !useRail; with a rail the same
                                // menuOpen state is driven from here, so mirror the items.
                                DropdownMenu(menuOpen, { menuOpen = false }) {
                                    // #302: the rail has no edit bar, so edit mode's `+ Widget` lives here (head stays Done only).
                                    // #313 (Pragma): `+ Widget` is the first item; a `+ Page` item goes directly below it.
                                    if (editing) DropdownMenuItem({ Text(stringResource(R.string.action_add_widget)) }, { menuOpen = false; pickerOpen = true })
                                    // #329: `+ Page` right after `+ Widget` (#313 Pragma).
                                    if (editing) DropdownMenuItem({ Text(stringResource(R.string.edit_add_page)) }, { menuOpen = false; addPage() },
                                        Modifier.semantics { contentDescription = addPageSaid })
                                    if (TitleBarEdits.state(ui.load.config) != TitleBarEdits.State.Unavailable)
                                        DropdownMenuItem({ Text(stringResource(R.string.titlebar_title)) }, { menuOpen = false; titleBarSheet = true })
                                    DropdownMenuItem({ Text(stringResource(R.string.menu_config_folder)) }, { menuOpen = false; folderInfo = vm.store.engine.source.location ?: "" })
                                    DropdownMenuItem({ Text(stringResource(R.string.menu_pick_folder)) }, { menuOpen = false; moving = true; pickFolder.launch(null) })
                                    DropdownMenuItem({ Text(stringResource(R.string.menu_use_phone_storage)) }, { menuOpen = false; vm.store.useAppStorage() })
                                    DropdownMenuItem({ Text(stringResource(R.string.menu_label_backdrop)) }, {
                                        backdrop = !backdrop; vm.store.prefs.labelBackdrop = backdrop
                                    }, trailingIcon = { Checkbox(backdrop, null) })
                                    DropdownMenuItem({ Text(stringResource(R.string.menu_show_source)) }, {
                                        showSource = !showSource; vm.store.prefs.showSource = showSource
                                    }, Modifier.semantics { role = Role.Checkbox; toggleableState = androidx.compose.ui.state.ToggleableState(showSource) },
                                        trailingIcon = { Checkbox(showSource, null) })
                                    DropdownMenuItem({ Text(stringResource(R.string.menu_ask_before_merging)) }, {
                                        askMerge = !askMerge; vm.store.setAskBeforeMerging(askMerge)
                                    }, trailingIcon = { Checkbox(askMerge, null) })
                                    DropdownMenuItem({ Text(stringResource(R.string.menu_open_keyboard)) }, {
                                        keyboardOnOpen = !keyboardOnOpen; vm.store.prefs.drawerKeyboard = keyboardOnOpen
                                    }, trailingIcon = { Checkbox(keyboardOnOpen, null) })
                                    if (ui.load.reconnectable) {
                                        val label = stringResource(R.string.menu_include_hidden_apps)
                                        val spoken = label + ". " + stringResource(R.string.menu_include_hidden_apps_desc)
                                        DropdownMenuItem({ Text(label) }, {
                                            includeHidden = !includeHidden; vm.store.setIncludeHiddenApps(includeHidden)
                                        }, Modifier.semantics {
                                            contentDescription = spoken
                                            toggleableState = androidx.compose.ui.state.ToggleableState(includeHidden)
                                        }, trailingIcon = { Checkbox(includeHidden, null) })
                                    }
                                    if (agentAction != null) {
                                        DropdownMenuItem({ Text(stringResource(R.string.menu_agent_docs)) }, {
                                            agentDocs = !agentDocs; vm.store.prefs.agentDocs = agentDocs
                                        }, trailingIcon = { Checkbox(agentDocs, null) })
                                        DropdownMenuItem({ Text(stringResource(if (agentAction == AgentDocs.MenuAction.ADD) R.string.agent_docs_add else R.string.agent_docs_update)) },
                                            { menuOpen = false; runAgentUpdate(false) })
                                    }
                                    if (consent != null) DropdownMenuItem({ Text(if (reviewCount > 0) localQuantity(R.plurals.menu_widgets_review, reviewCount) else stringResource(R.string.review_title)) },
                                        { menuOpen = false; reviewOpen = true })
                                    DropdownMenuItem({ Text(stringResource(R.string.menu_reload)) }, { menuOpen = false; vm.store.pollNow() })
                                    if (!isHome) DropdownMenuItem({ Text(stringResource(R.string.home_role_button)) }, { menuOpen = false; becomeHome() })
                                    // #255 / ux.md §14 R11: version only in the ⋮ menu is fine.
                                    DropdownMenuItem({ Text(stringResource(R.string.menu_version, appVersionName)) }, { menuOpen = false })
                                }
                            }
                        }
                    }
                }
            } else {
                HomeBody(rootMod, railHead = false)
            }
            // Book: the end half is wallpaper, like a margin: swipe up opens the drawer, long-press the home menu.
            // No semantics, so it takes no focus. Always present (zero wide otherwise) to keep the structure fixed.
            Box(Modifier.align(Alignment.TopEnd).fillMaxHeight().width(with(density) { (book?.endPx ?: 0).toDp() })
                // §1.4: not from the bottom system-gesture strip, like rootMod (Archimedes, #219).
                .swipeUpToOpen({ !editing && drag.dragged == null && !drawerOpen }, { gestureBottomPx }) { drawerOpen = true }
                .pointerInput(Unit) { detectTapGestures(onLongPress = { if (!editing) homeMenu = true }) })
            // #228: the lifted tile is drawn here, above the pager, the dock or rail and both fold halves, so no
            // page, cell or region clips it. Last child = drawn last. No input, no semantics.
            DragOverlay(drag)
            }
            }
        }

        cloudUri?.let { uri -> CloudDialog({ cloudUri = null; proceed(uri) }, { cloudUri = null }, { cloudUri = null; pickFolder.launch(null) }) }
        moveAsk?.let { (uri, ins) -> MoveDialog(ins, { moveAsk = null; vm.store.moveToFolder(uri, it) }, { moveAsk = null; vm.store.forgetFolder(uri) }) }
        folderProblem?.let { p -> FolderProblemDialog(p, { folderProblem = null; moving = true; pickFolder.launch(null) }, { folderProblem = null }) }
        if (homePrompt && !isHome) AlertDialog(
            onDismissRequest = { homePrompt = false },
            title = { Text(stringResource(R.string.home_role_title)) },
            text = { Text(stringResource(R.string.home_role_body)) },
            confirmButton = { TextButton({ homePrompt = false; becomeHome() }) { Text(stringResource(R.string.home_role_button)) } },
            dismissButton = { TextButton({ homePrompt = false }) { Text(stringResource(R.string.not_now)) } },
        )

        drawerSheet?.let { app ->
            DrawerAppSheet(app, includeWork = false, onAction = { a ->
                drawerSheet = null
                when (a) {
                    DrawerAction.ADD_TO_HOME -> {
                        val cfg = vm.store.shownConfig()
                        val item = AppItem(Edits.newId(cfg, app.packageName), app.packageName, app.activityName,
                            profile = app.profile.takeIf { it == Profile.WORK })
                        if (Edits.apply(cfg, Edit.AddToHome(item)).applied) { drawerOpen = false; vm.store.edit(Edit.AddToHome(item)) }
                        else toast(res.getString(R.string.home_full))
                    }
                    DrawerAction.HIDE -> hideApp(app.packageName, Labels.clean(app.label))
                    DrawerAction.APP_INFO -> if (!vm.apps.appInfo(app.packageName, app.activityName, app.profile)) toast(res.getString(R.string.open_failed, Labels.clean(app.label)))
                }
            }, onDismiss = { drawerSheet = null })
        }

        if (homeMenu) HomeMenuSheet(ui.layout.pages.size, reviewCount, onAction = { a ->
            homeMenu = false
            when (a) {
                HomeAction.EDIT_LAYOUT -> editing = true
                HomeAction.PAGES -> pageList = true
                HomeAction.WIDGETS -> pickerOpen = true
                HomeAction.WIDGETS_REVIEW -> reviewOpen = true
                HomeAction.RELOAD -> vm.store.pollNow()
                // No Settings screen yet: the settings live in the ⋮ menu, so open that (gap, noted).
                HomeAction.SETTINGS -> menuOpen = true
                // #58: system wallpaper chooser; ACTION_SET_WALLPAPER needs no permission.
                HomeAction.WALLPAPER -> runCatching {
                    ctx.startActivity(android.content.Intent.createChooser(android.content.Intent(android.content.Intent.ACTION_SET_WALLPAPER), res.getString(R.string.action_wallpaper)))
                }.onFailure { toast(res.getString(R.string.open_failed, res.getString(R.string.action_wallpaper))) }
            }
        }, onDismiss = { homeMenu = false })

        if (agentConfirm) AgentDocsReplaceDialog(onReplace = { agentConfirm = false; runAgentUpdate(true) }, onCancel = { agentConfirm = false })

        elementMove?.let { (id, name) ->
            ElementMoveDialog(name, ui.load.config, id, onMove = { pageId, x, y ->
                // #443: moved to another page, the stop is gone from this one: focus goes to a neighbour. Same page: it stays.
                if (pageId != homePageOf(id)) focusReturn = focusReturn?.removing()
                elementMove = null; writeMove(id, name, pageId, x, y) },
                onDismiss = { elementMove = null })
        }
        elementResize?.let { (id, name) ->
            val facts = hostedAll.firstOrNull { it.id == id }?.let { t -> widgets.info(t.pkg, t.cls)?.let(widgets::facts) }
            val limits = ElementInfo.limits(ui.load.config, id, facts)
            if (limits == null) LaunchedEffect(id) { elementResize = null }
            else ElementResizeDialog(name, ui.load.config, id, limits, onDone = { w, h ->
                elementResize = null
                vm.store.launch {
                    val p = ElementEdits.element(vm.store.shownConfig(), id)?.let(dev.nasawa.configlauncher.config.Elements::placement)
                    if (p != null && (p.w != w || p.h != h) && !vm.store.tryEdit(Edit.ResizeElement(id, w, h)))
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { note(res.getString(R.string.resize_element_taken, name)) }
                }
            }, onDismiss = { elementResize = null })
        }
        moveFor?.let { r ->
            MoveToDialog(r, ui.layout.pages.map { it.id }, ui.layout.grid, onMove = { pageId, x, y ->
                if (pageId != homePageOf(r.item.id)) focusReturn = focusReturn?.removing()
                moveFor = null; vm.store.edit(Edit.MoveToCell(r.item.id, pageId, x, y)) }, onDismiss = { moveFor = null })
        }

        sheetFor?.let { r ->
            ItemSheet(r, onAction = { a ->
                sheetFor = null
                when (a) {
                    ItemAction.EDIT_LAYOUT -> editing = true
                    ItemAction.APP_INFO -> {
                        val (pkg, act) = when (val i = r.item) { is AppItem -> i.packageName to (r.app?.activityName ?: i.activity); is ShortcutItem -> i.packageName to null; else -> null to null }
                        if (pkg == null || !vm.apps.appInfo(pkg, act, r.app?.profile ?: Profile.PERSONAL)) toast(res.getString(R.string.open_failed, Labels.clean(r.title)))
                    }
                    ItemAction.REMOVE -> removeItem(r, fromSheet = true)
                }
            }, onDismiss = { sheetFor = null })
        }

        consentOpen?.let { o ->
            // #158 review: the sheet is a snapshot. If a poll changes the card's fingerprint while it's open, it closes
            // (visibly) rather than changing under the user's finger, and Allow approves only the lines that were shown.
            if (consent == null || !ConsentUi.current(o, consentReport)) {
                // #162: the card changed or left the file; say so (consent_changed_snack) as the sheet closes.
                LaunchedEffect(o) {
                    consentOpen = null
                    changedSnack = res.getString(R.string.consent_changed_snack, consentText(o.prompt.title) ?: o.prompt.id)
                }
                return@let
            }
            val installed by vm.installedApps.collectAsStateWithLifecycle()
            ConsentSheet(o.prompt, appLabel = { pkg -> installed.firstOrNull { it.packageName == pkg }?.label?.let(Labels::clean) ?: pkg },
                onAllow = {
                    consentOpen = null
                    // The engine checks the shown lines against the file it has loaded now; a changed card is refused.
                    val approved = vm.store.engine.allowConsent(o.prompt.id, o.lines)
                    allowedByPrompt = if (approved) o.prompt.id else null
                    if (approved) {
                        scope.launch(kotlinx.coroutines.Dispatchers.IO) { vm.store.engine.consentChanged() }
                        // RW-10 §6.5: the http OK follows `Allow` (one sheet per http secret line with no OK, in turn); a file load never opens it.
                        vm.secretActions.afterAllow(consentText(o.prompt.title) ?: o.prompt.id, o.lines)
                        // #371 TOFU M4 (§6): open the first-pin sheet as a follow-on if the fetch after `Allow` returns `NeedsPin`.
                        vm.certPinPrompts.expectAfterAllow(o.lines)
                    } else changedSnack = res.getString(R.string.consent_changed_snack, consentText(o.prompt.title) ?: o.prompt.id)
                },
                onDismiss = { consentOpen = null }, secrets = vm.secretActions)
        }
        if (updateHint) UpdateHintSheet { updateHint = false }
        hostedSheet?.let { t ->
            val installed = remember(t.pkg) { runCatching { ctx.packageManager.getPackageInfo(t.pkg, 0); true }.getOrDefault(false) }
            HostedWidgetSheet(t, installed,
                onEditLayout = { hostedSheet = null; editing = true },
                onAppInfo = { hostedSheet = null; vm.apps.appInfo(t.pkg, null, dev.nasawa.configlauncher.model.Profile.PERSONAL) },
                onRetry = { hostedSheet = null; widgets.retry(t.id) },
                onDismiss = { hostedSheet = null },
                onReconfigure = if (t.state == dev.nasawa.configlauncher.hosted.HostedWidgets.State.BOUND &&
                    widgets.info(t.pkg, t.cls)?.let(widgets::target)?.reconfigurable == true) { { hostedSheet = null; widgets.flow.reconfigure(t.id) } } else null,
                onRemove = { sheetRemovePending = focusReturn != null; hostedSheet = null; removeElement(t.id, fromSheet = true) },
                onResize = { hostedSheet = null; resizeFromSheet(t.id, sheetAssisted) },
                onMove = if (sheetAssisted) { { hostedSheet = null; moveElement(t.id) } } else null)
        }
        stackSheet?.let { s ->
            val activeLabel = WidgetStackUi.activeLabel(s.active, s.id, ctx.getString(R.string.stack_member_not_installed))
            val activeHosted = (s.active as? WidgetStackUi.ActiveMember.Hosted)?.tile
            val installed = activeHosted?.let { t -> remember(t.pkg) { runCatching { ctx.packageManager.getPackageInfo(t.pkg, 0); true }.getOrDefault(false) } } ?: false
            val canReconfigure = activeHosted != null &&
                activeHosted.state == dev.nasawa.configlauncher.hosted.HostedWidgets.State.BOUND &&
                widgets.info(activeHosted.pkg, activeHosted.cls)?.let(widgets::target)?.reconfigurable == true
            val canReload = (s.active as? WidgetStackUi.ActiveMember.LiveCard)?.live?.id?.let { cards.canReload(it) } == true
            val actions = WidgetStackUi.sheetActions(
                active = s.active,
                memberCount = s.shownMemberIds.size,
                canReload = canReload,
                canReconfigure = canReconfigure,
                appInstalled = installed,
                assisted = sheetAssisted,
            )
            WidgetStackSheet(
                stack = s,
                activeLabel = activeLabel,
                actions = actions,
                onDismiss = { stackSheet = null },
                onAction = { a ->
                    stackSheet = null
                    when (a) {
                        WidgetStackUi.StackSheetAction.REVIEW -> (s.active as? WidgetStackUi.ActiveMember.ConsentPlaceholder)?.tile?.id?.let(::openPrompt)
                        WidgetStackUi.StackSheetAction.PERMISSIONS -> (s.active as? WidgetStackUi.ActiveMember.LiveCard)?.live?.id?.let { detailFor = it }
                        WidgetStackUi.StackSheetAction.RELOAD -> (s.active as? WidgetStackUi.ActiveMember.LiveCard)?.live?.id?.let { cards.reload(it) }
                        WidgetStackUi.StackSheetAction.RETRY -> activeHosted?.let { widgets.retry(it.id) }
                        WidgetStackUi.StackSheetAction.RECONFIGURE -> activeHosted?.let { widgets.flow.reconfigure(it.id) }
                        WidgetStackUi.StackSheetAction.APP_INFO -> activeHosted?.let { vm.apps.appInfo(it.pkg, null, dev.nasawa.configlauncher.model.Profile.PERSONAL) }
                        WidgetStackUi.StackSheetAction.NEXT_WIDGET -> WidgetStackUi.nextMemberId(s.shownMemberIds, s.active.id)?.let { vm.stackSelection.select(s.id, it) }
                        WidgetStackUi.StackSheetAction.PREV_WIDGET -> WidgetStackUi.prevMemberId(s.shownMemberIds, s.active.id)?.let { vm.stackSelection.select(s.id, it) }
                        WidgetStackUi.StackSheetAction.REMOVE_MEMBER -> removeStackMember(s.id, s.active.id, activeLabel)
                        WidgetStackUi.StackSheetAction.EDIT_LAYOUT -> editing = true
                        WidgetStackUi.StackSheetAction.RESIZE -> resizeFromSheet(s.id, sheetAssisted)
                        WidgetStackUi.StackSheetAction.MOVE_TO -> moveElement(s.id)
                        WidgetStackUi.StackSheetAction.REMOVE_STACK -> {
                            sheetRemovePending = focusReturn != null
                            // Recheck 21 slice 6: name the removed stack as the sheet header does (active member's title, else the stack id).
                            removeElement(s.id, fromSheet = true)
                        }
                    }
                },
            )
        }
        if (pickerOpen) {
            val grid = ui.load.config.effectiveGrid
            val picks = remember(widgetsVersion, grid) { widgets.picks(grid) }
            // The edit is the same for a provider and a recipe: one write, then edit mode with the new element selected.
            fun added(edit: Edit.AddElement?) {
                val cfg = vm.store.shownConfig()
                if (edit == null || !Edits.apply(cfg, edit).applied) toast(res.getString(R.string.home_full))
                else {
                    pickerOpen = false
                    vm.store.edit(edit)
                    picked = (edit.element["id"] as kotlinx.serialization.json.JsonPrimitive).content
                    // #303 (deferred ux §16.1): edit mode with the new widget selected (its frame; handles are NW-8).
                    editing = true; selectedElement = picked
                    val target = (edit.element["page"] as kotlinx.serialization.json.JsonPrimitive).content
                    pickedPage = target
                }
            }
            WidgetPicker(picks, onPick = { p ->
                // #454: the size is clamped into the provider's range again at the tap, whatever the list was built from.
                added(widgets.placeFromPick(vm.store.shownConfig(), pages.getOrNull(pager.currentPage)?.id, p))
            }, onAppInfo = { pkg -> vm.apps.appInfo(pkg, null, Profile.PERSONAL) }, onDismiss = { pickerOpen = false },
                recipes = dev.nasawa.configlauncher.model.RecipeEdits.ALL,
                onPickRecipe = { r -> added(dev.nasawa.configlauncher.model.RecipeEdits.place(vm.store.shownConfig(), pages.getOrNull(pager.currentPage)?.id, r)) })
        }
        bindPending?.takeIf { it.step == dev.nasawa.configlauncher.hosted.BindFlow.Step.EXPLAIN }?.let { p ->
            BindExplainSheet(p.target.label ?: p.target.pkg, onContinue = { widgets.flow.explainContinue() }, onNotNow = { widgets.flow.explainNotNow() })
        }
        val importState by vm.secretImport.state.collectAsStateWithLifecycle()
        // A store failure closes the sheet; say so once (the file was kept, so the prompt comes back on the next load).
        val importFailedToast = stringResource(R.string.import_failed_toast)
        val toastContext = androidx.compose.ui.platform.LocalContext.current
        androidx.compose.runtime.LaunchedEffect(Unit) { vm.secretImport.storeFailed.collect { android.widget.Toast.makeText(toastContext, importFailedToast, android.widget.Toast.LENGTH_LONG).show() } }
        if (importState.rows.isNotEmpty()) {
            val io = kotlinx.coroutines.Dispatchers.IO
            SecretImportSheet(importState.rows,
                onImport = { vm.store.launch { kotlinx.coroutines.withContext(io) { vm.secretImport.importAndDelete() } } },
                onDelete = { vm.store.launch { kotlinx.coroutines.withContext(io) { vm.secretImport.deleteOnly() } } },
                onNotNow = { vm.secretImport.notNow() })
        }
        else if (importState.unreadablePrompt) {
            val io = kotlinx.coroutines.Dispatchers.IO
            SecretImportUnreadableSheet(
                onDelete = { vm.store.launch { kotlinx.coroutines.withContext(io) { vm.secretImport.deleteUnreadable() } } },
                onNotNow = { vm.secretImport.notNow() })
        }
        // #368: nothing asks for this below feature level 7 (the fetch runtime is inert), so it can't appear before #370.
        val httpPrompt by vm.httpSecretPrompts.current.collectAsStateWithLifecycle()
        httpPrompt?.let { p -> HttpSecretSheet(p, onSend = vm.httpSecretPrompts::send, onCancel = vm.httpSecretPrompts::cancel) }
        // #371 TOFU M4: first-pin and re-pin sheets, one at a time in FIFO order.
        val certPrompt by vm.certPinPrompts.current.collectAsStateWithLifecycle()
        // Grace #562: a prompt that replaces another in place must not keep the first prompt's composition stamp.
        certPrompt?.let { p ->
            androidx.compose.runtime.key(p.origin, p.fingerprint) {
                CertPinSheet(p, onTrust = vm.certPinPrompts::trust, onDontTrust = vm.certPinPrompts::dontTrust)
            }
        }
        cards.linkAsk?.let { ask -> LinkConfirmSheet(ask, onOpen = { always -> cards.confirmOpen(ask, always) }, onCancel = cards::cancelOpen) }
        widgetSheet?.let { w ->
            // #362: a live card's sheet is titled with its title (else its id) and captions `as of 08:38`; `Reload` when it declares ui.reload.
            val liveId = w.live?.id
            WidgetItemSheet(liveId?.let { cards.name(it) } ?: w.name, w.live != null, reason = w.tile?.takeIf { it.placement.w == 1 && it.placement.h == 1 }?.reason,
                caption = liveId?.let { cards.asOf(it) }, reload = liveId?.let { cards.canReload(it) } == true,
                resize = (w.tile?.id ?: w.live?.id) != null, move = sheetAssisted && (w.tile?.id ?: w.live?.id) != null, onAction = { a ->
                widgetSheet = null
                // #439: a removed card's focus goes to a neighbour; the card is gone once the write lands.
                // #449: the removed mark waits for the write (see removeElement).
                if (a == ConsentUi.SheetAction.REMOVE && focusReturn != null) sheetRemovePending = true
                when (a) {
                    ConsentUi.SheetAction.RELOAD -> w.live?.id?.let { cards.reload(it) }
                    ConsentUi.SheetAction.EDIT_LAYOUT -> editing = true
                    ConsentUi.SheetAction.RESIZE -> (w.tile?.id ?: w.live?.id)?.let { resizeFromSheet(it, sheetAssisted) }
                    ConsentUi.SheetAction.MOVE_TO -> (w.tile?.id ?: w.live?.id)?.let { moveElement(it) }
                    ConsentUi.SheetAction.REMOVE -> (w.tile?.id ?: w.live?.id)?.let { removeElement(it, fromSheet = true) }
                        ?: run { sheetRemovePending = false }
                    ConsentUi.SheetAction.PERMISSIONS -> detailFor = w.live?.id
                    ConsentUi.SheetAction.REVIEW -> w.tile?.let { t -> if (t.reason == ConsentUi.Reason.Update) updateHint = true else openPrompt(t.id ?: "") }
                }
            }, onDismiss = { widgetSheet = null })
        }
        // RW-10 / #371 M4: row states are read again whenever secrets, cert waits, or cert pins change.
        val secretVersion by vm.secretActions.version.collectAsStateWithLifecycle(0)
        val certWaitVersion by vm.certWaits.version.collectAsStateWithLifecycle(0)
        val certPinVersion by vm.certPinActions.version.collectAsStateWithLifecycle(0)
        if (reviewOpen && consent != null) ReviewScreen(ConsentUi.review(ui.load.config, consentReport, consent.entries(),
            secretState = { n, o -> secretVersion.let { vm.secretActions.state(n, o) } }),
            onNeeds = { id -> openPrompt(id) }, onOpen = { id -> focusReturn = null; detailFor = id }, onDismiss = { reviewOpen = false },
            notice = changedSnack.takeIf { detailFor == null }, snack = consentSnacks.forReview(detailFor), onUndo = consentSnacks::undo)
        detailFor?.let { id ->
            val st = consentReport.firstOrNull { it.id == id }
            val d = if (consent == null || st == null) null else ConsentUi.detail(ui.load.config, st, consent.entry(id),
                secretState = { n, o -> secretVersion.let { vm.secretActions.state(n, o) } },
                certWait = { o -> certWaitVersion.let { vm.certWaits.seen(o)?.why } },
                certPin = { o -> certPinVersion.let { vm.certPins.pin(o) } })
            if (consent == null || d == null) { LaunchedEffect(id) { detailFor = null }; return@let }
            val installed by vm.installedApps.collectAsStateWithLifecycle()
            fun changed() { scope.launch(kotlinx.coroutines.Dispatchers.IO) { vm.store.engine.consentChanged() } }
            DetailScreen(d, appLabel = { pkg -> installed.firstOrNull { it.packageName == pkg }?.label?.let(Labels::clean) ?: pkg },
                // Undo puts back a snapshot; with none (no entry yet) there's nothing safe to put back, so no Undo is offered.
                onTurnOff = {
                    val before = consent.entry(id)
                    consent.turnOff(id); changed()
                    before?.let { b -> { consent.undo(id, b, dev.nasawa.configlauncher.consent.Consent.Event.Kind.TurnedOff); changed() } }
                },
                onAllow = { if (d.allowNeedsNoPrompt) { consent.turnOn(id); changed() } else openPrompt(id) },
                onForget = { consent.forget(id); changed() },
                onRemoveSite = { o ->
                    val before = consent.entry(id)
                    consent.removeAlways(id, o)
                    before?.let { b -> { consent.undo(id, b, dev.nasawa.configlauncher.consent.Consent.Event.Kind.SiteRemoved) } }
                },
                onDismiss = { detailFor = null }, snack = consentSnacks.forDetail(id), onSnack = consentSnacks::show, onUndo = consentSnacks::undo,
                notice = changedSnack, secrets = vm.secretActions,
                onReviewCert = vm.certPinPrompts::askFromWait,
                onForgetCert = { o -> vm.certPinActions.forget(o) },
                certPromptShowing = certPromptShowing)
        }
        if (titleBarSheet) TitleBarSheet(TitleBarEdits.state(ui.load.config),
            onToggle = { on -> TitleBarEdits.toggle(vm.store.shownConfig(), on)?.let(vm.store::edit) },
            onPick = { slot, choice ->
                (TitleBarEdits.state(vm.store.shownConfig()) as? TitleBarEdits.State.Present)?.let { p ->
                    TitleBarEdits.pick(p.id, slot, choice)?.let(vm.store::edit)
                }
            },
            onDismiss = { titleBarSheet = false })

        folderInfo?.let { path ->
            AlertDialog(
                onDismissRequest = { folderInfo = null },
                title = { Text(stringResource(R.string.menu_config_folder)) },
                text = {
                    val loadedSpoken = localQuantity(R.plurals.status_loaded_warnings_a11y, warnings.size)
                    Column {
                        androidx.compose.foundation.text.selection.SelectionContainer { Text(path.ifEmpty { stringResource(R.string.folder_app_only) }) }
                        // ux.md §15: a valid file with warnings says so here; tap → the Warnings list.
                        if (warnings.isNotEmpty()) Text(
                            localQuantity(R.plurals.status_loaded_warnings, warnings.size),
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(top = 12.dp).heightIn(min = 48.dp)
                                // §15: TalkBack reads "Layout loaded, 2 warnings, button" (comma, not the · glyph).
                                .semantics { contentDescription = loadedSpoken }
                                .clickable(role = Role.Button) { warningsOpen = true }.wrapContentHeight(),
                        )
                    }
                },
                confirmButton = {
                    if (path.isNotEmpty()) TextButton({
                        ctx.getSystemService(android.content.ClipboardManager::class.java)
                            ?.setPrimaryClip(android.content.ClipData.newPlainText("launcher.json", path))
                        toast(res.getString(R.string.copied))
                    }) { Text(stringResource(R.string.copy)) }
                },
                dismissButton = { TextButton({ folderInfo = null }) { Text(stringResource(R.string.close)) } },
            )
        }

        if (warningsOpen && warnings.isNotEmpty()) WarningsDialog(warnings, onCopy = { text ->
            ctx.getSystemService(android.content.ClipboardManager::class.java)?.setPrimaryClip(android.content.ClipData.newPlainText("launcher.json", text))
            // §15: the list stays open; the Copy button shows "Copied" ✓ for ~2 s and TalkBack says "Warnings copied."
        }, onDismiss = { warningsOpen = false })

        openFolder?.let { folder ->
            AlertDialog(
                onDismissRequest = { openFolder = null },
                confirmButton = { TextButton({ openFolder = null }) { Text(stringResource(R.string.close)) } },
                title = { Text(folder.title) },
                text = {
                    LazyVerticalGrid(GridCells.Fixed(4)) {
                        items(folder.children, key = { it.item.id }) { c ->
                            with(drag) { Tile(c, vm.apps, Modifier.tile(c, canDrag = false, onClick = { openFolder = null; onOpen(c) }, onLongClick = { openFolder = null; onLong(c) }, actions = a11y(c, TilePlace.FOLDER)), onWallpaper = false) }
                        }
                    }
                },
            )
        }

        if (hiddenSheet) {
            val installed by vm.installedApps.collectAsStateWithLifecycle()
            HiddenAppsSheet(HiddenApps.rows(ui.load.config, installed), vm.apps,
                onUnhide = { vm.store.edit(Edit.Unhide(it)) }, onDismiss = { hiddenSheet = false })
        }

        if (drawerOpen) {
            // §12.1: the drawer is drawn on `surface` (#141218 dark, #FEF7FF light), not the sheet default surfaceContainerLow.
            AppDrawerSheet({ drawerOpen = false }, containerColor = MaterialTheme.colorScheme.surface) {
                // Recheck 23 group 1 (Claw 431): keys held before the drawer opened are ignored until released.
                Column(Modifier.weight(1f).guardPreHeldKeys()) {
                var query by remember { mutableStateOf("") }
                val shown = remember(query, ui.layout.drawer) { DrawerSearch.filter(ui.layout.drawer, query) }
                val focus = remember { androidx.compose.ui.focus.FocusRequester() }
                val ime = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
                // ux.md §2: focus + keyboard on open; with TalkBack, focus only (no auto keyboard).
                val talkBack = remember { (ctx.getSystemService(android.content.Context.ACCESSIBILITY_SERVICE) as android.view.accessibility.AccessibilityManager).isTouchExplorationEnabled }
                val config = androidx.compose.ui.platform.LocalConfiguration.current
                LaunchedEffect(Unit) {
                    val keyboard = drawerKeyboard ?: keyboardOnOpen
                    drawerKeyboard = null
                    if (DrawerKeyboard.focus(keyboard)) focus.requestFocus()
                    if (DrawerKeyboard.showIme(keyboard, talkBack, config)) ime?.show()
                }
                val gridState = androidx.compose.foundation.lazy.grid.rememberLazyGridState()
                // Scrolling the list hides the keyboard; tapping the field brings it back.
                LaunchedEffect(gridState.isScrollInProgress) { if (gridState.isScrollInProgress) ime?.hide() }
                Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    query, { query = it }, Modifier.weight(1f).padding(start = 12.dp).focusRequester(focus),
                    placeholder = { Text(stringResource(R.string.search_hint)) }, singleLine = true,
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Go),
                    keyboardActions = androidx.compose.foundation.text.KeyboardActions(onGo = { shown.firstOrNull()?.let { drawerOpen = false; launchApp(it) } }),
                )
                // §14 R8 interim: drawer ⋮ → Hidden apps (moves to Settings once that screen exists).
                var drawerMenu by remember { mutableStateOf(false) }
                Box {
                    val more = stringResource(R.string.drawer_menu)
                    TextButton({ drawerMenu = true }, Modifier.semantics { contentDescription = more }) { Text("⋮") }
                    DropdownMenu(drawerMenu, { drawerMenu = false }) {
                        DropdownMenuItem({ Text(stringResource(R.string.hidden_apps)) }, { drawerMenu = false; hiddenSheet = true })
                    }
                }
                }
                if (shown.isEmpty()) Text(stringResource(R.string.search_no_match, query.trim()), Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                // #179: the grid takes the rest of the full-height sheet, so the drawer is full height with few apps too.
                LazyVerticalGrid(GridCells.Fixed(4), Modifier.weight(1f).padding(8.dp), state = gridState) {
                    items(shown, key = { it.key }) { app ->
                        val ri = ResolvedItem(AppItem("drawer", app.packageName, app.activityName), app)
                        with(drag) { Tile(ri, vm.apps, Modifier.tile(ri, canDrag = false, onClick = { drawerOpen = false; launchApp(app) }, onLongClick = { drawerSheet = app }), onWallpaper = false) }
                    }
                }
                }
            }
        }
    }
}

@Composable
private fun MergeSnackbar(n: dev.nasawa.configlauncher.store.MergeNotice, onUndo: (() -> Unit)?, onDismiss: () -> Unit) {
    val res = androidx.compose.ui.platform.LocalResources.current
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val copy = remember(ctx) { dev.nasawa.configlauncher.store.MergeCopy(ctx) }
    val text = copy.displayText(n, androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl); val spoken = copy.spoken(n)
    LaunchedEffect(n) { kotlinx.coroutines.delay(dev.nasawa.configlauncher.store.MergeCopy.durationMs(n)); onDismiss() }
    Snackbar(
        // TalkBack reads the long form (§9.1); Undo stays a separate action button.
        Modifier.padding(8.dp).semantics { liveRegion = LiveRegionMode.Polite },
        action = onUndo?.let { u -> { TextButton(u, colors = snackbarActionColors()) { Text(androidx.compose.ui.res.stringResource(dev.nasawa.configlauncher.R.string.merge_undo)) } } },
        dismissAction = { TextButton(onDismiss, colors = snackbarActionColors()) { Text("✕") } },
    ) { Text(text, Modifier.semantics { contentDescription = spoken }) }
}

@Composable
private fun ConflictBanner(count: Int, onUseFile: () -> Unit, onKeepMine: () -> Unit) {
    val c = HomeTheme.warningBanner(currentHomeDark())
    val buttons = ButtonDefaults.textButtonColors(contentColor = c.button)
    Row(
        Modifier.fillMaxWidth().padding(8.dp).background(c.background, RoundedCornerShape(8.dp)).padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(localQuantity(R.plurals.b6_conflict, count), color = c.title, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
        TextButton(onUseFile, colors = buttons) { Text(stringResource(R.string.action_use_file)) }
        TextButton(onKeepMine, colors = buttons) { Text(stringResource(R.string.action_keep_mine)) }
    }
}

@Composable
internal fun IssueBanner(issue: dev.nasawa.configlauncher.store.Issue, reconnectable: Boolean, kept: List<String> = emptyList(), locate: (List<String>) -> List<dev.nasawa.configlauncher.config.TextPos?>, onReconnect: () -> Unit, onCreate: () -> Unit, onUseAppStorage: () -> Unit, onRetry: () -> Unit) {
    val errors = issue.details
    var expanded by remember(issue) { mutableStateOf(false) }
    val title = when (issue) {
        is dev.nasawa.configlauncher.store.Issue.ParseError, is dev.nasawa.configlauncher.store.Issue.ReadFailed -> localStringBidi(R.string.b1_cant_read)
        is dev.nasawa.configlauncher.store.Issue.Invalid -> localQuantity(R.plurals.b2_invalid, errors.size)
        is dev.nasawa.configlauncher.store.Issue.AccessLost -> localStringBidi(R.string.b3_access_lost)
        dev.nasawa.configlauncher.store.Issue.Missing -> localStringBidi(R.string.b4_missing)
        is dev.nasawa.configlauncher.store.Issue.SaveFailed -> issue.title.resolveBidi(androidx.compose.ui.platform.LocalContext.current,
            androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl)
        is dev.nasawa.configlauncher.store.Issue.TooNew -> localStringBidi(R.string.b7_too_new)
    }
    val c = HomeTheme.errorBanner(currentHomeDark())
    val buttons = ButtonDefaults.textButtonColors(contentColor = c.button)
    Column(
        Modifier.fillMaxWidth().padding(8.dp).background(c.background, RoundedCornerShape(8.dp))
            .clickable { expanded = !expanded }.padding(10.dp),
    ) {
        Text(title, color = c.title)
        // #262: never folded, so the kept copy is seen without opening the details.
        kept.forEach { Text("▲ $it", style = MaterialTheme.typography.bodySmall, color = c.title) }
        Row {
            BannerActions.forIssue(issue, reconnectable).forEach { a ->
                when (a) {
                    BannerAction.CREATE -> TextButton(onCreate, colors = buttons) { Text(stringResource(R.string.action_create)) }
                    BannerAction.RECONNECT -> TextButton(onReconnect, colors = buttons) { Text(stringResource(R.string.action_reconnect)) }
                    BannerAction.RETRY -> TextButton(onRetry, colors = buttons) { Text(stringResource(R.string.action_retry)) }
                }
            }
        }
        // Tokenizer pass runs only once the detail view is open (Q-S3), off the main thread.
        var where by remember(issue) { mutableStateOf<List<dev.nasawa.configlauncher.config.TextPos?>>(emptyList()) }
        if (expanded) androidx.compose.runtime.LaunchedEffect(issue) {
            where = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { runCatching { locate(errors) }.getOrDefault(emptyList()) }
        }
        val res = androidx.compose.ui.platform.LocalResources.current
        val shown = if (expanded) errors.mapIndexed { i, e -> where.getOrNull(i)?.let { localString(R.string.error_at, it.line, it.column, e) } ?: e } else errors.take(1)
        shown.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall, color = c.detail) }
        if (!expanded && errors.size > 1) Text(stringResource(R.string.tap_to_see_all), style = MaterialTheme.typography.labelSmall, color = c.hint)
    }
}

@Composable
internal fun PageGrid(page: ResolvedPage, grid: Grid, apps: InstalledApps, drag: DragController, editing: Boolean, onOpen: (ResolvedItem) -> Unit, onLong: (ResolvedItem) -> Unit, a11y: (ResolvedItem, TilePlace) -> List<CustomAccessibilityAction>, onEmptyLong: () -> Unit,
                     tiles: List<ConsentUi.Tile> = emptyList(), onTile: (ConsentUi.Tile) -> Unit = {},
                     live: List<ConsentUi.Live> = emptyList(),
                     cards: CardHost? = null,
                     onWidgetLong: (WidgetSheetFor) -> Unit = {}, onPermissions: (String) -> Unit = {},
                     windowWidthClass: HomeGeometry.WidthClass? = null,
                     hosted: List<dev.nasawa.configlauncher.hosted.HostedWidgets.Tile> = emptyList(),
                     stacks: List<WidgetStackUi.StackTile> = emptyList(),
                     onStackSelect: (String, String) -> Unit = { _, _ -> },
                     onStackLong: (WidgetStackUi.StackTile) -> Unit = {},
                     memberLabel: (String) -> String = { it },
                     runtime: dev.nasawa.configlauncher.hosted.WidgetRuntime? = null,
                     onHostedLong: (dev.nasawa.configlauncher.hosted.HostedWidgets.Tile) -> Unit = {}, onHostedTap: (dev.nasawa.configlauncher.hosted.HostedWidgets.Tile) -> (() -> Unit)? = { null },
                     onCell: (Float, Float) -> Unit = { _, _ -> },
                     elementActions: (String, ElementKind) -> List<CustomAccessibilityAction> = { _, _ -> emptyList() },
                     canDropElement: (String, String, Int, Int) -> Boolean = { _, _, _, _ -> false },
                     onDropElement: (String, String, Int, Int) -> Unit = { _, _, _, _ -> }, selected: String? = null,
                     onSelectElement: (String) -> Unit = {}, resizeBounds: (String) -> ElementInfo.Limits? = { null },
                     canResize: (String, Int, Int, Int, Int) -> Boolean = { _, _, _, _, _ -> false },
                     onResizeElement: (String, ResizeMath.Rect) -> Unit = { _, _ -> }, onResizeActive: (Boolean) -> Unit = {},
                     reducedMotion: Boolean = false, tab: HomeTab? = null, onPage: Boolean = true) {
    val byCell = page.items.associateBy { (it.item.x ?: 0) to (it.item.y ?: 0) }
    // #440: the Tab stops of this page in TalkBack's order (row-major by grid index); bound hosted widgets are Android views
    // and keep the view system's own focus handling, so they are not part of the chain.
    val stopKeys = remember(page.items, tiles, live, hosted, stacks, grid.columns) {
        buildList {
            page.items.forEach { add(gridTraversalIndex(it.item.x ?: 0, it.item.y ?: 0, grid.columns) to "i:" + it.item.id) }
            tiles.forEach { add(gridTraversalIndex(it.placement.x, it.placement.y, grid.columns) to "t:" + (it.id ?: "${it.placement.x},${it.placement.y}")) }
            live.forEach { add(gridTraversalIndex(it.placement.x, it.placement.y, grid.columns) to "l:" + it.id) }
            hosted.forEach { add(gridTraversalIndex(it.placement.x, it.placement.y, grid.columns) to "h:" + it.id) }
            stacks.forEach { s ->
                add(gridTraversalIndex(s.placement.x, s.placement.y, grid.columns) to "s:" + s.id)
                // Recheck 21 slice 5 (§7.4): a bound hosted member's own controls follow the stack container in the Tab chain.
                (s.active as? WidgetStackUi.ActiveMember.Hosted)?.tile?.takeIf { it.state == dev.nasawa.configlauncher.hosted.HostedWidgets.State.BOUND && it.appWidgetId != null }
                    ?.let { add(gridTraversalIndex(s.placement.x, s.placement.y, grid.columns) to "h:" + it.id) }
            }
        }.sortedBy { it.first }.map { it.second }
    }
    val chain = remember(stopKeys) { TabChain(stopKeys) }
    val stops = if (tab != null) chain else null
    // #479: a widget that leaves this page (a launcher.json write moved or removed it) must not hold focus in one of its views
    // when its composable goes. Its id is missing from this pass's list, so release it before the removal is applied.
    if (tab != null) {
        val shownHere = remember { HashSet<String>() }
        val nowHere = hosted.mapTo(HashSet()) { it.id }
        // Recheck 23 group 5 (Claw 463): a stack's active hosted member is a hosted view too; release it before a reload
        // removes or replaces it, so its focused views don't leave the tree while focused.
        stacks.forEach { s -> (s.active as? WidgetStackUi.ActiveMember.Hosted)?.tile?.let { nowHere.add(it.id) } }
        // #517: all leaving widgets at once, so focus released in one can't move into another that is leaving too.
        tab.releaseLeavingHosts(shownHere.filter { it !in nowHere }.map { "h:$it" })
        shownHere.clear(); shownHere.addAll(nowHere)
    }
    // Recompose tab stops when a bound widget gains or loses a focusable control (#442 S1).
    stops?.canFocusTick
    if (tab != null) DisposableEffect(tab, page.id, chain) { tab.register(page.id, chain); onDispose { tab.unregister(page.id, chain) } }
    val rows = grid.rows
    val occupied by rememberUpdatedState(byCell.keys + tiles.flatMap { it.placement.cells() } + live.flatMap { it.placement.cells() } + hosted.flatMap { it.placement.cells() })
    val onEmpty by rememberUpdatedState(onEmptyLong)
    // §1.5: width class from the window; pitch from the pager slot left for the grid.
    // (§1.5 Foldables: the half's class when home is in one half.)
    val screenW = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp.toFloat()
    val widthClass = windowWidthClass ?: HomeGeometry.widthClass(screenW)
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    val labelStyle = TileLabel.style(MaterialTheme.typography.labelSmall, onWallpaper = true)
    val backdrop = LocalLabelBackdrop.current
    // One line height for the whole grid (ladder is chosen once; icons never mix sizes on a page).
    val labelLineDp = TileLabel.height(measurer, "Ag", labelStyle, backdrop).value
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val availW = maxWidth.value
        val densityScale = androidx.compose.ui.platform.LocalDensity.current.density
        // #466: an IME-resized activity window (adjust=resize) shrinks BoxWithConstraints even when
        // homeDrawingInsets ignore the IME as an inset, and even when the IME inset itself reads 0. Add the lost
        // height back when the window is fullscreen (not split-screen/freeform, where the pane is legitimately
        // shorter than the display) and its soft-input mode is adjust=resize. Otherwise the measured slot is used
        // as-is.
        val availH = run {
            val activity = androidx.activity.compose.LocalActivity.current
            if (activity == null) maxHeight.value
            else {
                val calc = androidx.window.layout.WindowMetricsCalculator.getOrCreate()
                val maxHpx = calc.computeMaximumWindowMetrics(activity).bounds.height()
                val metricsHpx = calc.computeCurrentWindowMetrics(activity).bounds.height()
                // The decor height follows `ADJUST_RESIZE` even when current WindowMetrics have not
                // (Robolectric, and some API 29 devices). Never use an unlaid-out 0 as current.
                val decorHpx = activity.window.decorView.height
                val currentHpx = if (decorHpx > 0) kotlin.math.min(metricsHpx, decorHpx) else metricsHpx
                val addBack = HomeGeometry.keyboardResizedWindow(
                    activity.isInMultiWindowMode, activity.window.attributes.softInputMode,
                )
                HomeGeometry.pagerAvailH(maxHeight.value, currentHpx / densityScale, maxHpx / densityScale, addBack)
            }
        }
        val pitch = HomeGeometry.pitch(availW, availH, grid.columns, rows, widthClass, densityScale)
        val (originX, originY) = HomeGeometry.blockOrigin(availW, availH, pitch)
        // Compact still has the 8.dp grid pad inside the block; ladder uses the cell the tile actually gets.
        val pad = if (pitch.capped) 0f else 16f
        val cellW = if (pitch.capped) pitch.pitchW else ((pitch.blockW - pad) / grid.columns).coerceAtLeast(0f)
        val cellH = if (pitch.capped) pitch.pitchH else ((pitch.blockH - pad) / rows).coerceAtLeast(0f)
        val contentW = (cellW - HomeGeometry.CONTENT_PAD_DP).coerceAtLeast(0f)
        val contentH = (cellH - HomeGeometry.CONTENT_PAD_DP).coerceAtLeast(0f)
        val step = HomeGeometry.iconStep(contentW, contentH, labelLineDp)
        // #235 §1.5 Row-pitch floors: below 60 dp pitch, labels hidden and the icon clamped to pitchH − 4 dp.
        val iconDp = HomeGeometry.gridIconDp(step, cellH)
        val drawLabels = HomeGeometry.gridShowsLabel(step, cellH)
        // Long-press on the whole pager slot: margins and empty cells open the home menu (§1.5 / #75).
        // Pointer x is physical; the block is centred (symmetric), so only the column mirrors in RTL (#187).
        val rtl = androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl
        // Same pad and cell size the cards are laid out with, so a long-press in a clipped rounded corner
        // can be treated as empty (the home menu), matching the tap fall-through.
        val padDp = if (pitch.capped) 0f else 8f
        val cellWVal = if (pitch.capped) pitch.pitchW else ((pitch.blockW - 2 * padDp) / grid.columns)
        val cellHVal = if (pitch.capped) pitch.pitchH else ((pitch.blockH - 2 * padDp) / rows)
        val restingCellsNow = if ((LocalRestingCellsHolder.current?.bannerSlotPx ?: 0) > 0) {
            val restPitch = HomeGeometry.pitch(availW, availH + (LocalRestingCellsHolder.current?.bannerSlotPx ?: 0) / densityScale, grid.columns, rows, widthClass, densityScale)
            val restH = if (restPitch.capped) restPitch.pitchH else ((restPitch.blockH - 2 * padDp) / rows)
            RestingCells(cellWVal, cellHVal, restH)
        } else null
        val restingHolderHere = LocalRestingCellsHolder.current
        androidx.compose.runtime.SideEffect { restingHolderHere?.let { it.cells = restingCellsNow } }
        val cardShapes by rememberUpdatedState(live.map { l ->
            val p = l.placement
            val (hostW, hostH) = HomeGeometry.widgetHostSizeDp(p.w, p.h, cellWVal, cellHVal)
            val (offX, offY) = HomeGeometry.widgetHostOffsetDp(p.w, p.h, cellWVal, cellHVal)
            val left = originX + padDp + p.x * cellWVal + offX
            val top = originY + padDp + p.y * cellHVal + offY
            val radius = CardSizing.tokens(minOf(cellWVal, cellHVal).toDouble()).radiusCard.toFloat()
            floatArrayOf(left, top, hostW, hostH, radius)
        })
        Box(
            Modifier.fillMaxSize().pointerInput(grid, pitch, originX, originY, rtl, live) {
                detectTapGestures(onLongPress = { pos ->
                    val cell = GridHit.cellInBlock(
                        pos.x, pos.y,
                        originX * density, originY * density,
                        pitch.blockW * density, pitch.blockH * density,
                        grid.columns, rows, rtl,
                    )
                    val d = density
                    val onCorner = cardShapes.any { a ->
                        GridHit.inRoundedCorner(pos.x, pos.y, a[0] * d, a[1] * d, a[2] * d, a[3] * d, a[4] * d)
                    }
                    if (cell == null || cell !in occupied || onCorner) onEmpty()
                })
            },
        ) {
            val blockMod = Modifier
                .width(pitch.blockW.dp)
                .height(pitch.blockH.dp)
                .align(Alignment.Center)
                .onGloballyPositioned { if (drag.currentPageId.let { it == null || it == page.id }) drag.gridRect = it.boundsInRoot() } // #328: other pages stay composed while dragging
            // #142: consent / live tiles span cells inside the placed block (Compact keeps the 8.dp pad).
            val cellWDp = cellWVal.dp
            val cellHDp = cellHVal.dp
            val baseXDp = (originX + padDp).dp
            val baseYDp = (originY + padDp).dp
            // #362 RW-2: a card picture's `overflow` ink, under the app grid and every card: decorative (no pointer input, no
            // semantics), inside this page so it moves with it, and clipped to the pager's slot (the page's bounds).
            val stackLive = stacks.mapNotNull { (it.active as? WidgetStackUi.ActiveMember.LiveCard)?.live }
            if (cards != null && (live.isNotEmpty() || stackLive.isNotEmpty())) Box(Modifier.fillMaxSize().clipToBounds()) {
                (live + stackLive).forEach { l ->
                    val p = l.placement
                    val (hostW, hostH) = HomeGeometry.widgetHostSizeDp(p.w, p.h, cellWDp.value, cellHDp.value)
                    val (offX, offY) = HomeGeometry.widgetHostOffsetDp(p.w, p.h, cellWDp.value, cellHDp.value)
                    cards.view(l.id)?.let { v ->
                        key("overflow-" + l.id) {
                            CardOverflowArt(v, minOf(cellWDp.value, cellHDp.value), cards.pictures,
                                Modifier.offset(baseXDp + cellWDp * p.x + offX.dp, baseYDp + cellHDp * p.y + offY.dp).size(hostW.dp, hostH.dp))
                        }
                    }
                }
            }
            Column(blockMod.padding(if (pitch.capped) 0.dp else 8.dp)) {
                for (y in 0 until rows) {
                    Row(Modifier.fillMaxWidth().weight(1f)) {
                        for (x in 0 until grid.columns) {
                            // When pitchH < 48, a centred min-touch expansion climbs into the title bar
                            // and Android a11y clips the {page} clickable to ~45 dp (split-phone-v1
                            // home1.xml: clickable 73×45 while content stays 48). Grow short cells'
                            // hit target to 48 dp downward only (Grace #201 T4).
                            // Skip clipToBounds on short cells: clipped semantics bounds are re-inflated
                            // centred to 48 dp, which undoes top alignment and re-invades the title bar.
                            // Box centres an oversized requiredHeight child even with TopCenter; offset
                            // by half the overflow so the 48 dp hit band starts at the cell top.
                            val shortCell = cellH < HomeGeometry.MIN_TOUCH_DP
                            val shortOverflow = if (shortCell) {
                                ((HomeGeometry.MIN_TOUCH_DP - cellH) / 2f).coerceAtLeast(0f)
                            } else 0f
                            // #228: the lifted tile is drawn by the root DragOverlay, so its cell clips like any other.
                            Box(
                                Modifier.weight(1f).fillMaxHeight().then(
                                    if (HomeGeometry.clipsCell(cellH)) Modifier.clipToBounds() else Modifier,
                                ).then(
                                    if (editing) Modifier.border(1.dp, Color(0x29FFFFFF), RoundedCornerShape(8.dp)) else Modifier,
                                ).then(
                                    if (byCell[x to y] != null) Modifier.semantics {
                                        isTraversalGroup = true
                                        traversalIndex = gridTraversalIndex(x, y, grid.columns)
                                    } else Modifier,
                                ),
                                contentAlignment = Alignment.TopCenter,
                            ) {
                                byCell[x to y]?.let { r ->
                                    val tight = !drawLabels && cellH < HomeGeometry.ICON_FALLBACK_DP + HomeGeometry.CONTENT_PAD_DP
                                    val pad = if (tight) Modifier else Modifier.padding(2.dp)
                                    val actions = a11y(r, TilePlace.PAGE)
                                    // #228: what the root DragOverlay draws while this tile is lifted (the same composables,
                                    // no gesture or semantics); it fills the tile node's bounds, like the content below.
                                    val visual: @Composable () -> Unit = if (shortCell) {
                                        { Box(Modifier.fillMaxSize().then(pad)) { Tile(r, apps, Modifier.fillMaxWidth().height(cellH.dp), showLabel = true, iconDp = iconDp, drawLabel = drawLabels, tight = tight) } }
                                    } else {
                                        { Tile(r, apps, Modifier.fillMaxSize().then(pad), showLabel = true, iconDp = iconDp, drawLabel = drawLabels, tight = tight) }
                                    }
                                    // #440: keyboard-focusable in Tab order (Enter opens it, a held Enter opens its sheet).
                                    val core = with(drag) {
                                        Modifier.tile(r, canDrag = true, onClick = { onOpen(r) }, onLongClick = { onLong(r) }, actions = actions, visual = visual)
                                    }.tileKeys({ onOpen(r) }, { onLong(r) }, Modifier.tabStop(stops, "i:" + r.item.id).stopId(tab, "i:" + r.item.id))
                                    if (shortCell) {
                                        Box(
                                            Modifier
                                                .fillMaxWidth()
                                                .requiredHeight(HomeGeometry.MIN_TOUCH_DP.dp)
                                                .offset(y = shortOverflow.dp)
                                                .then(core)
                                                .then(pad),
                                        ) {
                                            // #235: centre the icon in the cell, not in the taller hit band.
                                            Tile(
                                                r, apps,
                                                Modifier.fillMaxWidth().height(cellH.dp),
                                                showLabel = true,
                                                iconDp = iconDp,
                                                drawLabel = drawLabels,
                                                tight = tight,
                                            )
                                        }
                                    } else {
                                        Tile(
                                            r, apps,
                                            Modifier.fillMaxSize().then(core).then(pad),
                                            showLabel = true,
                                            iconDp = iconDp,
                                            drawLabel = drawLabels,
                                            tight = tight,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            // §17.8 / L13: host size capped at span × 80 × 1.5 and centred in the span.
            tiles.forEach { t ->
                val p = t.placement
                // #498: a consent tile draws no card or widget content, so the k <= 1.5 cap (§17.8) does not apply: it fills its cells
                // (less its own 2 dp frame padding), at any pitch. A landscape 2x1 was capped to 240 dp (630 px on the A51) in the middle of its wider span.
                val (hostW, hostH) = HomeGeometry.consentTileSizeDp(p.w, p.h, cellWDp.value, cellHDp.value)
                ConsentTile(
                    t, onReview = { onTile(t) },
                    modifier = Modifier.offset(baseXDp + cellWDp * p.x, baseYDp + cellHDp * p.y).size(hostW.dp, hostH.dp)
                        .semantics { isTraversalGroup = true; traversalIndex = gridTraversalIndex(p.x, p.y, grid.columns) }
                        .tabStop(stops, "t:" + (t.id ?: "${p.x},${p.y}")).stopId(tab, "t:" + (t.id ?: "${p.x},${p.y}")),
                    onLongPress = { onWidgetLong(WidgetSheetFor(t, null)) },
                    actions = t.id?.let { elementActions(it, ElementKind.CONSENT_TILE) }.orEmpty(),
                )
            }
            live.forEach { l ->
                val p = l.placement
                val (hostW, hostH) = HomeGeometry.widgetHostSizeDp(p.w, p.h, cellWDp.value, cellHDp.value)
                val (offX, offY) = HomeGeometry.widgetHostOffsetDp(p.w, p.h, cellWDp.value, cellHDp.value)
                val view = cards?.view(l.id)
                if (cards != null && view != null) {
                    // #362 RW-2: the card renderer; `LiveCardTarget` stays for a card the renderer can't parse.
                    CardTile(
                        view, minOf(cellWDp.value, cellHDp.value),
                        focusTrack = tab?.let { it to ("l:" + l.id) },
                        modifier = Modifier.offset(baseXDp + cellWDp * p.x + offX.dp, baseYDp + cellHDp * p.y + offY.dp).size(hostW.dp, hostH.dp)
                            .semantics { isTraversalGroup = true; traversalIndex = gridTraversalIndex(p.x, p.y, grid.columns) },
                        tabStop = Modifier.tabStop(stops, "l:" + l.id, card = true).stopId(tab, "l:" + l.id), tabTail = Modifier.tabTail(stops, "l:" + l.id), tabRev = Modifier.tabRev(stops, "l:" + l.id),
                        pictures = cards.pictures,
                        onLongPress = { onWidgetLong(WidgetSheetFor(null, l)) }, onPermissions = { onPermissions(l.id) },
                        onReload = { cards.reload(l.id) }, onTap = { t, path -> cards.tap(l.id, t, path) }, appIcon = cards::appIcon,
                        actions = elementActions(l.id, ElementKind.LIVE_CARD),
                    )
                } else LiveCardTarget(
                    l, onLongPress = { onWidgetLong(WidgetSheetFor(null, l)) }, onPermissions = { onPermissions(l.id) },
                    modifier = Modifier.offset(baseXDp + cellWDp * p.x + offX.dp, baseYDp + cellHDp * p.y + offY.dp).size(hostW.dp, hostH.dp)
                        .semantics { isTraversalGroup = true; traversalIndex = gridTraversalIndex(p.x, p.y, grid.columns) }
                        .tabStop(stops, "l:" + l.id).stopId(tab, "l:" + l.id),
                    actions = elementActions(l.id, ElementKind.LIVE_CARD),
                )
            }
            // #300: hosted widgets, same capped host size; the cell size goes to status.json's §16.5 size check.
            val cellReport by rememberUpdatedState(onCell)
            LaunchedEffect(cellWDp, cellHDp) { cellReport(cellWDp.value, cellHDp.value) }
            // #479: by id, not by position. Without a key, removing or moving one widget shifts the next one into its slot, which
            // tears down that widget's view (and rebuilds it in the slot before) while focus is moving between them.
            hosted.forEach { t -> key(t.id) {
                val p = t.placement
                // #442: a bound widget is a Tab stop too: the chain enters its view (see hostedEntry), not the cell.
                val bound = t.state == dev.nasawa.configlauncher.hosted.HostedWidgets.State.BOUND && t.appWidgetId != null && runtime != null
                val hostKey = "h:" + t.id
                // A placeholder is a Compose tab stop and can take focus; a bound view starts unfocusable until it reports a control.
                if (!bound) stops?.setCanFocus(hostKey, true)
                // #466 follow-up: the drawn tile is at least the provider's minimum in dp (never more than its cells).
                val (provMinW, provMinH) = runtime?.providerMinDp(t.pkg, t.cls) ?: (0f to 0f)
                val (hostW, hostH) = HomeGeometry.widgetHostSizeDp(p.w, p.h, cellWDp.value, cellHDp.value, provMinW, provMinH)
                val (offX, offY) = HomeGeometry.widgetHostOffsetDp(p.w, p.h, cellWDp.value, cellHDp.value, provMinW, provMinH)
                HostedWidgetCell(t, runtime, hostW, hostH, onLong = { onHostedLong(t) }, onTap = onHostedTap(t),
                    modifier = Modifier.offset(baseXDp + cellWDp * p.x + offX.dp, baseYDp + cellHDp * p.y + offY.dp).size(hostW.dp, hostH.dp)
                        .semantics { isTraversalGroup = true; traversalIndex = gridTraversalIndex(p.x, p.y, grid.columns) }
                        .then(if (bound) Modifier else Modifier.tabStop(stops, hostKey)).stopId(tab, hostKey),
                    actions = elementActions(t.id, ElementKind.APP_WIDGET),
                    entry = Modifier.hostedEntry(stops, hostKey), before = Modifier.hostedEdge(stops, hostKey, forward = false),
                    after = Modifier.hostedEdge(stops, hostKey, forward = true),
                    onTabFocusable = { stops?.setCanFocus(hostKey, it) }, onPage = onPage,
                    onHostView = { v -> tab?.setHostView(hostKey, v) })
            } }
            // #474 S4: widget stack containers compose ONLY their active member, with dots pill, crossfade, TalkBack, keyboard Left/Right, and focus parking.
            stacks.forEach { s ->
                key("stack-" + s.id) {
                    WidgetStackCell(
                        stack = s,
                        cellWDp = cellWDp,
                        cellHDp = cellHDp,
                        baseXDp = baseXDp,
                        baseYDp = baseYDp,
                        columns = grid.columns,
                        reducedMotion = reducedMotion,
                        runtime = runtime,
                        cards = cards,
                        stops = stops,
                        tab = tab,
                        onPage = onPage,
                        onSelect = onStackSelect,
                        onStackLong = onStackLong,
                        onTileTap = onTile,
                        onHostedTap = onHostedTap,
                        onPermissions = onPermissions,
                        elementActions = elementActions,
                        memberLabel = memberLabel,
                    )
                }
            }
            // #303 §16.7.2: in edit mode a widget or card is dragged by its whole span (on top, so the widget's own
            // touches pause while editing); it lands only on a fully free rectangle, in one write.
            if (editing) {
                @Composable fun target(id: String, p: dev.nasawa.configlauncher.config.Elements.Placement, onLongPress: () -> Unit) =
                    ElementDragTarget(p, cellWDp, cellHDp, baseXDp, baseYDp, rtl, selected = id == selected,
                        canDrop = { pg, x, y -> canDropElement(id, pg, x, y) }, onDrop = { pg, x, y -> onDropElement(id, pg, x, y) }, onLong = onLongPress,
                        onTap = { onSelectElement(id) }, id = id, drag = drag)
                hosted.forEach { t -> key("drag-" + t.id) { target(t.id, t.placement) { onHostedLong(t) } } }
                live.forEach { l -> key("drag-" + l.id) { target(l.id, l.placement) { onWidgetLong(WidgetSheetFor(null, l)) } } }
                tiles.forEach { t -> t.id?.let { id -> key("drag-$id") { target(id, t.placement) { onWidgetLong(WidgetSheetFor(t, null)) } } } }
                // #474 S5 (§7.8): edit mode wraps the whole stack (dot pill stays visible underneath; no inline ×; members never dragged independently).
                stacks.forEach { s -> key("drag-" + s.id) { target(s.id, s.placement) { onStackLong(s) } } }
                // #344: an element brought here from another page by an edge hold: its outline on this page.
                ElementDropPreview(drag, page.id, (hosted.map { it.id } + live.map { it.id } + tiles.mapNotNull { it.id } + stacks.map { it.id }).toSet(),
                    cellWDp, cellHDp, baseXDp, baseYDp)
                // #304 / #474 S5: the selected element or stack gets its frame and drag-resize handles, on top of everything else.
                val sel = selected?.let { id -> (hosted.firstOrNull { it.id == id }?.placement ?: live.firstOrNull { it.id == id }?.placement
                    ?: tiles.firstOrNull { it.id == id }?.placement ?: stacks.firstOrNull { it.id == id }?.placement)?.let { id to it } }
                sel?.let { (id, p) ->
                    val b = resizeBounds(id) ?: ElementInfo.Limits(p.w, p.w, p.h, p.h)
                    key("resize-$id") {
                        ResizeFrame(p, b, grid.columns, rows, cellWDp, cellHDp, baseXDp, baseYDp, availW.dp, availH.dp, rtl, reducedMotion,
                            free = { x, y, w, h -> canResize(id, x, y, w, h) }, onActive = onResizeActive,
                            onResize = { r -> onResizeElement(id, r) })
                    }
                }
            }
        }
    }
}

@Composable
internal fun PageDots(count: Int, current: Int, modifier: Modifier = Modifier) {
    // §1.3: not tappable. §12 "Page 2 of 3", announced politely after a jump.
    // #436: digits follow the resolved resource (#431), not the device locale.
    val desc = ResourceLocale.string(LocalContext.current, R.string.page_of, current + 1, count)
    Row(modifier.fillMaxWidth().semantics(mergeDescendants = true) { contentDescription = desc; liveRegion = LiveRegionMode.Polite }.padding(4.dp),
        horizontalArrangement = Arrangement.Center) {
        repeat(count) { i ->
            Box(Modifier.padding(3.dp).size(6.dp).background(if (i == current) Color.White else Color.DarkGray, RoundedCornerShape(3.dp)))
        }
    }
}

@Composable
internal fun Dock(items: List<ResolvedItem>, apps: InstalledApps, drag: DragController, onOpen: (ResolvedItem) -> Unit, onLong: (ResolvedItem) -> Unit, a11y: (ResolvedItem, TilePlace) -> List<CustomAccessibilityAction>, tab: HomeTab? = null) {
    val res = androidx.compose.ui.platform.LocalResources.current
    // #449: dock items are focus-return stops (`d:<id>`), in dock order.
    androidx.compose.runtime.SideEffect { tab?.setDock(items.map { it.item.id }) }
    Row(
        Modifier.fillMaxWidth().padding(8.dp).heightIn(min = 64.dp).onGloballyPositioned { drag.dockRect = it.boundsInRoot() }.background(Color(0x22FFFFFF), RoundedCornerShape(20.dp)).padding(6.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
    ) {
        items.forEachIndexed { index, r ->
            // #449: keyed by id, so removing an item does not reuse the next item's node (its focus-return id stays attached).
            androidx.compose.runtime.key(r.item.id) { Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { with(drag) { Tile(r, apps, Modifier.tile(r, canDrag = true, onClick = { onOpen(r) }, onLongClick = { onLong(r) }, actions = a11y(r, TilePlace.DOCK),
                    visual = { Tile(r, apps, Modifier.fillMaxSize(), showLabel = false, iconDp = HomeGeometry.ICON_DP) })
                    .semantics { contentDescription = res.getString(R.string.a11y_dock_item, Labels.clean(r.title)) }
                    // #440: keyboard-focusable, in Tab order after the grid (the first item is where the grid's last stop leads).
                    .tileKeys({ onOpen(r) }, { onLong(r) }, tab?.dockItem(index, items.size, r.item.id) ?: Modifier), showLabel = false, iconDp = HomeGeometry.ICON_DP) } } }
            }
        if (items.isEmpty()) Text(stringResource(R.string.dock_empty), color = Color.Gray, style = MaterialTheme.typography.labelSmall, modifier = Modifier.align(Alignment.CenterVertically))
    }
}

/**
 * One app or folder cell. [onWallpaper]: true on home (grid, dock), where the label is white with the label shadow
 * and the `Label backdrop` scrim (§12.1, it doesn't follow the theme); false on a themed surface (the drawer sheet,
 * the folder dialog), where it's the home theme's `onSurface` with no shadow or scrim, so it reads in light mode (#182).
 * [iconDp] / [showLabel]: §1.5 icon ladder (56 + label → 48 + label → 48, label hidden). The grid picks one step for
 * every cell; the dock always passes 56 dp with no label.
 * [tight]: §1.5 step 4 — cell too short for content-pad + 48 dp icon; drop tile pad and centre the icon so it
 * fills the cell without spilling into the neighbour (Pragma #201).
 */
@Composable
fun Tile(r: ResolvedItem, apps: InstalledApps, modifier: Modifier = Modifier, showLabel: Boolean = true, onWallpaper: Boolean = true, onClick: (() -> Unit)? = null, iconDp: Int = TileLabel.ICON_DP, drawLabel: Boolean = showLabel, tight: Boolean = false) {
    val label = Labels.clean(r.title)
    val style = TileLabel.style(MaterialTheme.typography.labelSmall, onWallpaper)
    val labelColor = TileLabel.color(onWallpaper, MaterialTheme.colorScheme)
    val backdrop = onWallpaper && LocalLabelBackdrop.current
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    val pad = if (tight) Modifier else Modifier.padding(4.dp)
    BoxWithConstraints(
        modifier.then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).then(pad).alpha(if (r.missing || r.app?.paused == true) 0.4f else 1f),
        contentAlignment = if (tight || !drawLabel) Alignment.Center else Alignment.TopCenter,
    ) {
        // [showLabel]: this tile has a name (false on the dock). [drawLabel]: §1.5 ladder still drawing it.
        // When the name is hidden, TalkBack keeps it via contentDescription (§12).
        val fits = !constraints.hasBoundedHeight || maxHeight >= iconDp.dp + TileLabel.height(measurer, label, style, backdrop)
        val whole = showLabel && drawLabel && fits
        // Cap the icon to the cell so density rounding can't push a 48 dp glyph past the neighbour.
        val iconSize = if (constraints.hasBoundedHeight || constraints.hasBoundedWidth) {
            val maxSide = minOf(
                if (constraints.hasBoundedWidth) maxWidth.value.toInt() else iconDp,
                if (constraints.hasBoundedHeight) maxHeight.value.toInt() else iconDp,
            ).coerceAtLeast(0)
            minOf(iconDp, maxSide)
        } else iconDp
        Column(
            // #235: the label-less node fills the tile, icon centred, so a clamped icon doesn't shrink the labelled bounds.
            if (showLabel && !whole) Modifier.fillMaxSize().semantics { contentDescription = label } else Modifier,
            verticalArrangement = if (showLabel && !whole) Arrangement.Center else Arrangement.Top,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (r.item is FolderItem) FolderIcon(r, apps, iconSize) else AppIconImage(r.app, apps, iconSize)
            if (whole) Text(
                label, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
                style = style, color = labelColor,
                modifier = Modifier.widthIn(max = TileLabel.MAX_WIDTH_DP.dp).then(LabelBackdrop.modifier(backdrop)),
            )
        }
    }
}

/** The grid label's size rules (ux.md §12 / §1.5): one line, at most 76 dp wide, under a 56 dp icon (48 on the ladder). */
object TileLabel {
    const val ICON_DP = HomeGeometry.ICON_DP
    const val MAX_WIDTH_DP = 76

    /** White on the wallpaper (§12.1); the theme's `onSurface` on the drawer sheet and in the folder dialog. */
    fun color(onWallpaper: Boolean, scheme: androidx.compose.material3.ColorScheme): Color = if (onWallpaper) Color.White else scheme.onSurface

    /** The label shadow on the wallpaper only; a themed surface gets plain text. */
    fun style(base: androidx.compose.ui.text.TextStyle, onWallpaper: Boolean): androidx.compose.ui.text.TextStyle =
        if (onWallpaper) base.copy(shadow = LabelShadow.shadow) else base

    /** The height one whole label line needs at this font scale, the Label backdrop's 2 dp top and bottom included. */
    @Composable
    fun height(measurer: androidx.compose.ui.text.TextMeasurer, label: String, style: androidx.compose.ui.text.TextStyle, backdrop: Boolean): androidx.compose.ui.unit.Dp {
        val density = androidx.compose.ui.platform.LocalDensity.current
        val px = remember(label, style, density, backdrop) {
            measurer.measure(label, style, maxLines = 1, softWrap = false,
                constraints = androidx.compose.ui.unit.Constraints(maxWidth = with(density) { MAX_WIDTH_DP.dp.roundToPx() })).size.height
        }
        return with(density) { px.toDp() } + if (backdrop) 4.dp else 0.dp
    }
}

@Composable
internal fun AppIconImage(app: InstalledApp?, apps: InstalledApps, sizeDp: Int) {
    val bmp = remember(app) { app?.let { apps.icon(it, 144) } }
    if (bmp != null) Image(bmp.asImageBitmap(), null, Modifier.size(sizeDp.dp))
    else Box(Modifier.size(sizeDp.dp).background(Color.DarkGray, RoundedCornerShape(12.dp)))
}

@Composable
private fun FolderIcon(r: ResolvedItem, apps: InstalledApps, sizeDp: Int = HomeGeometry.ICON_DP) {
    val inner = (sizeDp * 17 / 48).coerceAtLeast(12)
    Box(Modifier.size(sizeDp.dp).background(Color(0x33FFFFFF), RoundedCornerShape(14.dp)).padding((sizeDp * 5 / 48).coerceAtLeast(3).dp)) {
        Column {
            r.children.take(4).chunked(2).forEach { row ->
                Row { row.forEach { c -> Box(Modifier.padding(1.dp)) { AppIconImage(c.app, apps, inner) } } }
            }
        }
    }
}

/** Which widget the long-press sheet is for: a consent [tile] or a [live] card (exactly one is set). */
data class WidgetSheetFor(val tile: ConsentUi.Tile?, val live: ConsentUi.Live?) {
    /** This widget's stop in the page's Tab chain (#439), the key its focus is returned to. */
    internal fun stopKey(): String = live?.let { "l:" + it.id }
        ?: tile?.let { "t:" + (it.id ?: "${it.placement.x},${it.placement.y}") } ?: ""

    val name: String get() = consentText(tile?.title ?: live?.title) ?: tile?.id ?: live?.id ?: ""
}

/**
 * Row-major TalkBack order of one grid item (#429), counted from the reading start of its row: column [x] in LTR, and in
 * RTL (where column 0 is on the right) the same column counted from the right. A spanning card or widget counts from its
 * logical start column. Compose's geometry sort already reads a row right-to-left in RTL, but the final stable sort by
 * traversalIndex overrides it, so every grid item carries its row-major index.
 */
internal fun gridTraversalIndex(x: Int, y: Int, columns: Int): Float = (y * columns + x).toFloat()

/** #429: chrome traversal groups. Top bar first, then the pager, page dots, then the dock; #481: then the snackbars. */
internal const val HOME_TOP_BAR_TRAVERSAL = 0f
internal const val HOME_PAGER_TRAVERSAL = 1f
internal const val HOME_PAGE_DOTS_TRAVERSAL = 1.5f
internal const val HOME_DOCK_TRAVERSAL = 2f
/** #481: the snackbars (the Undo snackbar's message, Undo and ×) right after the dock, as in the Tab order. */
internal const val HOME_SNACKBAR_TRAVERSAL = 3f

/** Marks a home chrome region as one TalkBack traversal group at [index]. */
internal fun Modifier.homeTraversalGroup(index: Float): Modifier = this.semantics {
    isTraversalGroup = true
    traversalIndex = index
}

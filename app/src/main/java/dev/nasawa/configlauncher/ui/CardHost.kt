package dev.nasawa.configlauncher.ui

import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Snackbar
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.nasawa.configlauncher.R
import dev.nasawa.configlauncher.card.CardChrome
import dev.nasawa.configlauncher.card.CardLinks
import dev.nasawa.configlauncher.card.CardResolve
import dev.nasawa.configlauncher.card.CardSpec
import dev.nasawa.configlauncher.config.Bindings
import dev.nasawa.configlauncher.config.Elements
import dev.nasawa.configlauncher.consent.ConsentStore
import dev.nasawa.configlauncher.model.LauncherConfig
import dev.nasawa.configlauncher.fetch.RefreshScheduler
import dev.nasawa.configlauncher.store.ConfigEngine
import dev.nasawa.configlauncher.widgetdata.WidgetDataReader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/** #362 RW-2 link confirm sheet input: the tap that needs asking about. */
class LinkAsk(val cardId: String, val cardName: String, val ask: CardLinks.Decision.Confirm)

/** What a card tile needs from the phone beyond its data: ambient values that `{battery}`, `{nextAlarm}` and `{time}` read. */
class CardAmbient(val is24Hour: Boolean, val batteryPercent: Int?, val charging: Boolean, val full: Boolean, val plugged: Boolean, val nextAlarm: Instant?, val zone: ZoneId = ZoneId.systemDefault(), val locale: Locale = Locale.getDefault())

/**
 * #362 RW-2: the state behind the live cards on home: one card's view, its taps (link, app, reload), the confirm sheet,
 * the refused-tap snackbar and the polite reload announcement. Created once for the home screen by [rememberCardHost];
 * the clock comes in as [now] (never read here) so tests can pin it.
 */
@Stable
class CardHost internal constructor(
    private val context: Context,
    private val scope: CoroutineScope,
    private val engine: ConfigEngine,
    private val consent: ConsentStore?,
    private val onConsentChanged: () -> Unit = { scope.launch(kotlinx.coroutines.Dispatchers.IO) { engine.consentChanged() } },
    val pictures: CardPictures = NoPictures,
    /** At least this long between starting a reload and showing its result (ux.md §17.14: 400 ms, none with reduced motion). */
    private val minReloadMs: Long = 400,
    private val reducedMotion: () -> Boolean = { false },
    /** Below [dev.nasawa.configlauncher.config.Elements.FL_FETCH] the fetched answers are never bound. Tests build at 7. */
    private val featureLevel: Int = dev.nasawa.configlauncher.config.Elements.FEATURE_LEVEL,
    private val startActivity: (Intent) -> Boolean = { i -> runCatching { context.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess },
) {
    // State, so a tile that reads them redraws when the file, the data, the tick or the ambient values change.
    var config by mutableStateOf(LauncherConfig(pages = emptyList()))
    var snapshots by mutableStateOf<Map<String, WidgetDataReader.Snapshot>>(emptyMap())
    /** #369 RW-9b: the scheduler's last good answers (element id → source name → JSON). State, so a card with a `{fetch:…}` token redraws when one changes. */
    var fetched by mutableStateOf<Map<String, Map<String, kotlinx.serialization.json.JsonElement>>>(emptyMap())
    /** #369 RW-9b: when each source's last good answer finished (element id -> source name -> wall-clock ms), the `as of` fallback. */
    var fetchedAt by mutableStateOf<Map<String, Map<String, Long>>>(emptyMap())
    /** #369 RW-9b: element id -> sources that have never had a good answer and whose attempt failed (stale at once, no as-of). */
    var neverGood by mutableStateOf<Map<String, Set<String>>>(emptyMap())
    var now by mutableStateOf(Instant.EPOCH)
    /** RW-10: the secret rows and statuses. Null (a test, or below level 7) shows no status. */
    var secrets: dev.nasawa.configlauncher.consent.SecretActions? = null
    /** Bumps when a value or an OK changes, so a card that reads its status redraws. */
    var secretTick by mutableStateOf(0)
    /** #371 TOFU M4: waiting self-signed certificate states, for the live card's status line. */
    var certWaits: dev.nasawa.configlauncher.fetch.CertWaits? = null
    /** Bumps when a certificate wait is recorded, cleared, or pruned, so affected cards redraw. */
    var certTick by mutableStateOf(0)
    var ambient by mutableStateOf(CardAmbient(true, null, false, false, false, null))

    /** `ui.openDrawer`: set by the home screen, which owns the drawer. The argument is the tap's `keyboard` (true unless the file says false). */
    var openDrawer: (Boolean) -> Unit = {}

    var linkAsk by mutableStateOf<LinkAsk?>(null)
        private set
    var snack by mutableStateOf<String?>(null)
        private set
    private var reloading by mutableStateOf(emptySet<String>())
    private var announced by mutableStateOf<Pair<String, String>?>(null)

    private fun element(id: String) = Elements.walk(config, featureLevel).firstOrNull { it.id == id }?.element

    /**
     * Recheck 21 slice 3: a stack member has no `w`/`h` of its own (the stack owns the size), so it parses as 1×1. The stack's
     * placement gives the member its size, so the layout choice, the `as of` header and the size cue use the stack's w×h.
     */
    fun spec(id: String): CardSpec.Spec? {
        val e = Elements.walk(config, featureLevel).firstOrNull { it.id == id } ?: return null
        val s = CardSpec.parse(e.element) ?: return null
        val p = e.placement
        return if (e.stackId != null && p != null) s.copy(w = p.w, h = p.h) else s
    }

    fun env(id: String): Bindings.Env = Bindings.Env(
        now = now, zone = ambient.zone, locale = ambient.locale, is24Hour = ambient.is24Hour,
        data = snapshots[id]?.data?.root, fetch = Bindings.fetchEnv(fetched[id], featureLevel), batteryPercent = ambient.batteryPercent, charging = ambient.charging, full = ambient.full, plugged = ambient.plugged, nextAlarm = ambient.nextAlarm,
    )

    /** What the as-of and stale chrome reads beyond [env] (RW-9b): kept apart so an answer with the same values and a new time doesn't change what the layout draws from. Empty below FL_FETCH. */
    fun fetchTimes(id: String): CardChrome.FetchTimes =
        if (featureLevel < Elements.FL_FETCH) CardChrome.FetchTimes.None
        else CardChrome.FetchTimes(Bindings.fetchedAtEnv(fetchedAt[id], featureLevel), neverGood[id].orEmpty())

    private val statusCache = HashMap<String, dev.nasawa.configlauncher.consent.SecretStates.CardStatus?>()
    private var statusAt = -1
    private var statusConfig: LauncherConfig? = null

    /** RW-10: the status of the card's secrets (its declared `secret` lines against the store and the http OKs), or null. */
    fun secretStatus(id: String): dev.nasawa.configlauncher.consent.SecretStates.CardStatus? {
        val tick = secretTick
        val s = secrets?.takeIf { it.enabled && featureLevel >= Elements.FL_FETCH } ?: return null
        val e = element(id) ?: return null
        // The store opens a record to answer, so one answer per card is kept until a value, an OK, an approval or the card changes.
        if (statusAt != tick || statusConfig !== config) { statusCache.clear(); statusAt = tick; statusConfig = config }
        if (id !in statusCache) statusCache[id] = s.cardStatus(dev.nasawa.configlauncher.consent.Consent.lines(e, featureLevel))
        return statusCache[id]
    }

    /** #371 TOFU M4: the certificate wait status for card [id]'s declared `https://` origins, or null. */
    fun certStatus(id: String): CardCertStatus? {
        @Suppress("UNUSED_EXPRESSION") certTick
        val w = certWaits?.takeIf { featureLevel >= Elements.FL_FETCH } ?: return null
        val e = element(id) ?: return null
        val origins = dev.nasawa.configlauncher.consent.Consent.lines(e, featureLevel)
            .filter { it.startsWith(dev.nasawa.configlauncher.consent.Consent.NET) }
            .map { it.removePrefix(dev.nasawa.configlauncher.consent.Consent.NET) }
            .filter { it.startsWith("https://") }
        var needsPin: String? = null
        for (o in origins) {
            val seen = w.seen(o) ?: continue
            if (seen.why == dev.nasawa.configlauncher.fetch.CertWaits.Why.CertChanged) return CardCertStatus.CertChanged(o)
            if (needsPin == null) needsPin = o
        }
        return needsPin?.let { CardCertStatus.NeedsPin(it) }
    }

    /** The card as it should draw now, or null when it isn't a card this launcher can parse. */
    fun view(id: String): CardView? {
        val s = spec(id) ?: return null
        return CardView(s, env(id), snapshots[id]?.problem == true, id in reloading, announced?.takeIf { it.first == id }?.second, fetchTimes(id), snapshots[id]?.let { s -> (s.goodAt ?: s.readAt).let(Instant::ofEpochMilli) }, secretStatus(id), certStatus(id))
    }

    /** The name the long-press sheet and TalkBack use: the card's title, or its element id. */
    fun name(id: String): String = view(id)?.let { CardChrome.name(it.spec, it.env) } ?: id

    /** `as of 08:38` under the sheet title, or null when the data has no `updatedAt`. */
    fun asOf(id: String): String? {
        val v = view(id) ?: return null
        val f = CardChrome.freshness(v.spec, v.env, v.problem, v.fetch, v.fileReadAt)
        return f.asOf?.let { context.getString(R.string.card_as_of, CardChrome.clock(it, v.env)) }
    }

    fun canReload(id: String): Boolean = spec(id)?.hasReload == true

    fun appIcon(pkg: String, px: Int): ImageBitmap? = runCatching { context.packageManager.getApplicationIcon(pkg).toBitmap(px, px).asImageBitmap() }.getOrNull()

    /** A tap on a node of card [id] at [path] (the node's path in its layout). */
    fun tap(id: String, tap: CardSpec.Tap, path: String) {
        val spec = spec(id) ?: return
        if (!CardResolve.allowed(spec, tap)) return
        when (tap) {
            CardSpec.Tap.Reload -> reload(id)
            is CardSpec.Tap.OpenApp -> context.packageManager.getLaunchIntentForPackage(tap.pkg)?.let { startActivity(it) }
            is CardSpec.Tap.OpenUrl -> link(id, spec, tap.url, path)
            // #364: the launcher's own drawer; silent, nothing leaves the phone.
            is CardSpec.Tap.OpenDrawer -> openDrawer(tap.keyboard)
        }
    }

    private fun link(id: String, spec: CardSpec.Spec, template: String, nodePath: String) {
        val entry = Elements.walk(config, featureLevel).firstOrNull { it.id == id }
        val path = "${entry?.path ?: "elements[-1]"}.$nodePath.tap"
        val key = "$id|$nodePath"
        when (val d = CardLinks.decide(template, env(id), path, spec.source) { origin -> consent?.isAlwaysAllowed(id, origin) == true }) {
            is CardLinks.Decision.Refused -> {
                snack = context.getString(if (d.snackbar == CardLinks.Snackbar.Blocked) R.string.tap_link_blocked else R.string.tap_link_empty)
                scope.launch { engine.setTapWarning(key, d.warning) }
            }
            is CardLinks.Decision.Open -> { scope.launch { engine.setTapWarning(key, null) }; openUrl(d.url) }
            // One sheet at a time: a second tap while it's open does nothing.
            is CardLinks.Decision.Confirm -> { scope.launch { engine.setTapWarning(key, null) }; if (linkAsk == null) linkAsk = LinkAsk(id, CardChrome.name(spec, env(id)), d) }
        }
    }

    /** `Open` on the confirm sheet: ticking `Always allow` adds the scheme + host to this card's device-local list first. */
    fun confirmOpen(ask: LinkAsk, always: Boolean) {
        linkAsk = null
        if (always) { consent?.alwaysAllow(ask.cardId, ask.ask.alwaysOrigin); onConsentChanged() }
        openUrl(ask.ask.url)
    }

    fun cancelOpen() { linkAsk = null }

    /** Only ever `Intent(ACTION_VIEW, uri)` with http or https and CATEGORY_BROWSABLE: never `Intent.parseUri` (reflow-widgets.md §5.1). */
    private fun openUrl(url: String) {
        val uri = url.toUri()
        if (uri.scheme != "https" && uri.scheme != "http") return
        startActivity(Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE))
    }

    fun clearSnack() { snack = null }

    /** `ui.reload`: re-read the data file now. The header shows `Reloading…` for at least [minReloadMs], or swaps instantly with reduced motion; extra taps inside the 2 s window do nothing. */
    fun reload(id: String) {
        if (id in reloading || !canReload(id)) return
        reloading = reloading + id
        // #369: the card's `net.fetch` sources too, when the scheduler is live (null below FL_FETCH). A refused one says why, in a plain snackbar.
        when (engine.refetch?.invoke(id)) {
            RefreshScheduler.Reload.TooSoon -> snack = context.getString(R.string.reload_too_soon)
            is RefreshScheduler.Reload.AtCap -> snack = ResourceLocale.stringBidi(context, R.string.reload_hour_cap, context.resources.configuration.layoutDirection == android.view.View.LAYOUT_DIRECTION_RTL)
            else -> {}
        }
        scope.launch {
            val started = System.nanoTime()
            val r = engine.reloadWidget(id)
            val left = reloadHoldMs(reducedMotion(), minReloadMs) - (System.nanoTime() - started) / 1_000_000
            if (left > 0) delay(left)
            reloading = reloading - id
            val msg = when (r) {
                WidgetDataReader.Reload.Updated -> context.getString(R.string.reload_a11y_updated)
                WidgetDataReader.Reload.Same -> context.getString(R.string.reload_a11y_same)
                WidgetDataReader.Reload.Ignored -> null
            }
            if (msg != null) { announced = id to msg; delay(2000); if (announced?.first == id) announced = null }
        }
    }
}

/** The phone's 24-hour setting, read on the slow tick. Battery and next alarm come from [AmbientSources] (#364), not from here. */
internal fun readIs24Hour(c: Context): Boolean = android.text.format.DateFormat.is24HourFormat(c)

/** How often the home screen refreshes `now` and the 24-hour setting while it is showing: `as of` and stale are minute-precise. */
internal const val CARD_TICK_MS = 30_000L

/**
 * The card host for the home screen. [config] is the file showing; the host redraws when the data, the config or the
 * tick changes. [clock] is `Instant::now` in production.
 */
/** How long `Reloading…` is held (ux.md §17.14): [minReloadMs] (400 ms), or none with reduced motion. */
internal fun reloadHoldMs(reducedMotion: Boolean, minReloadMs: Long = 400L): Long = if (reducedMotion) 0L else minReloadMs

@Composable
fun rememberCardHost(
    engine: ConfigEngine, consent: ConsentStore?, config: LauncherConfig,
    pictures: CardPictures? = null, clock: () -> Instant = Instant::now,
    /** #369 RW-9b: the fetch scheduler's snapshots (null in a test that has none). */
    fetched: kotlinx.coroutines.flow.StateFlow<Map<String, Map<String, kotlinx.serialization.json.JsonElement>>>? = null,
    fetchedAt: kotlinx.coroutines.flow.StateFlow<Map<String, Map<String, Long>>>? = null,
    neverGood: kotlinx.coroutines.flow.StateFlow<Map<String, Set<String>>>? = null,
    /** Below FL_FETCH the fetched answers are never bound (the shipped level). A test builds at 7. */
    featureLevel: Int = Elements.FEATURE_LEVEL,
    /** RW-10: the secret store's view, for the status line. */
    secrets: dev.nasawa.configlauncher.consent.SecretActions? = null,
    /** #371 TOFU M4: waiting certificate states, for the live card's status line. */
    certWaits: dev.nasawa.configlauncher.fetch.CertWaits? = null,
): CardHost {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    val data by engine.widgetData.collectAsStateWithLifecycle()
    var tick by remember { mutableStateOf(0) }
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
        val job = scope.launch { while (true) { tick++; delay(CARD_TICK_MS) } }
        onPauseOrDispose { job.cancel() }
    }
    // #363: the real pictures unless a caller (a test) brings its own.
    val cache = remember(engine, scope) { CardPictureCache(scope, engine::readPicture, engine::pictureDecoded, onBudget = engine::setPictureBudgetNotes) }
    val folders by engine.pictureFolders.collectAsStateWithLifecycle()
    androidx.compose.runtime.LaunchedEffect(cache, folders) { cache.update(folders) }
    val shown = pictures ?: cache
    val host = remember(engine, consent, shown, featureLevel) { CardHost(ctx, scope, engine, consent, pictures = shown, reducedMotion = { ReducedMotion.on(ctx) }, featureLevel = featureLevel) }
    host.config = config
    host.snapshots = data
    host.secrets = secrets
    host.certWaits = certWaits
    // A value entered or forgotten, an OK given, or an approval changed: the status looks again.
    val secretNow = secrets?.version?.collectAsStateWithLifecycle(0)?.value
    val consentNow = consent?.version?.collectAsStateWithLifecycle()?.value
    host.secretTick = (secretNow ?: 0) + (consentNow ?: 0)
    val certNow = certWaits?.version?.collectAsStateWithLifecycle(0)?.value
    host.certTick = (certNow ?: 0) + (consentNow ?: 0)
    val fetchedNow = fetched?.collectAsStateWithLifecycle()?.value
    if (fetchedNow != null) host.fetched = fetchedNow
    val fetchedAtNow = fetchedAt?.collectAsStateWithLifecycle()?.value
    if (fetchedAtNow != null) host.fetchedAt = fetchedAtNow
    val neverGoodNow = neverGood?.collectAsStateWithLifecycle()?.value
    if (neverGoodNow != null) host.neverGood = neverGoodNow
    // Reading `tick` makes every tick a new `now`.
    @Suppress("UNUSED_EXPRESSION") tick
    host.now = remember(tick, data, config) { clock() }
    // #364: battery and next alarm are pushed by receivers registered while home is started; a value that didn't change makes no new CardAmbient.
    val sources = remember(ctx) { AmbientSources(AndroidAmbientPlatform(ctx.applicationContext)) }
    val values by rememberAmbientValues(sources)
    host.ambient = remember(tick, values) {
        CardAmbient(readIs24Hour(ctx), values.batteryPercent, values.charging, values.full, values.plugged, values.nextAlarm)
    }
    return host
}

/** The refused-link snackbar (4 s, no action, polite so TalkBack says it too). */
@Composable
fun CardHost.SnackbarHost(modifier: Modifier = Modifier) {
    val t = snack ?: return
    androidx.compose.runtime.LaunchedEffect(t) { delay(SHORT_SNACK_MS); clearSnack() }
    Snackbar(modifier.padding(8.dp).semantics { liveRegion = LiveRegionMode.Polite }) { Text(t) }
}

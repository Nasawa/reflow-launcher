package dev.nasawa.configlauncher.fetch

import dev.nasawa.configlauncher.config.Elements
import dev.nasawa.configlauncher.fetch.SourceFetcher.Outcome
import dev.nasawa.configlauncher.fetch.SourceFetcher.SourceRequest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.JsonElement

/**
 * When each `data.sources[]` source fetches (#369 RW-9, reflow-widgets.md §7): only while someone can see the card, never to wake
 * the phone. It decides *when* and *how often*; [SourceFetcher] does the fetch (approval, secrets, the request, what the answer means).
 *
 * **Inert below [Elements.FL_FETCH]**: a constructor parameter that defaults to [Elements.FEATURE_LEVEL]. Below it every call does
 * nothing, so no timer is set and nothing is fetched. Tests build it at 7. There is no runtime flag, setting, intent extra or broadcast.
 *
 * The rules, all pinned by tests with a fake clock, a manual timer and a manual starter (no real time, no sockets):
 * - **Gates ([Gates.open]).** Home started, screen on, keyguard down, home not covered by the drawer or a sheet, a validated network, and
 *   Data Saver not restricting it. Any gate closing cancels what is in flight and sets no timer. A source also needs its card on the
 *   page that has **settled** ([Gates.page]); off-page sources fetch when their page settles.
 * - **Timer.** Each source is due at `max(every, 60 s)`, jittered by plus or minus 10%, and then never under 60 s (the floor applies after the jitter), counted from when its last fetch ended. One
 *   wake-up covers all the sources (the next due time), and nothing is set while the gates are closed. A source that is already due when
 *   the gates open is fetched at once (the "glance"), one fetch per source.
 * - **Limits.** 2 in flight per canonical origin, 4 connections across the whole app, 5 s between starts to one origin, and at most 60
 *   starts per origin in the last hour. A source over a limit waits; a start that finds no fetch to do (a [Outcome.Wait]) is not counted.
 * - **Backoff.** Every failed fetch doubles that source's interval (x2, x4, x8, then it holds), at most one hour (never under the source's
 *   own interval). A success or a manual refresh resets it. A 401/403 ([Outcome.Rejected]) and a [Outcome.Wait] don't climb it: the source
 *   waits until [unblock] (a secret was entered, an OK was given) or the gates next open.
 * - **Manual refresh** ([reload], `ui.reload`): at most one per 10 s per widget, every source of the card that isn't waiting, now, with the
 *   backoff reset and the 5 s gap skipped (the in-flight and pool limits still hold). It counts toward the 60, and is refused when the
 *   origin is at the 60.
 *
 * No WorkManager, JobScheduler, AlarmManager, foreground service or push: the timer is whatever [Timer] the host gives, in this process.
 */
class RefreshScheduler(
    private val starter: Starter,
    private val timer: Timer,
    private val clock: () -> Long,
    private val clients: FetchClients? = null,
    private val random: () -> Double = Math::random,
    private val featureLevel: Int = Elements.FEATURE_LEVEL,
    /** Wall-clock ms, only to say when an answer arrived (`as of`, §7 `staleAfter`). [clock] is monotonic and can't be shown to a person. Tests pass the same fake. */
    private val wall: () -> Long = clock,
) {
    /** Starts one source's fetch off the caller's thread and calls [done] exactly once with the outcome (from any thread). */
    fun interface Starter { fun start(r: SourceRequest, done: (Outcome) -> Unit) }

    /** Runs [task] once after [delayMs]; the returned function cancels it. Never called with the gates closed. */
    fun interface Timer { fun schedule(delayMs: Long, task: Runnable): () -> Unit }

    /** What decides whether anything may fetch. All closed by default. [page] is the id of the page that has settled. */
    data class Gates(
        val started: Boolean = false, val screenOn: Boolean = false, val keyguardUp: Boolean = true, val covered: Boolean = false,
        val online: Boolean = false, val dataSaver: Boolean = false, val page: String? = null,
    ) {
        val open: Boolean get() = started && screenOn && !keyguardUp && !covered && online && !dataSaver
    }

    /** One source. [everyMs] is the file's `every` (default [DEFAULT_EVERY_MS]); the floor is applied here (the load-time warning for a smaller one is the validator's, `warn_fetch_every_clamped`). [sourcePath] is `elements[N].data.sources[i]`. */
    class Source(val name: String, val page: String, val everyMs: Long, val sourcePath: String, val request: SourceRequest) {
        val elementId: String get() = request.elementId
        val origin: String = dev.nasawa.configlauncher.config.Origins.ofUrl(request.url).orEmpty()
        internal val key: String get() = "$elementId/$name"
        /**
         * The 60 s floor's identity: url, headers, auth, approved origins and the resolved-secret fingerprint.
         * [elementIndex], [SourceRequest.sourceIndex], [sourcePath], [page], [everyMs] and [SourceRequest.widget] are not part of it,
         * so a moved card or a reshuffled layout keeps the timer.
         */
        internal fun sameRequestIdentity(o: Source) = request.sameRequestIdentity(o.request)
        /** The last-good answer's identity: url, headers (names case-insensitively), the auth declaration and approved origins. `every`, the paths and the resolved secret values aren't part of it. */
        internal fun sameIdentity(o: Source) = request.url == o.request.url && SourceRequest.sameHeaders(request.headers, o.request.headers) && request.auth == o.request.auth && request.approvedOrigins == o.request.approvedOrigins
        override fun toString() = "Source($key)"
    }

    /** What [reload] did. */
    sealed interface Reload {
        /** [count] sources of the card were started or queued. */
        data class Started(val count: Int) : Reload
        /** A second refresh of this widget inside 10 s: nothing happened. The snackbar says `Just refreshed. Try again in a few seconds.` */
        data object TooSoon : Reload
        /** Home isn't visible (a gate is closed), or the card is on a page that isn't showing. */
        data object NotVisible : Reload
        /** Every source of the card is waiting (a secret or an OK), already in flight, or the card has none. */
        data object NothingToFetch : Reload
        /** Every source that could run is on an origin that is at the hourly cap (60 starts in the last hour). [origins] are canonical. The snackbar says `Refresh limit reached. Try again later.` (TooSoon wins when both apply.) */
        data class AtCap(val origins: Set<String>) : Reload
    }

    private class State(var source: Source) {
        var due = Long.MIN_VALUE        // when it next fetches; the past means "as soon as the gates and limits allow"
        var failures = 0
        var waiting = false
        var running: Run? = null
        var lastBody: ByteArray? = null
        /** When the last counted fetch ended ([clock]); [Long.MIN_VALUE] if none has. Used to recompute [due] when `every` changes. */
        var lastEnd = Long.MIN_VALUE
        var manual = false
        /** The last outcome's sentences (a waiting or rejected secret, a failed fetch); empty after a good answer. */
        var warnings: List<String> = emptyList()
        var budgetWarning: String? = null
    }

    /** One fetch in flight. [startedAt] is its entry in the origin's start list, so a refund removes this run's start and no other. */
    private class Run(val state: State, val startedAt: Long) { @Volatile var dropped = false }

    private val lock = Any()
    private var gates = Gates()
    private val states = LinkedHashMap<String, State>()
    private val starts = HashMap<String, ArrayDeque<Long>>()         // origin -> start times within the hour (oldest first)
    private val lastStart = HashMap<String, Long>()
    private val manualAt = HashMap<String, Long>()                   // widget (element id) -> last accepted manual refresh
    private var wake: (() -> Unit)? = null
    private var wakeAt = Long.MAX_VALUE

    private val _snapshots = MutableStateFlow<Map<String, Map<String, JsonElement>>>(emptyMap())
    /** element id -> source name -> the last good answer. It changes only when an answer's body differs from the last one (no recompose for an identical answer). */
    val snapshots: StateFlow<Map<String, Map<String, JsonElement>>> = _snapshots
    private val _fetchedAt = MutableStateFlow<Map<String, Map<String, Long>>>(emptyMap())
    /**
     * element id -> source name -> the wall-clock ms the last good answer finished (RW-9b: the `as of` fallback when `data.asOf` isn't in the answer, C4/§7). It moves on
     * **every** good answer, an identical body included, so a value that never changes doesn't go stale while its source keeps answering; a failure leaves it alone,
     * so the last good answer goes stale with its own time. In memory only: nothing here is written to disk, so after a restart it starts empty and the first glance fetches.
     */
    val fetchedAt: StateFlow<Map<String, Map<String, Long>>> = _fetchedAt
    private val _neverGood = MutableStateFlow<Map<String, Set<String>>>(emptyMap())
    /**
     * element id -> source names that have **never had a good answer** and whose attempt has failed (a failed fetch, a refused secret, a 401/403), RW-9b. A card shows these as
     * stale (matching a missing data file) with no as-of of their own. A source waiting for a secret or an OK has made no attempt, and one that hasn't finished its first attempt
     * isn't here either: neither is stale. A good answer, or the source going away or changing address, takes it out.
     */
    val neverGood: StateFlow<Map<String, Set<String>>> = _neverGood
    private val _warnings = MutableStateFlow<List<String>>(emptyList())
    /** The sentences for status.json `warnings`: a waiting or rejected secret, a failed fetch, a source held by the hourly cap. Empty once they clear. (The `every` clamp is a load warning from the validator, not from here.) */
    val warnings: StateFlow<List<String>> = _warnings

    /**
     * Replace the sources (a new file loaded, or a secret entered or forgotten). A source whose request identity is unchanged
     * (url, headers, auth, approved origins and resolved secret values) keeps its timer, backoff and last answer. elementIndex
     * and sourcePath are not part of that identity, so an index shift or a reshuffled layout never refetches early. A change to
     * `every` with the same identity sets next due to last fetch + the new `every`, never earlier than now and never inside the
     * 60 s floor. A new url or a new secret value starts the 60 s floor over; only a declaration change (url, headers, auth, origins)
     * drops the last good answer.
     */
    fun setSources(list: List<Source>) {
        if (featureLevel < Elements.FL_FETCH) return
        val toStart = synchronized(lock) {
            val keep = LinkedHashMap<String, State>()
            for (s in list) {
                val old = states[s.key]
                val st = when {
                    old == null -> State(s)
                    old.source.sameRequestIdentity(s) -> old.also { st ->
                        val everyChanged = st.source.everyMs != s.everyMs
                        st.source = s
                        if (everyChanged && st.lastEnd != Long.MIN_VALUE && st.running == null) {
                            st.due = maxOf(clock(), st.lastEnd + maxOf(s.everyMs, MIN_EVERY_MS))
                        }
                    }
                    else -> State(s).also { neu ->
                        // A new secret value (same declaration) resets the floor but the last good answer still belongs to this address.
                        if (old.source.sameIdentity(s)) {
                            neu.lastBody = old.lastBody
                            neu.warnings = old.warnings
                            old.running?.dropped = true
                        }
                    }
                }
                // A last good answer belongs to the address and the credentials it came from: a new url, headers, auth or approved origins drops it (and its time) now, so the
                // card shows `—` until the new source answers, never the old site's data under the new name (RW-9b, Archimedes ruling 2).
                if (old != null && !old.source.sameIdentity(s)) forget(s)
                keep[s.key] = st
            }
            // A removed source or card stops: what it has in flight is dropped (§6.4), its answer goes.
            for ((k, st) in states) if (keep[k] !== st) { st.running?.dropped = true; if (list.none { it.elementId == st.source.elementId }) clients?.drop(st.source.elementId) else clients?.cancel(st.source.elementId) }
            states.clear(); states.putAll(keep)
            publishSnapshots(); publishWarnings()
            pumpLocked()
        }
        run(toStart)
    }

    /** The host's view of what is visible. Opening the gates is a glance: every waiting source is looked at again and every due source starts. */
    fun setGates(g: Gates) {
        if (featureLevel < Elements.FL_FETCH) return
        val toStart = synchronized(lock) {
            val before = gates
            gates = g
            if (!g.open) {
                // Zero work while home isn't visible: stop what is in flight and set no timer.
                if (before.open) { states.values.forEach { it.running?.dropped = true }; clients?.cancelAll() }
                cancelWake()
            } else {
                if (!before.open) states.values.forEach { it.waiting = false }
                // A page that settled elsewhere: what is in flight for a card that is no longer showing stops.
                if (before.page != g.page) states.values.filter { it.running != null && it.source.page != g.page }.forEach { it.running?.dropped = true; clients?.cancel(it.source.elementId) }
            }
            pumpLocked()
        }
        run(toStart)
    }

    /** A secret was entered or an OK was given: waiting sources look again (no network unless they now have what they need). */
    fun unblock() {
        if (featureLevel < Elements.FL_FETCH) return
        val toStart = synchronized(lock) { states.values.forEach { it.waiting = false }; pumpLocked() }
        run(toStart)
    }

    /** `ui.reload` of the card [widgetId] (its element id). See the class comment. */
    fun reload(widgetId: String): Reload {
        if (featureLevel < Elements.FL_FETCH) return Reload.NothingToFetch
        val (result, toStart) = synchronized(lock) {
            val mine = states.values.filter { it.source.elementId == widgetId }
            if (!gates.open || (mine.isNotEmpty() && mine.none { it.source.page == gates.page })) return@synchronized Reload.NotVisible to emptyList()
            val now = clock()
            if (manualAt[widgetId]?.let { now - it < MANUAL_GAP_MS } == true) return@synchronized Reload.TooSoon to emptyList()
            val idle = mine.filter { !it.waiting && it.running == null }
            if (idle.isEmpty()) return@synchronized Reload.NothingToFetch to emptyList()
            purge(now)
            val atCap = idle.filter { full(it.source.origin) }
            if (atCap.size == idle.size) return@synchronized Reload.AtCap(atCap.map { it.source.origin }.toSet()) to emptyList()
            (idle - atCap.toSet()).forEach { it.failures = 0; it.due = now; it.manual = true }
            manualAt[widgetId] = now
            Reload.Started(idle.size - atCap.size) to pumpLocked()
        }
        run(toStart)
        return result
    }

    // ---- inside the lock ----

    private fun cancelWake() { wake?.invoke(); wake = null; wakeAt = Long.MAX_VALUE }

    private fun purge(now: Long) { starts.values.forEach { while (it.isNotEmpty() && it.first() <= now - HOUR_MS) it.removeFirst() } }
    private fun full(origin: String) = (starts[origin]?.size ?: 0) >= MAX_PER_HOUR

    private fun inFlight(origin: String? = null) = states.values.count { it.running != null && (origin == null || it.source.origin == origin) }

    /** Starts what may start now and sets the one wake-up for the earliest thing that is only waiting for time. Returns the runs to hand to the starter (outside the lock). */
    private fun pumpLocked(): List<Run> {
        if (featureLevel < Elements.FL_FETCH || !gates.open) { cancelWake(); return emptyList() }
        val now = clock()
        purge(now)
        var next = Long.MAX_VALUE
        val out = ArrayList<Run>()
        var warned = false
        for (st in states.values.sortedBy { it.due }) {
            val src = st.source
            if (st.running != null || st.waiting || src.page != gates.page) continue
            if (st.due > now) { next = minOf(next, st.due); continue }
            // The limits, in the order a refusal costs least: the pool and the origin's slots free up when a fetch ends (no timer needed).
            if (inFlight() >= MAX_POOL || inFlight(src.origin) >= MAX_PER_ORIGIN) continue
            val gap = lastStart[src.origin]?.let { it + ORIGIN_GAP_MS }
            if (!st.manual && gap != null && gap > now) { next = minOf(next, gap); continue }
            if (full(src.origin)) {
                next = minOf(next, starts.getValue(src.origin).first() + HOUR_MS)
                if (st.budgetWarning == null) { st.budgetWarning = FetchWarnings.budgetReached(src.sourcePath, src.origin); warned = true }
                continue
            }
            if (st.budgetWarning != null) { st.budgetWarning = null; warned = true }
            st.manual = false
            starts.getOrPut(src.origin) { ArrayDeque() }.addLast(now)
            lastStart[src.origin] = now
            out += Run(st, now).also { st.running = it }
        }
        if (warned) publishWarnings()
        if (next == Long.MAX_VALUE) cancelWake()
        else if (next != wakeAt || wake == null) { cancelWake(); wakeAt = next; wake = timer.schedule((next - now).coerceAtLeast(0)) { onWake() } }
        return out
    }

    private fun onWake() {
        val toStart = synchronized(lock) { wake = null; wakeAt = Long.MAX_VALUE; pumpLocked() }
        run(toStart)
    }

    private fun run(runs: List<Run>) {
        for (r in runs) {
            val req = r.state.source.request
            try { starter.start(req) { outcome -> finished(r, outcome) } } catch (e: Exception) { finished(r, null) }
        }
    }

    private fun finished(r: Run, outcome: Outcome?) {
        val toStart = synchronized(lock) {
            val st = r.state
            if (st.running !== r) return@synchronized emptyList()   // already finished
            st.running = null
            val src = st.source
            val now = clock()
            // A run that was dropped (a gate closed, the page changed, the source went) leaves no trace but the slot and the count it used.
            if (r.dropped || states[src.key] !== st) return@synchronized pumpLocked()
            val base = maxOf(src.everyMs, MIN_EVERY_MS)
            when (outcome) {
                is Outcome.Data -> {
                    st.failures = 0; st.warnings = emptyList()
                    val same = st.lastBody?.contentEquals(outcome.body) == true
                    st.lastBody = outcome.body
                    if (src.name in _neverGood.value[src.elementId].orEmpty()) setNeverGood(src, false)
                    if (!same) _snapshots.value = _snapshots.value + (src.elementId to (_snapshots.value[src.elementId].orEmpty() + (src.name to outcome.json)))
                    _fetchedAt.value = _fetchedAt.value + (src.elementId to (_fetchedAt.value[src.elementId].orEmpty() + (src.name to wall())))
                    st.lastEnd = now
                    st.due = now + jitter(base)
                }
                is Outcome.Wait -> { refund(src.origin, r.startedAt); st.waiting = true; st.warnings = listOf(outcome.warning) }
                is Outcome.Rejected -> { st.waiting = true; st.warnings = outcome.warnings; attemptFailed(src) }
                is Outcome.Failed -> {
                    attemptFailed(src)
                    st.failures++; st.warnings = listOf(FetchWarnings.withLastGood(outcome.warning, hasAnswer(src)))
                    val mult = 1L shl minOf(st.failures, MAX_DOUBLINGS)
                    st.lastEnd = now
                    st.due = now + minOf(jitter(base * mult), maxOf(base, HOUR_MS))
                }
                Outcome.Cancelled, Outcome.Inert -> { refund(src.origin, r.startedAt); st.lastEnd = now; st.due = now + jitter(base) }
                null -> { attemptFailed(src); st.failures++; st.lastEnd = now; st.due = now + minOf(jitter(base * (1L shl minOf(st.failures, MAX_DOUBLINGS))), maxOf(base, HOUR_MS)) }
            }
            publishWarnings()
            pumpLocked()
        }
        run(toStart)
    }

    /**
     * A start that found nothing to fetch (the source was waiting) doesn't count toward the 60 or the 5 s gap. It removes **that run's** start ([startedAt]),
     * never the origin's newest: another source may have started since, and its start and its gap stay.
     */
    private fun refund(origin: String, startedAt: Long) {
        val q = starts[origin] ?: return
        q.remove(startedAt)
        q.lastOrNull()?.let { lastStart[origin] = it } ?: lastStart.remove(origin)
    }

    /** The jittered interval, never under [MIN_EVERY_MS]: the 60 s floor applies after the jitter, so `PT1M` isn't shortened to 54 s. */
    private fun jitter(ms: Long): Long = maxOf(MIN_EVERY_MS, (ms * (1.0 - JITTER + 2 * JITTER * random())).toLong())

    private fun hasAnswer(src: Source) = _fetchedAt.value[src.elementId]?.containsKey(src.name) == true

    private fun setNeverGood(src: Source, on: Boolean) {
        val cur = _neverGood.value[src.elementId].orEmpty()
        val next = if (on) cur + src.name else cur - src.name
        if (next == cur) return
        _neverGood.value = if (next.isEmpty()) _neverGood.value - src.elementId else _neverGood.value + (src.elementId to next)
    }

    /** A finished attempt that gave no answer: a source with no good answer yet is stale from now on. */
    private fun attemptFailed(src: Source) { if (!hasAnswer(src)) setNeverGood(src, true) }

    /** Drop the last good answer, its time and the never-answered mark of [src]'s key. */
    private fun forget(src: Source) {
        val id = src.elementId
        _snapshots.value[id]?.takeIf { src.name in it }?.let { m -> _snapshots.value = if (m.size == 1) _snapshots.value - id else _snapshots.value + (id to (m - src.name)) }
        _fetchedAt.value[id]?.takeIf { src.name in it }?.let { m -> _fetchedAt.value = if (m.size == 1) _fetchedAt.value - id else _fetchedAt.value + (id to (m - src.name)) }
        setNeverGood(src, false)
    }

    private fun publishSnapshots() {
        val live = states.values.map { it.source }
        val now = _snapshots.value
        val kept = now.mapNotNull { (id, m) -> m.filterKeys { n -> live.any { it.elementId == id && it.name == n } }.takeIf { it.isNotEmpty() }?.let { id to it } }.toMap()
        if (kept != now) _snapshots.value = kept
        val times = _fetchedAt.value
        val keptTimes = times.mapNotNull { (id, m) -> m.filterKeys { n -> live.any { it.elementId == id && it.name == n } }.takeIf { it.isNotEmpty() }?.let { id to it } }.toMap()
        if (keptTimes != times) _fetchedAt.value = keptTimes
        val bad = _neverGood.value
        val keptBad = bad.mapNotNull { (id, m) -> m.filter { n -> live.any { it.elementId == id && it.name == n } }.toSet().takeIf { it.isNotEmpty() }?.let { id to it } }.toMap()
        if (keptBad != bad) _neverGood.value = keptBad
    }

    private fun publishWarnings() {
        val all = states.values.flatMap { it.warnings + listOfNotNull(it.budgetWarning) }
        if (all != _warnings.value) _warnings.value = all
    }

    companion object {
        const val MIN_EVERY_MS = dev.nasawa.configlauncher.config.Card.MIN_EVERY_MS
        const val DEFAULT_EVERY_MS = 15 * 60_000L
        const val HOUR_MS = 3_600_000L
        const val MANUAL_GAP_MS = 10_000L
        const val ORIGIN_GAP_MS = 5_000L
        const val MAX_PER_ORIGIN = 2
        const val MAX_POOL = 4
        const val MAX_PER_HOUR = 60
        const val MAX_DOUBLINGS = 3
        const val JITTER = 0.10
    }
}

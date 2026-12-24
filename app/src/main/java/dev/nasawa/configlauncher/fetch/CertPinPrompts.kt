package dev.nasawa.configlauncher.fetch

import dev.nasawa.configlauncher.config.Origins
import dev.nasawa.configlauncher.consent.Consent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * #371 TOFU M4 (docs/design/tofu-https.md §6, §8.7): FIFO queue for the first-pin (`NeedsPin`) and re-pin
 * (`CertChanged`) sheets, mirroring [HttpSecretPrompts].
 *
 * Never opens from a background refresh or a config load. Two ways in, both started by the person:
 * 1. Follow-on right after `Allow` on the approval sheet, when the fetch that follows `Allow` returns `NeedsPin`
 *    ([expectAfterAllow] + [onWaitRecorded]).
 * 2. `Trust certificate…` or `Review certificate…` on that origin's row in widget detail ([askFromWait]).
 *
 * One sheet at a time, in arrival order. `Trust certificate` / `Trust new certificate` pins the exact fingerprint
 * displayed; `Don't trust` records nothing, keeps the origin waiting, and advances to the next queued origin.
 */
class CertPinPrompts(
    private val pins: CertPins,
    private val waits: CertWaits,
    private val actions: CertPinActions,
    /** Monotonic milliseconds (the app passes SystemClock.elapsedRealtime); measures the post-Allow expectation window. */
    private val clock: () -> Long = { android.os.SystemClock.elapsedRealtime() },
) {
    enum class Mode { FirstPin, RePin }

    /**
     * [origin]: canonical `https://…`.
     * [fingerprint]: the captured SHA-256 leaf digest displayed by the sheet (for [Mode.RePin], the new cert's).
     * [previousFingerprint]: for [Mode.RePin], the previously trusted SHA-256 from [CertPins] (or null if none).
     */
    data class Prompt(
        val origin: String,
        val fingerprint: String,
        val mode: Mode,
        val previousFingerprint: String? = null,
    )

    private val _current = MutableStateFlow<Prompt?>(null)
    val current: StateFlow<Prompt?> = _current
    private val queue = LinkedHashSet<Prompt>()
    /** Origins expected after `Allow` → the newest fetch attempt number when the expectation was made. */
    /** Origins expected after Allow: the newest fetch attempt number when the expectation was made, and the clock at Allow. */
    private val pendingAfterAllow = LinkedHashMap<String, Pair<Long, Long>>()

    /**
     * Grace #554 N1 (tofu-https §6: first trust never comes from a background refresh or a load, only from the follow-on right
     * after Allow): a post-Allow expectation lasts at most [ALLOW_EXPECT_MS] from Allow, and ends when the user leaves the
     * app ([onLeftApp]). 60 s covers the 10 s fetch budget, a handshake cancelled by another sheet covering home, and the retry
     * once home is uncovered, while staying far short of a later background refresh.
     */
    private fun expired(at: Long) = clock() - at > ALLOW_EXPECT_MS

    /** Grace #554 N1: the user left the app (home stopped): no post-Allow follow-on sheet may open afterwards. */
    @Synchronized fun onLeftApp() {
        pendingAfterAllow.clear()
    }

    /** Queues [p] in FIFO order unless an entry for the same origin is already queued. */
    @Synchronized fun ask(p: Prompt) {
        if (queue.none { it.origin == p.origin }) queue += p
        advance()
    }

    /** Opens the sheet for a waiting [origin] from widget detail (`Trust certificate…` or `Review certificate…`). */
    @Synchronized fun askFromWait(origin: String) {
        val canon = Origins.canonical(origin) ?: return
        val seen = waits.seen(canon) ?: return
        val prompt = when (seen.why) {
            CertWaits.Why.NeedsPin -> Prompt(canon, seen.fingerprint, Mode.FirstPin)
            CertWaits.Why.CertChanged -> Prompt(canon, seen.fingerprint, Mode.RePin, pins.pin(canon))
        }
        ask(prompt)
    }

    /**
     * Called right after `Allow` on the approval sheet (§6): marks the approved `https://` origins so that when
     * the fetch following `Allow` returns `NeedsPin`, the first-pin sheet opens automatically. If an origin is
     * already waiting as `NeedsPin`, queues it immediately.
     */
    @Synchronized fun expectAfterAllow(lines: List<String>) {
        val origins = lines.asSequence()
            .filter { it.startsWith(Consent.NET) }
            .map { it.removePrefix(Consent.NET) }
            .filter { it.startsWith("https://") }
            .mapNotNull { Origins.canonical(it) }
            .distinct()
        for (o in origins) {
            val seen = waits.seen(o)
            if (pins.pin(o) == null && seen != null && seen.why == CertWaits.Why.NeedsPin) {
                pendingAfterAllow.remove(o)
                ask(Prompt(o, seen.fingerprint, Mode.FirstPin))
            } else {
                // Attempts numbered up to here started before `Allow`; only a later attempt can end this expectation.
                pendingAfterAllow[o] = waits.lastFetchAttempt() to clock()
            }
        }
    }

    /** Hook for [CertWaits.onRecorded]: opens the first-pin follow-on only for origins expected after `Allow`. */
    @Synchronized fun onWaitRecorded(seen: CertWaits.Seen) {
        val expected = pendingAfterAllow.remove(seen.origin)
        if (seen.why == CertWaits.Why.NeedsPin && expected != null && !expired(expected.second)) {
            ask(Prompt(seen.origin, seen.fingerprint, Mode.FirstPin))
        }
    }

    /** Hook for [CertWaits.onCleared]: drops any pending post-`Allow` expectation when an origin succeeds. */
    @Synchronized fun onOriginCleared(origin: String) {
        pendingAfterAllow.remove(origin)
    }

    /**
     * Hook for [CertWaits.onFetchFinished]: fetch attempt [attempt] has finished for [origin] (the source's own origin or a
     * redirect hop), whatever it returned; [contacted] is false when it returned before reaching the client. A `NeedsPin`
     * from that attempt was already handled by [onWaitRecorded] (which consumes the expectation and opens the sheet); any
     * other outcome of the attempt that follows `Allow` ends the expectation, so a later background-refresh `NeedsPin` on
     * that origin never opens the first-pin sheet (§6: never from a background refresh or a load).
     *
     * Only the attempt that follows `Allow` may end it: an attempt that started before `Allow` (numbered at or below the
     * stored number), an attempt that never contacted the origin, or one that finishes while another attempt started after
     * `Allow` is still running for that origin, leaves the expectation alone (Grace, #546 review).
     */
    @Synchronized fun onFetchFinished(origin: String, attempt: Long, contacted: Boolean) {
        val (since, at) = pendingAfterAllow[origin] ?: return
        if (expired(at)) { pendingAfterAllow.remove(origin); return }
        if (!contacted || attempt <= since) return
        if (waits.laterAttemptRunning(origin, since, attempt)) return
        pendingAfterAllow.remove(origin)
    }

    /** Pins the exact fingerprint shown by the current sheet, unblocks waiting sources, and advances the queue. */
    @Synchronized fun trust() {
        val p = _current.value ?: return
        actions.trust(p.origin, p.fingerprint)
        queue.removeAll { it.origin == p.origin }
        advance()
    }

    /** Records nothing (the origin stays waiting and can be reopened from widget detail) and advances the queue. */
    @Synchronized fun dontTrust() {
        val p = _current.value ?: return
        queue.removeAll { it.origin == p.origin }
        advance()
    }

    companion object {
        /** Grace #554 N1: how long a post-Allow expectation may wait for its fetch. */
        const val ALLOW_EXPECT_MS = 60_000L
    }

    private fun advance() { _current.value = queue.firstOrNull() }
}

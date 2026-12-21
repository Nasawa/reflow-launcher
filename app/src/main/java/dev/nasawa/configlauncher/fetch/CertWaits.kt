package dev.nasawa.configlauncher.fetch

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.ConcurrentHashMap

/**
 * #371 TOFU M3/M4 (docs/design/tofu-https.md §5, §6): the fingerprint a waiting source saw, kept **in memory only**, keyed by canonical
 * origin, for the trust sheet and widget detail rows. Nothing here is written to disk, status.json, launcher.json or a log.
 */
class CertWaits {
    /** Why an origin waits. */
    enum class Why { NeedsPin, CertChanged }

    /** [fingerprint]: the leaf's SHA-256 as captured (for [Why.CertChanged], the new certificate's). */
    data class Seen(val origin: String, val fingerprint: String, val why: Why)

    private val seen = ConcurrentHashMap<String, Seen>()
    private val _version = MutableStateFlow(0)

    /** Bumps whenever an entry is recorded, cleared, or pruned, so Compose UI and cards redraw. */
    val version: StateFlow<Int> = _version

    /** Optional hook invoked when a wait entry is recorded (used by [CertPinPrompts] for the post-Allow follow-on). */
    @Volatile var onRecorded: ((Seen) -> Unit)? = null

    /** Optional hook invoked when an origin succeeds or clears (used by [CertPinPrompts] to drop stale post-Allow expectations). */
    @Volatile var onCleared: ((String) -> Unit)? = null

    /** #371 M4 follow-up: called with a source's canonical origin when a fetch attempt for it finished, whatever the outcome. */
    @Volatile var onFetchFinished: ((String) -> Unit)? = null

    fun record(origin: String, fingerprint: String, why: Why) {
        val entry = Seen(origin, fingerprint, why)
        seen[origin] = entry
        _version.value++
        onRecorded?.invoke(entry)
    }

    /** The captured certificate for [origin], or null when no source is waiting on it. */
    fun seen(origin: String): Seen? = seen[origin]

    fun clear(origin: String) {
        if (seen.remove(origin) != null) _version.value++
        onCleared?.invoke(origin)
    }

    /**
     * Drops captured wait entries for origins no longer referenced by any active source (config reload, source removal,
     * card turned off or forgotten).
     */
    fun retain(origins: Set<String>) {
        var removed = false
        val it = seen.keys.iterator()
        while (it.hasNext()) {
            val k = it.next()
            if (k !in origins) {
                it.remove()
                removed = true
            }
        }
        if (removed) _version.value++
    }

    fun all(): List<Seen> = seen.values.sortedBy { it.origin }
}

/**
 * #371 TOFU M3/M4 (§5, §8.5): what the trust sheets and `Forget certificate` do. `Trust certificate` /
 * `Trust new certificate` stores the fingerprint the sheet showed, then unblocks waiting sources; `Forget certificate`
 * removes the pin, then unblocks, so the next fetch gets `NeedsPin` and waits again. [unblock] is `RefreshScheduler.unblock`.
 */
class CertPinActions(private val pins: CertPins, private val waits: CertWaits, private val unblock: () -> Unit) {
    private val _version = MutableStateFlow(0)

    /** Bumps whenever a pin is stored or forgotten, so detail rows redraw. */
    val version: StateFlow<Int> = _version

    /** True when [fingerprint] was stored for [origin]. Waiting sources retry either way only if something was stored. */
    fun trust(origin: String, fingerprint: String): Boolean {
        if (!pins.trust(origin, fingerprint)) return false
        dev.nasawa.configlauncher.config.Origins.canonical(origin)?.let { waits.clear(it) }
        _version.value++
        unblock()
        return true
    }

    /** True if there was a pin. Waiting sources are looked at again whenever a pin was removed. */
    fun forget(origin: String): Boolean {
        val had = pins.forget(origin)
        if (had) {
            _version.value++
            unblock()
        }
        return had
    }
}

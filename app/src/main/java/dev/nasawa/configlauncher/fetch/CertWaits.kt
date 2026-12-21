package dev.nasawa.configlauncher.fetch

import java.util.concurrent.ConcurrentHashMap

/**
 * #371 TOFU M3 (docs/design/tofu-https.md §5): the fingerprint a waiting source saw, kept **in memory only**, keyed by canonical
 * origin, for the trust sheet (M4). Nothing here is written to disk, status.json, launcher.json or a log.
 */
class CertWaits {
    /** Why an origin waits. */
    enum class Why { NeedsPin, CertChanged }

    /** [fingerprint]: the leaf's SHA-256 as captured (for [Why.CertChanged], the new certificate's). */
    data class Seen(val origin: String, val fingerprint: String, val why: Why)

    private val seen = ConcurrentHashMap<String, Seen>()

    fun record(origin: String, fingerprint: String, why: Why) { seen[origin] = Seen(origin, fingerprint, why) }

    /** The captured certificate for [origin], or null when no source is waiting on it. */
    fun seen(origin: String): Seen? = seen[origin]

    fun clear(origin: String) { seen.remove(origin) }

    fun all(): List<Seen> = seen.values.sortedBy { it.origin }
}

/**
 * #371 TOFU M3 (§5): what the trust sheets and `Forget certificate` do (M4 calls these). `Trust certificate` /
 * `Trust new certificate` stores the fingerprint the sheet showed, then unblocks waiting sources; `Forget certificate`
 * removes the pin, then unblocks, so the next fetch gets `NeedsPin` and waits again. [unblock] is `RefreshScheduler.unblock`.
 */
class CertPinActions(private val pins: CertPins, private val waits: CertWaits, private val unblock: () -> Unit) {
    /** True when [fingerprint] was stored for [origin]. Waiting sources retry either way only if something was stored. */
    fun trust(origin: String, fingerprint: String): Boolean {
        if (!pins.trust(origin, fingerprint)) return false
        dev.nasawa.configlauncher.config.Origins.canonical(origin)?.let { waits.clear(it) }
        unblock()
        return true
    }

    /** True if there was a pin. Waiting sources are looked at again whenever a pin was removed. */
    fun forget(origin: String): Boolean {
        val had = pins.forget(origin)
        if (had) unblock()
        return had
    }
}

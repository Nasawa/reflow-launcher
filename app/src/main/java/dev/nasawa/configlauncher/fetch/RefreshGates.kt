package dev.nasawa.configlauncher.fetch

import dev.nasawa.configlauncher.config.Elements
import dev.nasawa.configlauncher.fetch.RefreshScheduler.Gates

/**
 * What the phone says about whether anything may fetch (#369 RW-9, reflow-widgets.md §7), turned into [Gates] for [RefreshScheduler].
 * Home calls [start] and [stop] with its lifecycle (started to stopped), [setCovered] while the drawer or a sheet is over it, and [setPage]
 * with the id of the page that has **settled**. The system listeners (screen on and off, user present, the default network, Data Saver)
 * are registered **only between [start] and [stop]**, so nothing listens while home is hidden.
 *
 * **Inert below [Elements.FL_FETCH]**: [start] registers nothing and [Gates.open] stays false, so the app at level 6 listens to no network
 * state (the `ACCESS_NETWORK_STATE` permission comes with the level-7 bump, #370). A platform that can't answer is read as closed.
 */
class RefreshGates(
    private val platform: Platform,
    private val onChange: (Gates) -> Unit,
    private val featureLevel: Int = Elements.FEATURE_LEVEL,
) {
    interface Platform {
        fun screenOn(): Boolean
        fun keyguardUp(): Boolean
        /** A default network that Android has validated. */
        fun online(): Boolean
        /** Data Saver is on and the network is metered. */
        fun dataSaver(): Boolean
        /** Calls [changed] on any change of the four above. Returns what stops the listening. */
        fun listen(changed: () -> Unit): () -> Unit
    }

    private var started = false
    private var covered = false
    private var page: String? = null
    private var stopListening: (() -> Unit)? = null
    private var last: Gates? = null

    @Synchronized fun start() {
        if (featureLevel < Elements.FL_FETCH || started) return
        started = true
        stopListening = platform.listen { publish() }
        publish()
    }

    @Synchronized fun stop() {
        if (!started) return
        started = false
        stopListening?.invoke(); stopListening = null
        publish()
    }

    @Synchronized fun setCovered(v: Boolean) { covered = v; publish() }
    @Synchronized fun setPage(id: String?) { page = id; publish() }

    private fun publish() {
        if (featureLevel < Elements.FL_FETCH) return
        // Nothing is read from the phone while stopped: a closed set of gates is enough.
        val g = if (!started) Gates(page = page, covered = covered)
        else Gates(started = true, screenOn = platform.screenOn(), keyguardUp = platform.keyguardUp(), covered = covered, online = platform.online(), dataSaver = platform.dataSaver(), page = page)
        if (g != last) { last = g; onChange(g) }
    }
}

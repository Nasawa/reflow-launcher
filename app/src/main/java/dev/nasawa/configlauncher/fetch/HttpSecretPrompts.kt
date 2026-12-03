package dev.nasawa.configlauncher.fetch

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * What the `Send "ha" unencrypted?` sheet shows and answers (ux.md §17.13 `http_secret_*`). RW-10 (reflow-widgets.md §6.5, #410): the sheet is **asked for by the person**, never by a
 * load or a fetch: as the follow-on right after `Allow` (one sheet per http secret line with no acknowledgement), or from a secret row's `Send unencrypted…`. Both call [ask].
 * Several asks queue and show one sheet each, in order; `Cancel` on one leaves its row waiting and moves on to the next. Holds names and origins, never a value.
 *
 * `Send unencrypted` records the acknowledgement ([HttpSecretAcks]); `Cancel` records nothing. Until it is acknowledged the source doesn't fetch.
 */
class HttpSecretPrompts(private val acks: HttpSecretAcks) {
    /** [widget] is the card's title, else its element id; [origin] is canonical `http://…`. */
    data class Prompt(val widget: String, val secret: String, val origin: String)

    private val _current = MutableStateFlow<Prompt?>(null)
    val current: StateFlow<Prompt?> = _current
    private val queue = LinkedHashSet<Prompt>()

    /** Queues the sheet for [p] unless it is already acknowledged or already waiting in the queue. */
    @Synchronized fun ask(p: Prompt) {
        if (acks.isAcknowledged(p.secret, p.origin)) return
        if (queue.none { it.secret == p.secret && it.origin == p.origin }) queue += p
        advance()
    }

    @Synchronized fun send() {
        val p = _current.value ?: return
        acks.acknowledge(p.secret, p.origin)
        queue.removeAll { it.secret == p.secret && it.origin == p.origin }
        advance()
    }

    @Synchronized fun cancel() {
        val p = _current.value ?: return
        queue.removeAll { it.secret == p.secret && it.origin == p.origin }
        advance()
    }

    private fun advance() { _current.value = queue.firstOrNull() }
}

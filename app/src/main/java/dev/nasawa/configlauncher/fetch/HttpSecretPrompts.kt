package dev.nasawa.configlauncher.fetch

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * What the `Send "ha" unencrypted?` sheet shows and answers (ux.md §17.13 `http_secret_*`). A fetch of a source that would send
 * a secret over http calls [request]; the sheet in HomeScreen shows [current] and calls [send] or [cancel]. One prompt at a time,
 * per `(secret, origin)`. Holds names and origins, never a value.
 *
 * `Send unencrypted` records the acknowledgement ([HttpSecretAcks]); `Cancel` records nothing and the prompt isn't shown again until
 * [retry] (the next load or resume), so a ticker doesn't re-open it every minute. Until it is acknowledged the source doesn't fetch.
 */
class HttpSecretPrompts(private val acks: HttpSecretAcks) {
    /** [widget] is the card's title, else its element id; [origin] is canonical `http://…`. */
    data class Prompt(val widget: String, val secret: String, val origin: String)

    private val _current = MutableStateFlow<Prompt?>(null)
    val current: StateFlow<Prompt?> = _current
    private val queue = LinkedHashSet<Prompt>()
    private val dismissed = HashSet<Pair<String, String>>()

    @Synchronized fun request(p: Prompt) {
        val key = p.secret to p.origin
        if (acks.isAcknowledged(p.secret, p.origin) || key in dismissed) return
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
        dismissed += p.secret to p.origin
        queue.removeAll { it.secret == p.secret && it.origin == p.origin }
        advance()
    }

    /** A new load, reload or resume: a prompt that was cancelled may be asked again. */
    @Synchronized fun retry() { dismissed.clear() }

    private fun advance() { _current.value = queue.firstOrNull() }
}

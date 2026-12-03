package dev.nasawa.configlauncher.consent

import dev.nasawa.configlauncher.config.Elements
import dev.nasawa.configlauncher.fetch.HttpSecretAcks
import dev.nasawa.configlauncher.fetch.HttpSecretPrompts
import dev.nasawa.configlauncher.fetch.SecretForget
import dev.nasawa.configlauncher.secrets.SecretEntry
import dev.nasawa.configlauncher.secrets.SecretStore
import dev.nasawa.configlauncher.secrets.SecretValues
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update

/**
 * RW-10 (reflow-widgets.md §6.1 **Secret rows**, §6.5, #410): everything the consent screens do with secrets, apart from drawing it. The Allow sheet's typed values, the re-enter sheet,
 * `Forget secret`, the http OK follow-on, and what a secret row and the live card say. No value is ever returned, logged or kept here.
 *
 * Everything is inert below [Elements.FL_FETCH] (level 7): [enabled] is false, no row, status or sheet is produced, and nothing is stored or asked. Tests build it at 7.
 */
class SecretActions(
    private val store: SecretStore,
    private val acks: HttpSecretAcks,
    private val prompts: HttpSecretPrompts,
    private val featureLevel: Int = Elements.FEATURE_LEVEL,
) {
    val enabled: Boolean get() = featureLevel >= Elements.FL_FETCH

    private val own = MutableStateFlow(0)
    /** Bumps whenever a value or an acknowledgement changes through the person (a re-enter, a forget, an OK, or a 401 marking a value rejected), so a row or a card status looks again. */
    val version: Flow<Int> = combine(own, acks.version, store.version) { a, b, c -> a + b + c }

    /** What the phone holds for a `(name, origin)`. Missing below level 7 is never asked: callers check [enabled]. */
    fun state(name: String, origin: String): SecretStates.State = SecretStates.state(store, acks, name, origin)

    /** True when a value is stored for `(name, origin)`. */
    fun stored(name: String, origin: String): Boolean = store.has(name, origin)

    /** The status a live card with these ceiling [lines] shows in its `as of` slot, or null. Null below level 7. */
    fun cardStatus(lines: List<String>): SecretStates.CardStatus? = if (!enabled) null else SecretStates.cardStatus(lines, store, acks)

    /** The re-enter sheet's request for a row: `Rejected` when the origin refused the stored value, else `Missing` (a replace of a saved value reads as missing: no body is wrong). */
    fun request(name: String, origin: String, widgetTitle: String): SecretEntry.Request =
        SecretEntry.Request(name, origin, widgetTitle, if (store.isRejected(name, origin)) SecretEntry.Reason.Rejected else SecretEntry.Reason.Missing)

    /** `Save` on the re-enter sheet: [SecretEntry.save], then rows and waiting sources look again. */
    fun save(req: SecretEntry.Request, typed: CharSequence): SecretEntry.Next {
        if (!enabled) return SecretEntry.Next.ShowFailed
        return SecretEntry.save(store, req, typed).also { if (it == SecretEntry.Next.Close) own.update { v -> v + 1 } }
    }

    /**
     * `Forget secret` after its confirm: the stored value and the http acknowledgement for that `(name, origin)` go together ([SecretForget]), and nothing else does: not the
     * ceiling, `Always allow` or `Turn off`. No History row, no file write. True if a value was stored.
     */
    fun forget(name: String, origin: String): Boolean {
        if (!enabled) return false
        return SecretForget.forget(store, acks, name, origin).also { own.update { v -> v + 1 } }
    }

    /** `Send unencrypted…` on a row (or one of the follow-on sheets): asks for the one-time sheet. Never called by a load or a fetch. */
    fun askHttp(widgetTitle: String, name: String, origin: String) {
        if (enabled && origin.startsWith("http://")) prompts.ask(HttpSecretPrompts.Prompt(widgetTitle, name, origin))
    }

    /**
     * The http OK follow-on right after `Allow`: one sheet per http `secret` line of [lines] that has no acknowledgement, in line order (several get one each in turn). A line whose
     * value was left empty is asked too: the OK is per `(name, origin)`, not per value. Returns how many were asked.
     */
    fun afterAllow(widgetTitle: String, lines: List<String>): Int {
        if (!enabled) return 0
        val ask = lines.mapNotNull(Consent::secretOf).filter { (n, o) -> o.startsWith("http://") && !acks.isAcknowledged(n, o) }
        ask.forEach { (n, o) -> prompts.ask(HttpSecretPrompts.Prompt(widgetTitle, n, o)) }
        return ask.size
    }

    /**
     * `Allow` on the sheet with its secret fields: [typed] is what was entered per `(name, origin)`. A field left empty (nothing but spaces counts as empty here) stores nothing and is no
     * error: `Allow` still approves and the widget waits for the secret. A field with a value is judged by the shared normalizer; **if any is refused, nothing is stored** and the map says
     * which, so the person can fix it. Otherwise every typed value is stored and the map is empty. The values never leave this call.
     */
    fun saveTyped(typed: Map<Pair<String, String>, CharSequence>): Map<Pair<String, String>, SecretEntry.Next> {
        if (!enabled) return emptyMap()
        val filled = typed.filter { (_, v) -> v.isNotEmpty() }
        val bad = filled.mapNotNull { (k, v) ->
            when (SecretValues.normalize(v).status) {
                SecretValues.Status.Empty -> null          // spaces alone: treated as left empty
                SecretValues.Status.TooLong -> k to SecretEntry.Next.ShowTooLong
                SecretValues.Status.ControlCharacter -> k to SecretEntry.Next.ShowControl
                SecretValues.Status.Ok -> null
            }
        }.toMap()
        if (bad.isNotEmpty()) return bad
        val failed = HashMap<Pair<String, String>, SecretEntry.Next>()
        filled.forEach { (k, v) ->
            if (SecretValues.normalize(v).status == SecretValues.Status.Ok) {
                val n = SecretEntry.save(store, SecretEntry.Request(k.first, k.second, "", SecretEntry.Reason.Missing), v)
                if (n != SecretEntry.Next.Close) failed[k] = n
            }
        }
        own.update { it + 1 }
        return failed
    }
}

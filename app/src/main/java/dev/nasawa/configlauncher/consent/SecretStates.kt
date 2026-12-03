package dev.nasawa.configlauncher.consent

import dev.nasawa.configlauncher.fetch.HttpSecretAcks
import dev.nasawa.configlauncher.secrets.SecretStore

/**
 * RW-10: what a `secret <name> @ <origin>` line is on this phone, for the widget detail page's rows and the live card's status line. Reads the
 * store and the http acknowledgements, never a value. Pure apart from those two.
 */
object SecretStates {
    /** [Saved] has a value and nothing waits. [Missing]: no value (or one that can't be opened). [Rejected]: the origin refused it (401/403). [Waiting]: saved, but its http OK isn't given. */
    enum class State { Saved, Missing, Rejected, Waiting }

    /** Missing wins over rejected over waiting: a value that isn't there can't be sent, so nothing else about it matters yet. */
    fun state(store: SecretStore, acks: HttpSecretAcks, name: String, origin: String): State = when {
        !store.has(name, origin) -> State.Missing
        store.isRejected(name, origin) -> State.Rejected
        origin.startsWith("http://") && !acks.isAcknowledged(name, origin) -> State.Waiting
        else -> State.Saved
    }

    /** The status a live card shows in its `as of` slot (`card_secret_missing`, `card_secret_rejected`, `card_http_waiting`). */
    enum class CardStatus { Missing, Rejected, HttpWaiting }

    /** The one status for a card with these [lines]: the worst of its declared secret lines, or null when every secret is saved and acknowledged. */
    fun cardStatus(lines: List<String>, store: SecretStore, acks: HttpSecretAcks): CardStatus? {
        val states = lines.mapNotNull(Consent::secretOf).map { (n, o) -> state(store, acks, n, o) }
        return when {
            State.Missing in states -> CardStatus.Missing
            State.Rejected in states -> CardStatus.Rejected
            State.Waiting in states -> CardStatus.HttpWaiting
            else -> null
        }
    }
}

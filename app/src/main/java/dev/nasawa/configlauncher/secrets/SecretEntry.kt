package dev.nasawa.configlauncher.secrets

/**
 * The rules of the secret entry flow, apart from the sheet that shows it (reflow-widgets.md §6.1, §6.3). Pure Kotlin.
 * The typed value lives only in the sheet's field; this object turns it into a [SecretStore.put] and says what the
 * sheet should do next. Nothing here holds, logs or returns the value.
 */
object SecretEntry {
    /** Why the sheet opened: the secret is [Missing] on this phone, or the origin [Rejected] it (a 401 or 403). */
    enum class Reason { Missing, Rejected }

    /** The secret to enter. [origin] is canonical. [widgetTitle] names a widget that uses it, for the line under the title. */
    data class Request(val name: String, val origin: String, val widgetTitle: String, val reason: Reason)

    /** What the sheet does after Save. */
    enum class Next { Close, ShowInvalid, ShowFailed, StayEmpty }

    /** The origin as the copy writes it: the default port dropped (`https://ha.example.com`, not `…:443`). */
    fun displayOrigin(canonical: String): String = canonical.removeSuffix(":443").takeIf { canonical.startsWith("https://") }
        ?: canonical.removeSuffix(":80").takeIf { canonical.startsWith("http://") } ?: canonical

    /**
     * Surrounding whitespace is dropped, because a paste from a password manager or a terminal often ends in a line
     * break. A line break or any control character inside the value is not, and the store refuses it.
     */
    fun clean(typed: CharSequence): String = typed.toString().trim()

    /** Saves what was typed for [req]. An empty field saves nothing and keeps the sheet open. */
    fun save(store: SecretStore, req: Request, typed: CharSequence): Next {
        val value = clean(typed)
        if (value.isEmpty()) return Next.StayEmpty
        return when (store.put(req.name, req.origin, value)) {
            SecretStore.PutResult.Saved -> Next.Close
            SecretStore.PutResult.BadValue, SecretStore.PutResult.TooLong, SecretStore.PutResult.Empty -> Next.ShowInvalid
            SecretStore.PutResult.BadName, SecretStore.PutResult.BadOrigin, SecretStore.PutResult.Failed -> Next.ShowFailed
        }
    }

    /** `Forget secret`: deletes the stored value (§6.4). True if there was one. */
    fun forget(store: SecretStore, name: String, origin: String): Boolean = store.forget(name, origin)
}

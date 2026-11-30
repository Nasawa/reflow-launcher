package dev.nasawa.configlauncher.card

import dev.nasawa.configlauncher.config.Bindings
import dev.nasawa.configlauncher.widgetdata.WidgetData
import kotlinx.serialization.json.JsonObject
import java.time.Instant
import java.time.format.DateTimeFormatter

/**
 * #362 RW-2 (reflow-widgets.md §4.5, ux.md §17.9): what the launcher draws around a card's content. Pure.
 *
 * The title row and the stale ▲ are launcher chrome. They are drawn above every layer, so no layer can cover them.
 */
object CardChrome {
    /** The name shown and spoken for a card: its title, else the element id. Never skipped, never a warning. */
    fun name(spec: CardSpec.Spec, env: Bindings.Env? = null): String {
        val t = spec.title ?: return spec.id
        val v = if (env != null && '{' in t) Bindings.expand(t, env).text else t
        return v.takeIf { it.isNotBlank() && it != Bindings.MISSING } ?: spec.id
    }

    /**
     * Whether `header: false` is honoured: only on a card that opens no links and fetches nothing. A pending or changed approval forces the
     * header on too, but a card that is waiting for approval is not drawn at all, so the renderer never sees that case.
     * A `net.fetch` card joins the rule (#368, reflow-widgets.md §4.5): it may need your OK, so the header is shown.
     */
    fun honoursHeaderFalse(spec: CardSpec.Spec): Boolean = !spec.hasOpenUrl && !spec.hasNetFetch

    fun headerShown(spec: CardSpec.Spec): Boolean = spec.headerKey || !honoursHeaderFalse(spec)

    /** The surface actually drawn, after the §4.5 rules. */
    sealed interface Surface {
        data object Auto : Surface
        data object None : Surface
        data class Custom(val color: CardSpec.ColorSpec, val opacity: Int) : Surface
    }

    /**
     * `none` needs the full header row: a headerless card, a 1-row card, or a chosen layout that leaves no room for the
     * header (the caller says so with [headerFits]) is drawn on the default `auto` surface. Pass `headerFits = true`
     * when the header has room.
     */
    fun surface(spec: CardSpec.Spec, headerFits: Boolean = true): Surface = when (val s = spec.surface) {
        CardSpec.Surface.Auto -> Surface.Auto
        is CardSpec.Surface.Custom -> Surface.Custom(s.color, s.opacity)
        CardSpec.Surface.None ->
            // `header: false` + `none` keeps the default surface even when the header is forced on (a card that opens links).
            if (spec.headerKey && spec.h > 1 && headerFits) Surface.None else Surface.Auto
    }

    /**
     * Stale means: the data says when it was written and `staleAfter` has passed, or the file is missing or unreadable.
     *
     * RW-9b (§5 C4, §7): a card with fetched sources adds one time per source that has answered: `data.asOf` (default `updatedAt`) read from that answer when it has a
     * timestamp there, else the time the answer finished. **An `asOf` from the answer is never later than the time the answer finished** (a clock set ahead can't make
     * data look newer than it is); an earlier one is honoured. The card shows the **oldest** of them and any file time, so it is stale as soon as any of its data is.
     * A failed fetch keeps the last good answer and its time, so it goes stale on its own clock; nothing here is reset by a reload.
     * The data file's `updatedAt` is clamped the same way, to no later than the time the file was read ([fileReadAt]): a future one counts as the read time, a past one is honoured.
     * A source that has **never had a good answer** and whose attempt has failed ([FetchTimes.neverGood]) makes the card stale at once, with no as-of of its own.
     */
    data class Freshness(val asOf: Instant?, val stale: Boolean, val problem: Boolean)

    /**
     * What the scheduler knows about a card's fetched sources, apart from their values (which are in [Bindings.Env.fetch]): [at] is when each source's last good answer
     * finished, [neverGood] the sources whose attempts have failed without ever answering. Kept out of the [Bindings.Env] so an answer that changes only these (an identical
     * body: the same values, a new time) doesn't change what the layout is drawn from, only the as-of and stale chrome.
     */
    data class FetchTimes(val at: Map<String, Instant> = emptyMap(), val neverGood: Set<String> = emptySet()) {
        companion object { val None = FetchTimes() }
    }

    fun freshness(spec: CardSpec.Spec, env: Bindings.Env, problem: Boolean, times: FetchTimes = FetchTimes.None, fileReadAt: Instant? = null): Freshness {
        val path = spec.asOf?.let(Bindings::asOfPath) ?: "updatedAt"
        val file = Bindings.asOf(env.data, path, env.zone)?.let { if (fileReadAt != null) minOf(it, fileReadAt) else it }
        val fetched = times.at.map { (name, finished) -> env.fetch[name]?.let { Bindings.asOf(it, path, env.zone) }?.let { minOf(it, finished) } ?: finished }
        val at = (listOfNotNull(file) + fetched).minOrNull()
        val stale = WidgetData.isStale(at?.toEpochMilli(), spec.staleAfterMs, env.now.toEpochMilli())
        return Freshness(at, stale || times.neverGood.isNotEmpty() || problem, problem)
    }

    /** `08:38` (24-hour) or `8:38 AM` (12-hour), in the phone's zone: the `as of` time (ux.md §17.9). */
    fun clock(at: Instant, env: Bindings.Env): String =
        DateTimeFormatter.ofPattern(if (env.is24Hour) "HH:mm" else "h:mm a", env.locale).format(at.atZone(env.zone))

    /**
     * What TalkBack reads after the title: `stale, as of 08:38`, or `stale` when there is no `updatedAt`; a fresh card
     * adds nothing. [staleOnly] and [staleAsOf] are the localised phrases.
     */
    fun staleSpoken(f: Freshness, env: Bindings.Env, staleOnly: String, staleAsOf: (String) -> String): String? {
        if (!f.stale) return null
        val at = f.asOf ?: return staleOnly
        return staleAsOf(clock(at, env))
    }

    /** Whether the card has an `updatedAt` to show in the header (otherwise the 12 dp dashboard glyph marks it). */
    fun hasAsOf(f: Freshness) = f.asOf != null

    /** Root of the data for [Bindings.Env]; kept here so tests build one place. */
    fun env(base: Bindings.Env, data: JsonObject?): Bindings.Env = base.copy(data = data)
}

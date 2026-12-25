package dev.nasawa.configlauncher.fetch

import dev.nasawa.configlauncher.config.Card
import dev.nasawa.configlauncher.config.Elements
import dev.nasawa.configlauncher.config.Origins
import dev.nasawa.configlauncher.consent.Consent
import dev.nasawa.configlauncher.model.LauncherConfig
import dev.nasawa.configlauncher.secrets.AuthPlacement
import dev.nasawa.configlauncher.secrets.SecretValue
import dev.nasawa.configlauncher.widgetdata.WidgetData
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The sources of the loaded file that [RefreshScheduler] runs (#369 RW-9): every usable `data.sources[]` ([Card.usableSources]; a source with
 * a §5 skip rule is not here) of every card this launcher shows, for a card [allowed] to fetch. A card's [SourceFetcher.SourceRequest.approvedOrigins]
 * are **the origins the user approved for that widget** (RW-10, [approved]: the `net.fetch` lines of its approval ceiling, [dev.nasawa.configlauncher.consent.ConsentStore.approvedOrigins]),
 * not the card's own `net.fetch` list. So a declared origin the user hasn't approved is never in it, and `Forget approval` (an empty ceiling) leaves nothing. The default [approved]
 * is nothing: no caller gets an origin by forgetting to say.
 * Pure: no clock, no network.
 */
object SourcePlan {
    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.content

    fun sources(config: LauncherConfig, featureLevel: Int = Elements.FEATURE_LEVEL, approved: (elementId: String) -> Set<String> = { emptySet() },
                secrets: ((name: String, url: String) -> SecretValue?)? = null,
                allowed: (elementId: String) -> Boolean = { true }): List<RefreshScheduler.Source> {
        if (featureLevel < Elements.FL_FETCH) return emptyList()
        val out = ArrayList<RefreshScheduler.Source>()
        Elements.walk(config, featureLevel).forEach { entry ->
            if (!entry.shown) return@forEach
            if ((entry.stack?.get("enabled") as? JsonPrimitive)?.content == "false") return@forEach
            val e = entry.element
            if (Elements.typeOf(e, featureLevel) != Card) return@forEach
            val id = entry.id
            val page = entry.placement?.page ?: return@forEach
            if (!allowed(id)) return@forEach
            val origins = approved(id)
            val all = ((e["data"] as? JsonObject)?.get("sources") as? JsonArray).orEmpty()
            val usable = Card.usableSources(e)
            all.forEachIndexed { i, s ->
                val so = s as? JsonObject ?: return@forEachIndexed
                if (so !in usable) return@forEachIndexed
                val name = so.str("name") ?: return@forEachIndexed
                val url = so.str("url") ?: return@forEachIndexed
                val every = so.str("every")?.let(WidgetData::durationMs) ?: RefreshScheduler.DEFAULT_EVERY_MS
                val headers = (so["headers"] as? JsonObject).orEmpty().mapNotNull { (k, v) -> (v as? JsonPrimitive)?.takeIf { it.isString }?.content?.let { k to it } }.toMap()
                val auth = (so["auth"] as? JsonArray).orEmpty().mapNotNull { a ->
                    (a as? JsonObject)?.let { AuthPlacement.Auth(it.str("secret") ?: return@mapNotNull null, it.str("as") ?: return@mapNotNull null, it.str("name")) }
                }
                val req = SourceFetcher.SourceRequest(entry.index, id, e.str("title")?.takeIf { it.isNotBlank() } ?: id, i, url, headers, auth, origins,
                    SecretFingerprint.of(auth, url, secrets))
                out += RefreshScheduler.Source(name, page, every, "${entry.path}.data.sources[$i]", req)
            }
        }
        return out
    }

    /**
     * Recheck 22 slice 2: the canonical `https://` origins that any card in [config] declares (its `net.fetch` origins),
     * approved or not, stack members included. [CertWaits.retain] keeps a wait entry while its origin is in this set, so
     * `Forget approval` (which empties the card's approved origins, and so its sources) no longer drops the entry and the
     * detail page can still offer `Trust certificate…`. An entry is pruned only when no card declares its origin.
     */
    fun declaredHttpsOrigins(config: LauncherConfig, featureLevel: Int = Elements.FEATURE_LEVEL): Set<String> {
        if (featureLevel < Elements.FL_FETCH) return emptySet()
        val out = HashSet<String>()
        Elements.walk(config, featureLevel).forEach { entry ->
            if (Elements.typeOf(entry.element, featureLevel) != Card) return@forEach
            Consent.netOrigins(Consent.lines(entry.element, featureLevel)).forEach { o ->
                Origins.canonical(o)?.takeIf { it.startsWith("https://") }?.let(out::add)
            }
        }
        return out
    }
}

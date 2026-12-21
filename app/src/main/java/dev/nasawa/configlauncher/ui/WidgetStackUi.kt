package dev.nasawa.configlauncher.ui

import dev.nasawa.configlauncher.config.AppWidget
import dev.nasawa.configlauncher.config.Card
import dev.nasawa.configlauncher.config.Elements
import dev.nasawa.configlauncher.config.WidgetStack
import dev.nasawa.configlauncher.consent.Consent
import dev.nasawa.configlauncher.consent.ConsentUi
import dev.nasawa.configlauncher.hosted.HostedWidgets
import dev.nasawa.configlauncher.model.LauncherConfig
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * #474 S3 (docs/design/widget-stacks.md §4, §6, §7.6): resolves each shown `widgetStack` on a page
 * to its single active member so the home grid composes **only** that active member (never hidden
 * members). Placeholder members (needs setup/config/install/retry for `appWidget`, needs approval/off/
 * update for `card`) are rendered normally inside the stack and never auto-skipped.
 */
object WidgetStackUi {
    sealed interface ActiveMember {
        data class Hosted(val tile: HostedWidgets.Tile) : ActiveMember
        data class LiveCard(val live: ConsentUi.Live) : ActiveMember
        data class ConsentPlaceholder(val tile: ConsentUi.Tile) : ActiveMember
    }

    data class StackTile(
        val id: String,
        val placement: Elements.Placement,
        val memberIds: List<String>,
        val activeIndex: Int,
        val active: ActiveMember,
    )

    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun JsonObject.isEnabled() = (this["enabled"] as? JsonPrimitive)?.content != "false"

    fun stacks(
        c: LauncherConfig,
        report: List<Consent.Status>,
        hosted: List<HostedWidgets.Tile>,
        pageId: String,
        activeFor: (stackId: String, shownMembers: List<String>, allMembers: List<String>) -> String? =
            { _, shown, all -> (shown.ifEmpty { all }).firstOrNull() },
        featureLevel: Int = Elements.FEATURE_LEVEL,
    ): List<StackTile> {
        val byConsentId = report.associateBy { it.id }
        val byHostedId = hosted.associateBy { it.id }
        val out = ArrayList<StackTile>()
        for (e in c.elements.orEmpty()) {
            if (Elements.skip(e, featureLevel) != null) continue
            if (Elements.typeOf(e, featureLevel) != WidgetStack) continue
            if (!e.isEnabled()) continue
            val id = e.str("id") ?: continue
            val p = Elements.placement(e)?.takeIf { it.page == pageId } ?: continue
            val members = (e["members"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
                .filter { it.str("id") != null && it.isEnabled() }
            if (members.isEmpty()) continue
            val allIds = members.map { it.str("id")!! }
            val shownIds = members.filter { Elements.skip(it, featureLevel) == null }.map { it.str("id")!! }
            val candidates = shownIds.ifEmpty { allIds }
            val activeId = activeFor(id, shownIds, allIds)?.takeIf { it in candidates } ?: candidates.firstOrNull() ?: continue
            val activeIndex = allIds.indexOf(activeId).coerceAtLeast(0)
            val mo = members[activeIndex]
            val title = mo.str("title")?.takeIf { it.isNotBlank() }
            val active: ActiveMember = if (Elements.skip(mo, featureLevel) != null) {
                ActiveMember.ConsentPlaceholder(ConsentUi.Tile(activeId, p, title, ConsentUi.Reason.Update, null))
            } else when (Elements.typeOf(mo, featureLevel)) {
                AppWidget -> {
                    val t = byHostedId[activeId] ?: continue
                    ActiveMember.Hosted(t)
                }
                Card -> {
                    val st = byConsentId[activeId]
                    val r = when (st?.state) {
                        Consent.State.NeedsApproval -> ConsentUi.Reason.NeedsOk
                        Consent.State.NeedsApprovalAgain -> ConsentUi.Reason.NeedsOkAgain
                        Consent.State.Off -> ConsentUi.Reason.Off
                        Consent.State.Allowed, null -> null
                    }
                    if (r != null) ActiveMember.ConsentPlaceholder(ConsentUi.Tile(activeId, p, title, r, st))
                    else ActiveMember.LiveCard(ConsentUi.Live(activeId, p, title))
                }
                else -> continue
            }
            out += StackTile(id, p, allIds, activeIndex, active)
        }
        return out
    }
}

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
 * #474 S3/S4 (docs/design/widget-stacks.md §4, §6, §7): resolves each shown `widgetStack` on a page
 * to its single active member so the home grid composes **only** that active member (never hidden
 * members), plus pure S4 helpers for cycling, dots pill geometry (§7.1), crossfade duration (§7.7),
 * keyboard direction (§7.4), and long-press sheet actions (§7.5).
 */
object WidgetStackUi {
    const val CROSSFADE_MS = 150

    sealed interface ActiveMember {
        val id: String
        data class Hosted(val tile: HostedWidgets.Tile) : ActiveMember { override val id: String get() = tile.id }
        data class LiveCard(val live: ConsentUi.Live) : ActiveMember { override val id: String get() = live.id }
        data class ConsentPlaceholder(val tile: ConsentUi.Tile) : ActiveMember { override val id: String get() = tile.id ?: "" }
    }

    data class StackTile(
        val id: String,
        val placement: Elements.Placement,
        val memberIds: List<String>,
        val activeIndex: Int,
        val active: ActiveMember,
        val shownMemberIds: List<String> = memberIds,
        val shownIndex: Int = activeIndex,
    )

    /** §7.1 dots pill & hit target geometry (fixed dp so font scale 2.0 never overflows the stack's cells). */
    data class PillGeometry(
        val visible: Boolean,
        val pillHeightDp: Int,
        val activeDotDp: Int,
        val inactiveDotDp: Int,
        val dotGapDp: Int,
        val pillWidthDp: Int,
        val hitWidthDp: Int,
        val hitHeightDp: Int,
        val bottomOffsetDp: Int,
    )

    /** §7.5 long-press sheet action order: active member actions first, then stack-level actions below. */
    enum class StackSheetAction {
        REVIEW, PERMISSIONS, RELOAD, RETRY, RECONFIGURE, APP_INFO,
        NEXT_WIDGET, PREV_WIDGET, REMOVE_MEMBER,
        EDIT_LAYOUT, RESIZE, MOVE_TO, REMOVE_STACK,
    }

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
            val shownIndex = candidates.indexOf(activeId).coerceAtLeast(0)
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
            out += StackTile(id, p, allIds, activeIndex, active, shownMemberIds = candidates, shownIndex = shownIndex)
        }
        return out
    }

    /** §7.2 / §7.3 / §7.4: step through shown member ids with wrap-around. */
    fun stepMemberId(shownMemberIds: List<String>, currentId: String, delta: Int): String? {
        if (shownMemberIds.isEmpty()) return null
        if (shownMemberIds.size == 1) return shownMemberIds[0]
        val idx = shownMemberIds.indexOf(currentId).let { if (it < 0) 0 else it }
        return shownMemberIds[Math.floorMod(idx + delta, shownMemberIds.size)]
    }

    fun nextMemberId(shownMemberIds: List<String>, currentId: String): String? = stepMemberId(shownMemberIds, currentId, +1)

    fun prevMemberId(shownMemberIds: List<String>, currentId: String): String? = stepMemberId(shownMemberIds, currentId, -1)

    /** §7.4 / WS-27: LTR Right=+1, Left=-1; RTL Left=+1, Right=-1. */
    fun keyStepDelta(isLeft: Boolean, rtl: Boolean): Int = if (isLeft) (if (rtl) +1 else -1) else (if (rtl) -1 else +1)

    /** §7.1: pill & hit-target dimensions. Hidden when [memberCount] <= 1. */
    fun pillGeometry(memberCount: Int, spanH: Int): PillGeometry {
        val visible = memberCount > 1
        val activeDot = 6
        val inactiveDot = 5
        val gap = 6
        val pillH = 16
        val hPad = 12 // 6 dp each side
        val dotsW = if (memberCount <= 0) 0 else activeDot + (memberCount - 1) * inactiveDot + (memberCount - 1) * gap
        val pillW = dotsW + hPad
        val hitH = if (spanH >= 2) 48 else 38
        val hitW = if (spanH >= 2) pillW + 16 else pillW + 8
        return PillGeometry(
            visible = visible,
            pillHeightDp = pillH,
            activeDotDp = activeDot,
            inactiveDotDp = inactiveDot,
            dotGapDp = gap,
            pillWidthDp = pillW,
            hitWidthDp = hitW,
            hitHeightDp = hitH,
            bottomOffsetDp = 4,
        )
    }

    /** §7.7: 150 ms crossfade, 0 ms (instant) with reduced motion. */
    fun crossfadeMs(reducedMotion: Boolean): Int = if (reducedMotion) 0 else CROSSFADE_MS

    /** §7.5: long-press sheet action list in exact spec order. */
    fun sheetActions(
        active: ActiveMember,
        memberCount: Int,
        canReload: Boolean = false,
        canReconfigure: Boolean = false,
        appInstalled: Boolean = false,
        assisted: Boolean = false,
    ): List<StackSheetAction> = buildList {
        when (active) {
            is ActiveMember.ConsentPlaceholder -> {
                if (active.tile.reason != ConsentUi.Reason.Update) add(StackSheetAction.REVIEW)
            }
            is ActiveMember.LiveCard -> {
                add(StackSheetAction.PERMISSIONS)
                if (canReload) add(StackSheetAction.RELOAD)
            }
            is ActiveMember.Hosted -> {
                if (active.tile.state == HostedWidgets.State.FAILED) add(StackSheetAction.RETRY)
                if (canReconfigure) add(StackSheetAction.RECONFIGURE)
                if (appInstalled) add(StackSheetAction.APP_INFO)
            }
        }
        if (memberCount > 1) {
            add(StackSheetAction.NEXT_WIDGET)
            add(StackSheetAction.PREV_WIDGET)
            add(StackSheetAction.REMOVE_MEMBER)
        }
        add(StackSheetAction.EDIT_LAYOUT)
        add(StackSheetAction.RESIZE)
        if (assisted) add(StackSheetAction.MOVE_TO)
        add(StackSheetAction.REMOVE_STACK)
    }

    fun activeLabel(active: ActiveMember, fallback: String, notInstalled: String = fallback): String = when (active) {
        // Recheck 24 group 5 (M): a member whose widget isn't installed is named by its title, else "Widget not installed", never its raw id.
        is ActiveMember.Hosted -> active.tile.label?.takeIf { it.isNotBlank() }
            ?: if (active.tile.state == dev.nasawa.configlauncher.hosted.HostedWidgets.State.NOT_INSTALLED) notInstalled else active.tile.id.ifBlank { fallback }
        is ActiveMember.LiveCard -> active.live.title?.takeIf { it.isNotBlank() } ?: active.live.id.ifBlank { fallback }
        is ActiveMember.ConsentPlaceholder -> active.tile.title?.takeIf { it.isNotBlank() } ?: active.tile.id?.takeIf { it.isNotBlank() } ?: fallback
    }
}

package dev.nasawa.configlauncher.store

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** `.configlauncher/status.json`: last load result, errors, file hash, time (ARCHITECTURE.md §16/§17). */
object StatusJson {
    const val FILE = "status.json"
    /** #339: B6 is up over a launcher.json that loads: the phone's unsaved change waits for Use file / Keep mine. */
    const val CONFLICT = "conflict"

    fun resultOf(issue: Issue): String = when (issue) {
        is Issue.ParseError -> "parse_error"
        is Issue.Invalid -> "invalid"
        is Issue.TooNew -> "too_new"
        else -> "error"
    }

    private fun fmt(p: String) = SimpleDateFormat(p, Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }

    fun iso(ms: Long): String = fmt("yyyy-MM-dd'T'HH:mm:ss'Z'").format(Date(ms))

    /** `launcher.<UTC timestamp>.json`, sortable and safe on every SAF provider. */
    fun brokenFileName(ms: Long): String = "launcher." + fmt("yyyyMMdd'T'HHmmss'Z'").format(Date(ms)) + ".json"

    fun encode(
        result: String, errors: List<String>, hash: String?, ms: Long,
        backupError: String? = null, conflictFiles: List<String> = emptyList(), folder: String? = null, revision: Long? = null,
        warnings: List<String> = emptyList(),
        consent: Map<String, Pair<String, String?>>? = null,
        appWidgets: Map<String, String>? = null,
        widgetStacks: Map<String, StackStatus>? = null,
    ): ByteArray = buildJsonObject {
        put("result", result)
        put("errors", JsonArray(errors.map { JsonPrimitive(it) }))
        // #79: never reject the file (skipped elements, overrides naming no element); ux.md §15.1.
        put("warnings", JsonArray(warnings.map { JsonPrimitive(it) }))
        put("hash", hash)
        // #55: receipt only; the content hash stays the authority (decision 19). null when rejected.
        put("revision", revision)
        put("time", iso(ms))
        // §17 Q4: null when the private backup copy is current.
        put("backupError", backupError)
        // OQ-21: never loaded, merged or deleted; listed so the agent/user can clean up.
        put("conflictFiles", JsonArray(conflictFiles.map { JsonPrimitive(it) }))
        // #57: where this launcher.json is, so you can tell it's the active one.
        put("folder", folder)
        // #138: per widget id, its state on this phone (+ the §17.13 sentence). Never the approvals themselves.
        if (consent != null) put("consent", buildJsonObject {
            consent.toSortedMap().forEach { (id, v) -> put(id, buildJsonObject { put("state", v.first); v.second?.let { put("warning", it) } }) }
        })
        // #300: per appWidget element id, its resolved state on this phone (native-widgets.md §2.4). Never the appWidgetId.
        if (appWidgets != null) put("appWidgets", buildJsonObject { appWidgets.toSortedMap().forEach { (id, s) -> put(id, s) } })
        // #474 S2: per widgetStack id, its member ids in order and active member id (widget-stacks.md §3).
        if (widgetStacks != null) put("widgetStacks", buildJsonObject {
            widgetStacks.toSortedMap().forEach { (id, st) ->
                put(id, buildJsonObject {
                    put("members", JsonArray(st.members.map { JsonPrimitive(it) }))
                    st.active?.let { put("active", it) }
                })
            }
        })
    }.toString().plus("\n").toByteArray(Charsets.UTF_8)

    /** #474 S2: one stack's status.json entry (widget-stacks.md §3). */
    data class StackStatus(val members: List<String>, val active: String?)
}

/** #535 item 5: a card whose layout left [count] nodes out for space (dynamic-widgets.md: smallest layout + drop by priority). */
internal fun droppedRowsWarning(path: String, id: String, count: Int): String {
    val what = if (count == 1) "1 row or item" else "$count rows or items"
    return """$path: widget "$id" doesn't have room for all of its content at this size, so $what ${if (count == 1) "is" else "are"} left out. Make the widget larger to show everything."""
}

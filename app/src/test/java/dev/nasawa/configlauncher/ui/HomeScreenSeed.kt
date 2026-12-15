package dev.nasawa.configlauncher.ui

import androidx.test.core.app.ApplicationProvider
import dev.nasawa.configlauncher.ConfigLauncherApp
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement
import java.io.File

/** Seeds `launcher.json` for a real-HomeScreen test (run before the activity launches): the card-usage fixture, re-laid-out. */
internal object HomeScreenSeed {
    fun item(vararg kv: Pair<String, Any>) = JsonObject(kv.associate { (k, v) ->
        k to when (v) { is Int -> JsonPrimitive(v); is String -> JsonPrimitive(v); is JsonElement -> v; else -> error("$k") }
    })

    /** Not installed in the test sandbox, so opening it toasts `Not installed` (observable, no real launch). */
    const val ABSENT = "com.example.absent"

    fun app(id: String, label: String, x: Int, y: Int, pkg: String = "com.android.settings") =
        item("id" to id, "type" to "app", "package" to pkg, "label" to label, "x" to x, "y" to y)

    /** An app inside a folder: no x/y (those are a page-grid field). */
    fun folderApp(id: String, label: String, pkg: String) =
        item("id" to id, "type" to "app", "package" to pkg, "label" to label)

    /** A dock entry (no x/y allowed there). */
    fun dockApp(id: String, label: String, pkg: String = ABSENT) =
        item("id" to id, "type" to "app", "package" to pkg, "label" to label)

    fun folder(id: String, label: String, x: Int, y: Int, items: List<JsonObject> = emptyList()) =
        item("id" to id, "type" to "folder", "label" to label, "x" to x, "y" to y, "items" to JsonArray(items))

    /** [pageItems] go on the first page; [extraPages] follow; the card sits at ([cx], [cy]) 2×2; [layouts] replaces its layouts when given. */
    fun rule(
        pageItems: List<JsonObject>, cx: Int = 2, cy: Int = 0, extraPages: Int = 0, layouts: String? = null,
        /** Adds these capability kinds (ui.openUrl, say) to the card's capabilities when missing. */
        addCapabilities: List<String> = emptyList(),
        dock: (String) -> List<JsonObject> = { listOf(dockApp("d-settings", "DockApp")) },
        /** More grid elements (an `appWidget`, say) after the card; the provider must be installed with [hostedProvider]. */
        extraElements: List<JsonObject> = emptyList(), hostedProvider: Boolean = false, boundWidget: Pair<String, Int>? = null,
        page2Items: List<JsonObject> = emptyList(),
        extraElementsFor: ((String) -> List<JsonObject>)? = null,
        /** Page 1's items by test name, when a test needs a different layout per case; replaces [pageItems]. */
        pageItemsFor: ((String) -> List<JsonObject>)? = null,
        /** More bound widgets (id to appWidgetId) beside [boundWidget], each bound to the same provider. */
        moreBound: List<Pair<String, Int>> = emptyList(),
        /** The installed provider's minWidth × minHeight in px (default 100 × 100). */
        providerMinPx: Pair<Int, Int> = 100 to 100,
    ): TestRule = object : TestRule {
        override fun apply(base: Statement, d: Description) = object : Statement() {
            override fun evaluate() {
                val app = ApplicationProvider.getApplicationContext<ConfigLauncherApp>()
                app.getSharedPreferences("settings", 0).edit().putBoolean("appOnly", true).putBoolean("homePromptShown", true).commit()
                val raw = File(System.getProperty("repoRoot"), "test-fixtures/configs/valid/card-usage.json").readText()
                val json = Json.parseToJsonElement(raw).jsonObject.toMutableMap()
                val page = json["pages"]!!.jsonArray[0].jsonObject.toMutableMap()
                page["items"] = JsonArray(pageItemsFor?.invoke(d.methodName) ?: pageItems)
                json["pages"] = JsonArray(listOf(JsonObject(page)) + (1..extraPages).map { item("id" to "p${it + 1}", "items" to JsonArray(if (it == 1) page2Items else emptyList())) })
                val el = json["elements"]!!.jsonArray[0].jsonObject.toMutableMap()
                el["x"] = JsonPrimitive(cx); el["y"] = JsonPrimitive(cy); el["w"] = JsonPrimitive(2); el["h"] = JsonPrimitive(2)
                if (layouts != null) { el.remove("summary"); el["layouts"] = Json.parseToJsonElement(layouts) }
                if (addCapabilities.isNotEmpty()) {
                    val caps = el["capabilities"]?.jsonArray?.toMutableList() ?: mutableListOf()
                    for (k in addCapabilities) if (caps.none { (it.jsonObject["kind"] as? JsonPrimitive)?.content == k }) caps += Json.parseToJsonElement("""{"kind":"$k"}""")
                    el["capabilities"] = JsonArray(caps)
                }
                json["elements"] = JsonArray(listOf(JsonObject(el)) + (extraElementsFor?.invoke(d.methodName) ?: extraElements))
                if (hostedProvider) installProvider(app, minW = providerMinPx.first, minH = providerMinPx.second, boundId = boundWidget?.second, moreBoundIds = moreBound.map { it.second })
                if (boundWidget != null) {
                    val w = File(app.filesDir, "widgets"); w.mkdirs()
                    val bindings = (listOf(boundWidget) + moreBound).joinToString(",") { (id, wid) ->
                        """"$id":{"appWidgetId":$wid,"provider":{"package":"com.example.gallery","class":".GalleryWidget"},"profile":"personal","state":"bound"}""" }
                    File(w, "bindings.json").writeText("""{"version":1,"bindings":{$bindings}}""")
                }
                json["dock"] = JsonArray(dock(d.methodName))
                val f = File(app.filesDir, "config/source/launcher.json"); f.parentFile!!.mkdirs()
                f.writeText(JsonObject(json).toString())
                kotlinx.coroutines.runBlocking { app.store.engine.poll(force = true) }
                base.evaluate()
            }
        }
    }

    /** A configure-free provider `com.example.gallery/.GalleryWidget`: home binds it silently once it is resumed. */
    fun installProvider(app: ConfigLauncherApp, minW: Int = 100, minH: Int = 100, maxW: Int = 0, maxH: Int = 0, target: Pair<Int, Int>? = null, boundId: Int? = null, moreBoundIds: List<Int> = emptyList()) {
        val info = android.appwidget.AppWidgetProviderInfo().apply {
            provider = android.content.ComponentName("com.example.gallery", "com.example.gallery.GalleryWidget")
            minWidth = minW; minHeight = minH; maxResizeWidth = maxW; maxResizeHeight = maxH
            if (target != null && android.os.Build.VERSION.SDK_INT >= 31) { targetCellWidth = target.first; targetCellHeight = target.second }
            resizeMode = android.appwidget.AppWidgetProviderInfo.RESIZE_BOTH
            android.appwidget.AppWidgetProviderInfo::class.java.getField("providerInfo").set(this, android.content.pm.ActivityInfo().apply {
                packageName = "com.example.gallery"; name = "com.example.gallery.GalleryWidget"
                applicationInfo = android.content.pm.ApplicationInfo().apply { packageName = "com.example.gallery"; uid = android.os.Process.myUid() }
            })
        }
        org.robolectric.Shadows.shadowOf(android.appwidget.AppWidgetManager.getInstance(app))
            .apply { setAllowedToBindAppWidgets(true); addInstalledProvidersForProfile(android.os.Process.myUserHandle(), info); if (boundId != null) putWidgetInfo(boundId, info); moreBoundIds.forEach { putWidgetInfo(it, info) } }
    }

    fun widget(id: String, x: Int, y: Int, w: Int = 2, h: Int = 2, page: String = "usage") = Json.parseToJsonElement(
        """{"id":"$id","type":"appWidget","requires":5,"page":"$page","x":$x,"y":$y,"w":$w,"h":$h,
           "content":{"provider":{"package":"com.example.gallery","class":".GalleryWidget"}}}""").jsonObject

    /** A card that is not allowed yet (it opens links and names a source), so home shows its `Needs your OK` consent tile. */
    fun consentCard(id: String, x: Int, y: Int, w: Int = 2, h: Int = 2) = Json.parseToJsonElement(
        """{"id":"$id","type":"card","requires":4,"page":"usage","x":$x,"y":$y,"w":$w,"h":$h,"title":"Needs OK","source":"status.example.com",
           "capabilities":[{"kind":"data.file"},{"kind":"ui.openUrl"}],"layouts":{"${w}x$h":[{"type":"text","text":"b"}]}}""").jsonObject
}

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

    /** A dock entry (no x/y allowed there). */
    fun dockApp(id: String, label: String, pkg: String = ABSENT) =
        item("id" to id, "type" to "app", "package" to pkg, "label" to label)

    fun folder(id: String, label: String, x: Int, y: Int) =
        item("id" to id, "type" to "folder", "label" to label, "x" to x, "y" to y, "items" to JsonArray(emptyList()))

    /** [pageItems] go on the first page; [extraPages] follow; the card sits at ([cx], [cy]) 2×2; [layouts] replaces its layouts when given. */
    fun rule(
        pageItems: List<JsonObject>, cx: Int = 2, cy: Int = 0, extraPages: Int = 0, layouts: String? = null,
        dock: (String) -> List<JsonObject> = { listOf(dockApp("d-settings", "DockApp")) },
    ): TestRule = object : TestRule {
        override fun apply(base: Statement, d: Description) = object : Statement() {
            override fun evaluate() {
                val app = ApplicationProvider.getApplicationContext<ConfigLauncherApp>()
                app.getSharedPreferences("settings", 0).edit().putBoolean("appOnly", true).putBoolean("homePromptShown", true).commit()
                val raw = File(System.getProperty("repoRoot"), "test-fixtures/configs/valid/card-usage.json").readText()
                val json = Json.parseToJsonElement(raw).jsonObject.toMutableMap()
                val page = json["pages"]!!.jsonArray[0].jsonObject.toMutableMap()
                page["items"] = JsonArray(pageItems)
                json["pages"] = JsonArray(listOf(JsonObject(page)) + (1..extraPages).map { item("id" to "p${it + 1}", "items" to JsonArray(emptyList())) })
                val el = json["elements"]!!.jsonArray[0].jsonObject.toMutableMap()
                el["x"] = JsonPrimitive(cx); el["y"] = JsonPrimitive(cy); el["w"] = JsonPrimitive(2); el["h"] = JsonPrimitive(2)
                if (layouts != null) { el.remove("summary"); el["layouts"] = Json.parseToJsonElement(layouts) }
                json["elements"] = JsonArray(listOf(JsonObject(el)))
                json["dock"] = JsonArray(dock(d.methodName))
                val f = File(app.filesDir, "config/source/launcher.json"); f.parentFile!!.mkdirs()
                f.writeText(JsonObject(json).toString())
                kotlinx.coroutines.runBlocking { app.store.engine.poll(force = true) }
                base.evaluate()
            }
        }
    }
}

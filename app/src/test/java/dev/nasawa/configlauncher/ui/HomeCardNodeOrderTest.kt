package dev.nasawa.configlauncher.ui

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.os.Bundle
import android.view.View
import android.view.accessibility.AccessibilityManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.ConfigLauncherApp
import dev.nasawa.configlauncher.MainActivity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.junit.runners.model.Statement
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/**
 * #435: the real HomeScreen, with TalkBack's swipe order read from the traversal-before links the a11y provider
 * hands a screen reader. The card's own stop (name + long-press actions) must sit in its grid cell's group,
 * directly before its contents, not outside the chain (which a device reads at the top of the window).
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class HomeCardNodeOrderTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    @get:Rule val chain: RuleChain = RuleChain.outerRule(Seed()).around(compose)

    private class Seed : TestRule {
        override fun apply(base: Statement, d: Description) = object : Statement() {
            override fun evaluate() {
                val app = ApplicationProvider.getApplicationContext<ConfigLauncherApp>()
                app.getSharedPreferences("settings", 0).edit().putBoolean("appOnly", true).putBoolean("homePromptShown", true).commit()
                val raw = File(System.getProperty("repoRoot"), "test-fixtures/configs/valid/card-usage.json").readText()
                val json = Json.parseToJsonElement(raw).jsonObject.toMutableMap()
                fun item(vararg kv: Pair<String, Any>) = JsonObject(kv.associate { (k, v) ->
                    k to when (v) { is Int -> JsonPrimitive(v); is String -> JsonPrimitive(v); else -> v as JsonArray }
                })
                val page = json["pages"]!!.jsonArray[0].jsonObject.toMutableMap()
                page["items"] = JsonArray(listOf(
                    item("id" to "f-folder", "type" to "folder", "label" to "Folder", "x" to 0, "y" to 0, "items" to JsonArray(emptyList())),
                    item("id" to "a-appa", "type" to "app", "package" to "com.android.settings", "label" to "AppA", "x" to 0, "y" to 3),
                ))
                // A second page, so the page dots exist and their place before the dock is pinned too.
                json["pages"] = JsonArray(listOf(JsonObject(page), item("id" to "p2", "items" to JsonArray(emptyList()))))
                val el = json["elements"]!!.jsonArray[0].jsonObject.toMutableMap()
                // The actions test draws a Refresh (ui.reload) button above a metric, like Claw's step-7 card.
                if ("Actions" in d.methodName) {
                    el.remove("summary")
                    el["layouts"] = Json.parseToJsonElement(
                        """{"4x3":[{"type":"row","children":[{"type":"button","label":"Refresh","tap":{"kind":"ui.reload"}}]},
                           {"type":"metric","label":"CPU","value":"12"}]}""")
                }
                el["x"] = JsonPrimitive(2); el["y"] = JsonPrimitive(0); el["w"] = JsonPrimitive(2); el["h"] = JsonPrimitive(2)
                json["elements"] = JsonArray(listOf(JsonObject(el)))
                json["dock"] = JsonArray(listOf(item("id" to "d-settings", "type" to "app", "package" to "com.android.settings", "label" to "DockApp")))
                val f = File(app.filesDir, "config/source/launcher.json"); f.parentFile!!.mkdirs()
                f.writeText(JsonObject(json).toString())
                kotlinx.coroutines.runBlocking { app.store.engine.poll(force = true) }
                base.evaluate()
            }
        }
    }

    private val beforeKey = "android.view.accessibility.extra.EXTRA_DATA_TEST_TRAVERSALBEFORE_VAL"

    private fun said(n: SemanticsNode): String =
        (n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ")
            ?: n.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }).orEmpty()

    /** The swipe order a screen reader gets: the traversal-before chain from its single head. */
    private fun swipeOrder(): List<SemanticsNode> {
        val am = ApplicationProvider.getApplicationContext<Context>().getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        shadowOf(am).setEnabled(true)
        shadowOf(am).setTouchExplorationEnabled(true)
        shadowOf(am).setEnabledAccessibilityServiceList(listOf(AccessibilityServiceInfo()))
        compose.activityRule.scenario.recreate()
        compose.waitForIdle()
        val provider = (compose.onRoot().fetchSemanticsNode().root as View).accessibilityNodeProvider!!
        val all = (compose.onAllNodes(SemanticsMatcher("all") { true }, useUnmergedTree = true).fetchSemanticsNodes() +
            compose.onAllNodes(SemanticsMatcher("all") { true }).fetchSemanticsNodes()).associateBy { it.id }
        val next = mutableMapOf<Int, Int>()
        for (id in all.keys) {
            val info = provider.createAccessibilityNodeInfo(id) ?: continue
            provider.addExtraDataToAccessibilityNodeInfo(id, info, beforeKey,
                Bundle().apply { putString("android.view.accessibility.extra.EXTRA_DATA_REQUESTED", beforeKey) })
            info.extras.getInt(beforeKey, -1).takeIf { it >= 0 }?.let { next[id] = it }
        }
        val head = next.keys.filter { it !in next.values }
        assertEquals("one traversal chain", 1, head.size)
        val out = mutableListOf<SemanticsNode>()
        var cur: Int? = head.single()
        while (cur != null && out.none { it.id == cur }) { out += all.getValue(cur); cur = next[cur] }
        return out
    }

    @Test fun theCardStopIsReadInItsGridCellDirectlyBeforeItsContents() {
        val order = swipeOrder()
        val names = order.map(::said)
        val card = names.indexOf("Agent usage, widget")
        assertTrue("the card's own stop is in the swipe order (a device reads a stop left out of it at the window top): $names", card >= 0)
        assertEquals(
            listOf("More options", "Page 1, page 1 of 2", "Folder", "Agent usage, widget", "Agent usage, no value. Context, no value, percent", "stale", "AppA", "Page 1 of 2", "DockApp, dock"),
            names.drop(names.indexOf("More options")),
        )
        assertTrue("top bar first: $names", names.indexOf("Apps") in 0 until card)
        // The stop is the one carrying the card's long-press sheet and its custom actions.
        val stop = order[card].config
        assertTrue(stop.getOrNull(SemanticsActions.OnLongClick) != null)
        assertEquals("Permissions", stop.getOrNull(SemanticsActions.CustomActions)?.first()?.label)
        assertTrue("Reload data" in stop.getOrNull(SemanticsActions.CustomActions).orEmpty().map { it.label })
    }
    /** #436: the English `Page %1$d of %2$d` fallback keeps Latin digits on an Arabic device (#431/#433 policy). */
    @Test @Config(qualifiers = "ar-ldrtl-w411dp-h891dp-port-xhdpi")
    fun pageDotsSayLatinDigitsForTheEnglishFallbackOnAnArabicDevice() {
        compose.waitForIdle()
        val dots = compose.onAllNodes(SemanticsMatcher("page dots") { n ->
            n.config.getOrNull(SemanticsProperties.ContentDescription)?.any { it.startsWith("Page ") } == true
        }).fetchSemanticsNodes().map(::said).toSet()
        // The dots, and the top bar's page label (same English-fallback rule).
        assertEquals(setOf("Page 1 of 2", "Page 1, page 1 of 2"), dots)
        assertTrue("the device locale itself would use other digits", String.format(java.util.Locale("ar"), "%d", 1) != "1")
    }
    /** Claw's step 7 (kept from #432–#434): card stop → metrics → its actions → the next grid item → dots → dock. */
    @Test fun withAHeaderTheCardsActionsFollowItsMetricsThenTheNextItemDotsAndDock() {
        val names = swipeOrder().map(::said)
        val card = names.indexOf("Agent usage, widget")
        assertTrue("the card's own stop is in the swipe order: $names", card >= 0)
        assertEquals(listOf("Folder"), names.subList(card - 1, card))
        assertEquals(
            listOf("Agent usage, widget", "CPU, 12", "Reload data", "AppA", "Page 1 of 2", "DockApp, dock"),
            names.drop(card).filterNot { it.startsWith("stale") },
        )
    }
}

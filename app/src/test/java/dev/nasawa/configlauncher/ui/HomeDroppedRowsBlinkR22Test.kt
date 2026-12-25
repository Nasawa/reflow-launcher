package dev.nasawa.configlauncher.ui

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.ConfigLauncherApp
import dev.nasawa.configlauncher.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Recheck 22 slice 7: swipes, stack switches and recreates never blink the dropped-rows note to 0 or a smaller count. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class HomeDroppedRowsBlinkR22Test {
    private val compose = createAndroidComposeRule<MainActivity>()

    private fun lines(n: Int) = (1..n).joinToString(",") { """{"type":"text","text":"Row $it","priority":${if (it > 2) 1 else 9}}""" }

    private fun nestedCard(id: String, placement: String) =
        """{"id":"$id","type":"card","requires":6,$placement"title":"$id","capabilities":[{"kind":"data.file"}],
           "layouts":{"4x2":[{"type":"text","text":"Kept","priority":9},{"type":"column","priority":1,"children":[${lines(6)}]}]}}"""

    private val seed = HomeScreenSeed.rule(
        pageItems = emptyList(), extraPages = 1,
        extraElementsFor = { name ->
            if ("stack" in name || "Stack" in name) listOf(Json.parseToJsonElement(
                """{"id":"stack-1","type":"widgetStack","requires":8,"page":"p2","x":0,"y":0,"w":4,"h":2,"members":[
                  ${nestedCard("m-drop", "")},
                  ${nestedCard("m-drop2", "")}
                ]}""") as JsonObject)
            else listOf(Json.parseToJsonElement(nestedCard("d-card", "\"page\":\"p2\",\"x\":0,\"y\":0,\"w\":4,\"h\":2,")) as JsonObject)
        },
    )
    @get:Rule val chain: RuleChain = RuleChain.outerRule(seed).around(compose)

    private val app get() = ApplicationProvider.getApplicationContext<ConfigLauncherApp>()
    private val seen = mutableListOf<List<String>>()

    private fun notes() = app.store.engine.warnings.value.filter { "left out" in it }

    private fun settle() { compose.waitForIdle(); Thread.sleep(200); org.robolectric.shadows.ShadowLooper.idleMainLooper(); compose.waitForIdle() }

    private fun watch() {
        CoroutineScope(Dispatchers.Main).launch { app.store.engine.warnings.collect { seen += it.filter { w -> "left out" in w } } }
    }

    private fun sample() { seen += notes() }

    private fun swipe(left: Boolean) {
        compose.mainClock.autoAdvance = false
        compose.onAllNodes(isRoot()).onFirst().performTouchInput { if (left) swipeLeft() else swipeRight() }
        repeat(80) {
            compose.mainClock.advanceTimeByFrame()
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            sample()
        }
        compose.mainClock.autoAdvance = true
        settle()
        sample()
    }

    private fun countOf(note: String): Int {
        val m = Regex("so (\\d+) rows?").find(note) ?: Regex("so 1 row").find(note)
        if (note.contains("so 1 row or item")) return 1
        return Regex("so (\\d+)").find(note)?.groupValues?.get(1)?.toInt() ?: -1
    }

    @Test fun swipeAwayAndBackNeverBlinksTheNote() {
        compose.waitForIdle()
        swipe(left = true)
        val start = notes()
        println("START " + start)
        assertEquals("note showing: " + start, 1, start.size)
        sample()
        swipe(left = false)
        swipe(left = true)
        println("SEQ " + seen)
        assertTrue("samples recorded", seen.isNotEmpty())
        assertTrue("swipe never clears or shrinks the note: " + seen, seen.all { it.size == 1 && "so 6 rows or items" in it[0] })
    }

    @Test fun stackMemberSwitchNeverBlinksTheNote() {
        compose.waitForIdle()
        swipe(left = true)
        val start = notes()
        println("STACK START " + start)
        sample()
        app.stackSelection.select("stack-1", "m-drop2")
        settle()
        app.stackSelection.select("stack-1", "m-drop")
        settle()
        assertTrue("stack samples recorded", seen.isNotEmpty())
        assertTrue("stack switch never clears the first member note: " + seen, seen.all { snap -> snap.any { it.startsWith("elements[1].members[0]:") && "so 6 rows or items" in it } })
    }
    @Test fun recreateNeverBlinksTheNote() {
        compose.waitForIdle()
        swipe(left = true)
        assertEquals(1, notes().size)
        seen.clear()
        sample()
        compose.activityRule.scenario.recreate()
        settle()
        sample()
        swipe(left = true)
        assertTrue("recreate never clears the note: " + seen, seen.isNotEmpty() && seen.all { it.size == 1 && "so 6 rows or items" in it[0] })
    }
}

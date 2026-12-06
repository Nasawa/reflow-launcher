package dev.nasawa.configlauncher.ui

import android.content.Context
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.hasText
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.ConfigLauncherApp
import dev.nasawa.configlauncher.MainActivity
import dev.nasawa.configlauncher.R
import dev.nasawa.configlauncher.config.ConfigCodec
import dev.nasawa.configlauncher.config.Elements
import dev.nasawa.configlauncher.model.LauncherConfig
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/**
 * #469 item 4 (Archimedes): a reload of launcher.json does not close the Undo snackbar. The snackbar closes only on
 * timeout, dismiss, or an Undo tap. Undo checks the file as it is at tap time: an already-present id takes the
 * already-back path and changes nothing; otherwise the held item is restored into the reloaded file with the existing
 * fallbacks, never rewriting other items. The clock is the test's (`mainClock`); the store's 10 s window is not advanced.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class HomeUndoReloadTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val seed = HomeScreenSeed.rule(pageItems = listOf(HomeScreenSeed.app("a-a", "AppA", 0, 2, HomeScreenSeed.ABSENT)))
    @get:Rule val chain: RuleChain = RuleChain.outerRule(seed).around(compose)

    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()
    private val app get() = compose.activity.application as ConfigLauncherApp
    private val card = "Agent usage, widget"
    private val source get() = File(app.filesDir, "config/source/launcher.json")

    private fun step(until: () -> Boolean): Boolean {
        var frames = 0
        while (!until() && frames++ < 1500) {
            compose.mainClock.advanceTimeByFrame()
            shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(4)
        }
        return frames < 1500
    }


    private fun labels(n: androidx.compose.ui.semantics.SemanticsNode): List<String> =
        listOfNotNull(n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" "),
            n.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }) + n.children.flatMap(::labels)

    private fun shown(): List<String> = compose.onAllNodes(SemanticsMatcher("text") { n ->
        n.config.getOrNull(SemanticsProperties.Text) != null
    }, useUnmergedTree = true).fetchSemanticsNodes().flatMap { n ->
        n.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
    }

    private fun undoLabel() = ctx.getString(R.string.merge_undo)

    private fun removeTheCard() {
        compose.waitForIdle()
        val label = ctx.getString(R.string.action_remove_home)
        compose.mainClock.autoAdvance = false
        val node = compose.onAllNodes(SemanticsMatcher("offers remove") { n ->
            n.config.getOrNull(SemanticsActions.CustomActions)?.any { it.label == label } == true &&
                n.config.getOrNull(SemanticsProperties.ContentDescription)?.any { card in it } == true
        }, useUnmergedTree = true).fetchSemanticsNodes().first()
        val action = node.config.getOrNull(SemanticsActions.CustomActions)!!.first { it.label == label }
        compose.runOnUiThread { action.action() }
        assertTrue("the Undo snackbar is up", step { compose.onAllNodesWithText(undoLabel()).fetchSemanticsNodes().isNotEmpty() })
        assertTrue(shown().any { it.startsWith("Removed ") && "Agent usage" in it })
        // The Remove write is debounced (~750 ms). Wait until it has landed so a later poll is not skipped
        // (poll returns false while edits are pending) and does not get overwritten by that flush.
        runBlocking { app.store.engine.flush() }
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertTrue("Remove has reached the file", config().elements.orEmpty().none { (it["id"] as JsonPrimitive).content == "w-usage" })
    }

    private fun writeAndReload(c: LauncherConfig) {
        source.writeText(ConfigCodec.encode(c))
        runBlocking { app.store.engine.poll(force = true) }
        shadowOf(android.os.Looper.getMainLooper()).idle()
        compose.mainClock.advanceTimeByFrame()
        shadowOf(android.os.Looper.getMainLooper()).idle()
    }

    private fun config(): LauncherConfig = app.store.shownConfig()

    private fun placeCard(c: LauncherConfig, x: Int, y: Int): LauncherConfig {
        val el = c.elements.orEmpty().first { (it["id"] as JsonPrimitive).content == "w-usage" }
        val moved = JsonObject(el + ("x" to JsonPrimitive(x)) + ("y" to JsonPrimitive(y)))
        return c.copy(elements = c.elements!!.map { if ((it["id"] as JsonPrimitive).content == "w-usage") moved else it })
    }

    @Test fun aReloadDoesNotCloseTheSnackbarAndAlreadyBackChangesNothing() {
        val before = config()
        val original = Elements.placement(before.elements!!.first { (it["id"] as JsonPrimitive).content == "w-usage" })!!
        removeTheCard()
        // The agent put the card back, in other cells, and wrote launcher.json.
        writeAndReload(placeCard(before, x = 0, y = 3))
        assertTrue("the snackbar is still offered after the reload", compose.onAllNodesWithText(undoLabel()).fetchSemanticsNodes().isNotEmpty())
        assertTrue(shown().any { it.startsWith("Removed ") })
        val at = Elements.placement(config().elements!!.first { (it["id"] as JsonPrimitive).content == "w-usage" })!!
        assertEquals("the agent's placement is on screen before Undo", 0, at.x)
        assertEquals(3, at.y)
        compose.onNodeWithText(undoLabel()).performClick()
        assertTrue("already-back path", step { shown().any { it == ctx.getString(R.string.undo_element_back, "Agent usage") } })
        val after = Elements.placement(config().elements!!.first { (it["id"] as JsonPrimitive).content == "w-usage" })!!
        assertEquals("Undo changes nothing: the agent's cells stay", 0, after.x)
        assertEquals(3, after.y)
        assertTrue("not rewritten to the pre-remove cells ${original.x},${original.y}", after.x != original.x || after.y != original.y)
        compose.mainClock.autoAdvance = true
    }

    @Test fun undoAfterAReloadRestoresIntoTheNewFileWithoutMovingOthers() {
        val before = config()
        removeTheCard()
        // Reloaded file: the card is still gone; AppA sits in the card's old cells.
        val taken = before.copy(
            elements = emptyList(),
            pages = before.pages.map { p ->
                p.copy(items = p.items.map { i -> if (i.id == "a-a") (i as dev.nasawa.configlauncher.model.AppItem).copy(x = 2, y = 0) else i })
            },
        )
        writeAndReload(taken)
        assertTrue("the snackbar is still offered after the reload", compose.onAllNodesWithText(undoLabel()).fetchSemanticsNodes().isNotEmpty())
        assertTrue("AppA was not removed by the reload", compose.onAllNodes(hasText("AppA"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
        compose.onNodeWithText(undoLabel()).performClick()
        assertTrue("the card is back", step { config().elements.orEmpty().any { (it["id"] as JsonPrimitive).content == "w-usage" } })
        val cardPlace = Elements.placement(config().elements!!.first { (it["id"] as JsonPrimitive).content == "w-usage" })!!
        val appA = config().pages.first().items.first { it.id == "a-a" }
        assertEquals("AppA stays in the cells the reloaded file gave it", 2, appA.x)
        assertEquals(0, appA.y)
        assertTrue("the card used a free rectangle, not AppA's cells (${cardPlace.x},${cardPlace.y})",
            cardPlace.x != 2 || cardPlace.y != 0)
        compose.mainClock.autoAdvance = true
    }

    @Test fun anIconReloadKeepsTheSnackbarAndAlreadyBackLeavesTheAgentsCells() {
        compose.waitForIdle()
        val label = ctx.getString(R.string.action_remove_home)
        compose.mainClock.autoAdvance = false
        val node = compose.onAllNodes(SemanticsMatcher("offers remove") { n ->
            n.config.getOrNull(SemanticsActions.CustomActions)?.any { it.label == label } == true && labels(n).any { "AppA" in it }
        }, useUnmergedTree = true).fetchSemanticsNodes().first()
        compose.runOnUiThread { node.config.getOrNull(SemanticsActions.CustomActions)!!.first { it.label == label }.action() }
        assertTrue("the icon Undo snackbar is up", step { compose.onAllNodesWithText(undoLabel()).fetchSemanticsNodes().isNotEmpty() })
        runBlocking { app.store.engine.flush() }
        val withApp = config().let { c ->
            c.copy(pages = c.pages.map { p ->
                p.copy(items = p.items + dev.nasawa.configlauncher.model.AppItem(
                    id = "a-a", packageName = HomeScreenSeed.ABSENT, label = "AppA", x = 0, y = 4))
            })
        }
        writeAndReload(withApp)
        assertTrue("the snackbar is still offered after the reload", compose.onAllNodesWithText(undoLabel()).fetchSemanticsNodes().isNotEmpty())
        compose.onNodeWithText(undoLabel()).performClick()
        assertTrue("already-back path", step { shown().any { it == ctx.getString(R.string.undo_element_back, "AppA") } })
        val appA = config().pages.first().items.first { it.id == "a-a" }
        assertEquals("the agent's cells stay", 0, appA.x)
        assertEquals(4, appA.y)
        compose.mainClock.autoAdvance = true
    }
}

package dev.nasawa.configlauncher.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.ConfigLauncherApp
import dev.nasawa.configlauncher.MainActivity
import dev.nasawa.configlauncher.R
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * #474 S5, Grace S11 (#540 review): the member-removal snackbar's Undo is wired to undoStackMember, so pressing it
 * puts the removed member back into its stack.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class HomeMemberUndoWiringTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val seed = HomeScreenSeed.rule(
        pageItems = listOf(HomeScreenSeed.app("a-a", "AppA", 0, 2, HomeScreenSeed.ABSENT)),
        extraElements = listOf(Json.parseToJsonElement(
            """{"id":"stack-1","type":"widgetStack","requires":8,"page":"usage","x":0,"y":3,"w":4,"h":2,"members":[
              {"id":"m-card","type":"card","requires":6,"title":"Stack Card","source":"status.example.com",
               "capabilities":[{"kind":"data.file"},{"kind":"ui.openUrl"}],
               "layouts":{"4x2":[{"type":"tile","tap":{"kind":"ui.openUrl","url":"{data:u}"},"children":[{"type":"text","text":"Open"}]}]}},
              {"id":"m-two","type":"card","requires":6,"title":"Second Card","source":"status.example.com",
               "capabilities":[{"kind":"data.file"},{"kind":"ui.openUrl"}],
               "layouts":{"4x2":[{"type":"text","text":"Two"}]}}
            ]}""").let { it as JsonObject }),
    )
    @get:Rule val chain: RuleChain = RuleChain.outerRule(seed).around(compose)
    private val app get() = ApplicationProvider.getApplicationContext<ConfigLauncherApp>()

    private fun step(until: () -> Boolean): Boolean {
        var frames = 0
        while (!until() && frames++ < 4000) { compose.mainClock.advanceTimeByFrame(); shadowOf(android.os.Looper.getMainLooper()).idle(); Thread.sleep(4) }
        return frames < 4000
    }
    private fun members(): Int {
        val stack = app.store.engine.state.value.config.elements.orEmpty().first { (it["id"] as kotlinx.serialization.json.JsonPrimitive).content == "stack-1" }
        return (stack["members"] as kotlinx.serialization.json.JsonArray).size
    }

    @Test fun s11MemberSnackbarUndoPutsTheRemovedMemberBack() {
        compose.waitForIdle()
        assertEquals(2, members())
        compose.onAllNodes(SemanticsMatcher("stack") { n ->
            n.config.getOrNull(SemanticsProperties.ContentDescription)?.any { "widget stack" in it } == true
        }).onFirst().performTouchInput { longClick() }
        compose.waitForIdle()
        compose.onNodeWithText(app.getString(R.string.stack_action_remove_member, "Stack Card")).performClick()
        val snack = app.getString(R.string.removed_stack_member, "Stack Card")
        assertTrue("member snackbar shown", step { compose.onAllNodesWithText(snack).fetchSemanticsNodes().isNotEmpty() })
        assertTrue("member removed", step { members() == 1 })
        compose.onNodeWithText(app.getString(R.string.merge_undo)).performClick()
        assertTrue("Undo on the member snackbar restores the member", step { members() == 2 })
    }
}

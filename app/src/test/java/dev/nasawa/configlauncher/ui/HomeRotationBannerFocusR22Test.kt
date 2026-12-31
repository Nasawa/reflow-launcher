package dev.nasawa.configlauncher.ui

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Recheck 22 slice 9 (Grace #567 B1b): a banner button has no rotation key, so rotation falls back to the first grid stop. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class HomeRotationBannerFocusR22Test {
    private val compose = createAndroidComposeRule<dev.nasawa.configlauncher.MainActivity>()
    private val seed = HomeScreenSeed.rule(
        pageItems = listOf(
            HomeScreenSeed.folder("f-folder", "Folder", 0, 0),
            HomeScreenSeed.app("a-b", "AppB", 1, 0, HomeScreenSeed.ABSENT),
        ),
        extraElementsFor = { listOf(HomeScreenSeed.consentCard("w-ok", 0, 3)) },
    )
    @get:Rule val chain: RuleChain = RuleChain.outerRule(seed).around(compose)

    private fun labels(n: SemanticsNode): List<String> =
        listOfNotNull(n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" "),
            n.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }) + n.children.flatMap(::labels)

    private fun focused(): List<String> = compose.onAllNodes(
        SemanticsMatcher("input-focused") { it.config.getOrNull(SemanticsProperties.Focused) == true }, useUnmergedTree = true,
    ).fetchSemanticsNodes().map { labels(it).firstOrNull() ?: "?" }

    private fun tabUntil(want: String) {
        var n = 0
        while (focused().none { it.startsWith(want) } && n++ < 20) {
            compose.onRoot().performKeyInput { pressKey(Key.Tab) }
            compose.waitForIdle()
        }
        assertTrue("Tab reached " + want + ", focus is " + focused(), focused().any { it.startsWith(want) })
    }

    private fun recreate() {
        compose.activityRule.scenario.recreate()
        compose.waitForIdle()
        repeat(GONE_WAIT_FRAMES + FOCUS_RESTORE_FRAMES + 4) { compose.waitForIdle() }
    }

    @Test fun recreateFromABannerButtonFallsBackToTheFirstGridStop() {
        tabUntil("Folder")
        tabUntil("Review")
        recreate()
        assertTrue("focus does not go back to the stop before the banner, and lands on the first grid stop Folder, not " + focused(),
            focused().none { "Folder" !in it } && focused().any { "Folder" in it })
    }
}

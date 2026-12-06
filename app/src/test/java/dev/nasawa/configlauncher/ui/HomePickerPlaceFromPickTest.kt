package dev.nasawa.configlauncher.ui

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.ConfigLauncherApp
import dev.nasawa.configlauncher.MainActivity
import dev.nasawa.configlauncher.R
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * #454 / #464 nit: HomeScreen's picker tap must go through [dev.nasawa.configlauncher.hosted.WidgetRuntime.placeFromPick],
 * so a stale listed size is clamped again. Calling [dev.nasawa.configlauncher.hosted.WidgetPlacement.place] with the raw
 * pick size would leave this hook uncalled.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class HomePickerPlaceFromPickTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val seed = HomeScreenSeed.rule(
        pageItems = listOf(HomeScreenSeed.app("a-a", "AppA", 0, 0, HomeScreenSeed.ABSENT)),
        hostedProvider = true,
    )
    @get:Rule val chain: RuleChain = RuleChain.outerRule(seed).around(compose)

    @After fun clearHook() {
        (compose.activity.application as ConfigLauncherApp).widgets.placeFromPickSeen = null
    }

    @Test fun thePickersTapGoesThroughPlaceFromPick() {
        val app = compose.activity.application as ConfigLauncherApp
        var seen = 0
        app.widgets.placeFromPickSeen = { seen++ }
        compose.waitForIdle()
        compose.onAllNodes(hasText("AppA") or hasContentDescription("AppA", substring = true), useUnmergedTree = true)
            .onFirst().performTouchInput { longClick() }
        compose.waitForIdle()
        compose.onNodeWithText(compose.activity.getString(R.string.action_edit_layout)).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(compose.activity.getString(R.string.action_add_widget)).performClick()
        compose.waitForIdle()
        val picks = app.widgets.picks(app.store.shownConfig().effectiveGrid)
        assertTrue("the picker has a provider to tap", picks.isNotEmpty())
        compose.onAllNodes(hasText(picks.first().label), useUnmergedTree = true).onFirst().performClick()
        compose.waitForIdle()
        assertTrue("HomeScreen onPick must call placeFromPick (seen=$seen)", seen > 0)
    }
}

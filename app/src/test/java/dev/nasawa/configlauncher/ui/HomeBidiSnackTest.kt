package dev.nasawa.configlauncher.ui

import android.content.Context
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.MainActivity
import dev.nasawa.configlauncher.R
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * #456 / #464 nit: HomeScreen snackbars wrap sentence-final English fallbacks with LRI…PDI in an RTL locale.
 * Dropping `bidi()` at a call site leaves the unwrapped string on the snackbar.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "ar-ldrtl-w411dp-h891dp-port-xhdpi")
class HomeBidiSnackTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val seed = HomeScreenSeed.rule(
        pageItems = listOf(
            HomeScreenSeed.folder("f-folder", "Folder", 0, 0),
            HomeScreenSeed.app("a-a", "AppA", 0, 1),
            HomeScreenSeed.app("a-b", "AppB", 1, 0),
        ),
    )
    @get:Rule val chain: RuleChain = RuleChain.outerRule(seed).around(compose)

    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()
    private fun lri(s: String) = "\u2066$s\u2069"

    private fun labels(n: androidx.compose.ui.semantics.SemanticsNode): List<String> =
        listOfNotNull(n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" "),
            n.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }) + n.children.flatMap(::labels)

    private fun shownTexts(): List<String> = compose.onAllNodes(SemanticsMatcher("any text") { n ->
        n.config.getOrNull(SemanticsProperties.Text) != null
    }, useUnmergedTree = true).fetchSemanticsNodes().flatMap { n ->
        n.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
    }

    private fun doAction(name: String, label: String) {
        val node = compose.onAllNodes(SemanticsMatcher("offers $label") { n ->
            n.config.getOrNull(SemanticsActions.CustomActions)?.any { it.label == label } == true && labels(n).any { name in it }
        }, useUnmergedTree = true).fetchSemanticsNodes().first()
        val action: CustomAccessibilityAction = node.config.getOrNull(SemanticsActions.CustomActions)!!.first { it.label == label }
        compose.runOnUiThread { action.action() }
    }

    private fun waitForSnack(want: String) {
        compose.mainClock.autoAdvance = false
        var frames = 0
        while (want !in shownTexts() && frames++ < 600) { compose.mainClock.advanceTimeByFrame(); Thread.sleep(2) }
        assertTrue("snackbar should be $want (got ${shownTexts()})", want in shownTexts())
    }

    @Test fun removingAnIconWrapsTheRemovedElementSnackbar() {
        doAction("AppA", ctx.getString(R.string.action_remove_home))
        waitForSnack(lri(ctx.getString(R.string.removed_element, "AppA")))
    }

    @Test fun removingAFolderWrapsTheRemovedFolderSnackbar() {
        doAction("Folder", ctx.getString(R.string.action_remove_home))
        waitForSnack(lri(ctx.getString(R.string.removed_folder, "Folder")))
    }

    @Test fun hidingAnAppWrapsTheHiddenSnackbar() {
        doAction("AppA", ctx.getString(R.string.action_hide))
        waitForSnack(lri(ctx.getString(R.string.app_hidden, "AppA")))
    }
}

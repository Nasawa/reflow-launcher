package dev.nasawa.configlauncher.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.apps.InstalledApps
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * #482 item 3 (Pragma): the empty dock says `Dock: drop apps here` on the landscape rail (`dock_empty_rail`, centred, 4 dp
 * side padding, automatic hyphenation) so it does not break mid-word in the narrow rail, and the wide bottom dock keeps
 * `Dock: long-press an app and drop it here` (`dock_empty`).
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w914dp-h411dp-land-420dpi")
class DockEmptyHintTest {
    @get:Rule val rule = createComposeRule()

    private val rail = "Dock: drop apps here"
    private val bottom = "Dock: long-press an app and drop it here"

    private fun layoutOf(text: String): TextLayoutResult {
        var out: TextLayoutResult? = null
        val results = mutableListOf<TextLayoutResult>()
        rule.onNodeWithText(text).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
        out = results.single()
        return out
    }

    @Test fun theRailShowsTheShortHintCentredAndHyphenatedAndNeverBreaksMidWord() {
        rule.setContent {
            val apps = InstalledApps(ApplicationProvider.getApplicationContext())
            val drag = DragController({ error("unused") }) {}
            drag.dockVertical = true
            Box(Modifier.size(914.dp, 411.dp)) {
                DockRail(emptyList(), apps, drag, {}, {}, { _, _ -> emptyList() }) { Text("Apps") }
            }
        }
        rule.waitForIdle()
        rule.onNodeWithText(rail).assertIsDisplayed()
        rule.onNodeWithText(bottom).assertDoesNotExist()
        val style = layoutOf(rail).layoutInput.style
        assertEquals(TextAlign.Center, style.textAlign)
        assertEquals(Hyphens.Auto, style.hyphens)
        // 80 dp rail, 4 dp on each side of the rail and of the text: at most 64 dp of text.
        val w = rule.onNodeWithText(rail).getBoundsInRoot().let { (it.right - it.left).value }
        assertTrue("text width $w dp is at most 64 dp", w <= 64.5f)
        // Every line ends at a space or at the end of the text: no word is cut in the middle.
        val layout = layoutOf(rail)
        for (i in 0 until layout.lineCount - 1) {
            val end = layout.getLineEnd(i)
            assertTrue("line $i breaks at a space, not inside a word: '${rail.substring(0, end)}'", rail[end - 1] == ' ' || rail[end] == ' ')
        }
    }

    @Test fun theBottomDockKeepsItsLongHint() {
        rule.setContent {
            val apps = InstalledApps(ApplicationProvider.getApplicationContext())
            val drag = DragController({ error("unused") }) {}
            Box(Modifier.fillMaxSize()) { BottomDock(emptyList(), apps, drag, {}, {}, { _, _ -> emptyList() }) }
        }
        rule.waitForIdle()
        rule.onNodeWithText(bottom).assertIsDisplayed()
        rule.onNodeWithText(rail).assertDoesNotExist()
    }
}

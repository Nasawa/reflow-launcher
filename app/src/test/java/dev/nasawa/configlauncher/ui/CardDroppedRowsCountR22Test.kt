package dev.nasawa.configlauncher.ui

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.card.CardFixtures
import dev.nasawa.configlauncher.card.CardSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Recheck 22 slice 7: the dropped-rows note counts leaf rows and items, and a new composition does not report 0 before layout. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w320dp-h711dp-xhdpi")
class CardDroppedRowsCountR22Test {
    @get:Rule val rule = createComposeRule()
    private val reports = mutableListOf<Pair<String, Int>>()

    private fun rows(from: Int, n: Int, priority: Int) = (from until from + n).joinToString(",") {
        """{"type":"text","text":"Row $it","priority":$priority}"""
    }

    private fun nestedWhole(inner: Int) = CardFixtures.spec(
        """{"id":"w-nest","type":"card","requires":6,"page":"home","x":0,"y":0,"w":2,"h":2,"title":"T",
           "capabilities":[{"kind":"ui.reload"}],
           "layouts":{"2x2":[{"type":"text","text":"Kept","priority":9},
             {"type":"column","priority":1,"children":[${rows(1, inner, 5)}]}]}}""")

    private fun nested(inner: Int) = CardFixtures.spec(
        """{"id":"w-nest","type":"card","requires":6,"page":"home","x":0,"y":0,"w":2,"h":2,"title":"T",
           "capabilities":[{"kind":"ui.reload"}],
           "layouts":{"2x2":[{"type":"column","priority":9,"children":[${rows(1, inner, 5)}]}]}}""")

    @Composable
    private fun CardUnderTest(spec: CardSpec.Spec, h: Float) {
        CompositionLocalProvider(LocalDroppedRowsReport provides { id, n -> reports += id to n }) {
            CardTile(CardView(spec, CardFixtures.env(null), false), 80f, Modifier.size(160.dp, h.dp))
        }
    }

    @Test fun aNestedColumnDroppedWholeCountsItsRows() {
        rule.setContent { CardUnderTest(nestedWhole(6), 40f) }
        rule.waitForIdle()
        assertEquals("a nested column of 6 dropped whole counts 6: " + reports, 6, reports.last().second)
    }

    @Test fun aPartlyShownNestedColumnCountsOnlyTheHiddenRows() {
        val h = mutableStateOf(40f)
        rule.setContent { CardUnderTest(nested(6), h.value) }
        h.value = 120f
        rule.waitForIdle()
        assertEquals("a partly shown nested column of 6 counts only the hidden rows: " + reports, 3, reports.last().second)
    }
    @Test fun recomposingTheCardAgainDoesNotReportZeroBeforeLayout() {
        val shown = mutableStateOf(true)
        rule.setContent { if (shown.value) CardUnderTest(nestedWhole(6), 40f) }
        rule.waitForIdle()
        assertEquals(6, reports.last().second)
        shown.value = false
        rule.waitForIdle()
        val before = reports.size
        shown.value = true
        rule.waitForIdle()
        val seq = reports.drop(before).map { it.second }
        assertTrue("coming back never reports 0 or less than 6: " + seq + " all " + reports, seq.isNotEmpty() && seq.all { it == 6 })
    }

    @Test fun aRealFitStillClearsTheNote() {
        val h = mutableStateOf(40f)
        rule.setContent { CardUnderTest(nestedWhole(6), h.value) }
        rule.waitForIdle()
        assertEquals(6, reports.last().second)
        h.value = 400f
        rule.waitForIdle()
        assertEquals("a fit reports 0: " + reports, 0, reports.last().second)
    }

    /** A nested column shown in part, then dropped whole by its parent: its earlier child drops must not be counted again. */
    @Test fun aNestedColumnDroppedWholeAfterBeingPartlyShownIsNotCountedTwice() {
        val h = mutableStateOf(120f)
        val outer = mutableStateOf(false)
        rule.setContent { CardUnderTest(if (outer.value) nestedWhole(6) else nested(6), h.value) }
        rule.waitForIdle()
        assertEquals("partly shown: " + reports, 3, reports.last().second)
        outer.value = true
        h.value = 40f
        rule.waitForIdle()
        assertEquals("dropped whole after a partial drop still counts 6: " + reports, 6, reports.last().second)
    }
}

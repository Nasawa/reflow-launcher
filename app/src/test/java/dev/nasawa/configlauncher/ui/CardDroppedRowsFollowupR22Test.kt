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

/** Recheck 22 slice 7 follow-up: bound lists count their rows, empty containers count 0, and 3-deep nesting counts leaves. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w320dp-h711dp-xhdpi")
class CardDroppedRowsFollowupR22Test {
    @get:Rule val rule = createComposeRule()
    private val reports = mutableListOf<Pair<String, Int>>()

    private val five = """{"queue":["A","B","C","D","E"]}"""

    private fun listWhole() = CardFixtures.spec(
        """{"id":"w-list","type":"card","requires":6,"page":"home","x":0,"y":0,"w":2,"h":2,"title":"T",
           "capabilities":[{"kind":"ui.reload"}],
           "layouts":{"2x2":[{"type":"text","text":"Kept","priority":9},
             {"type":"list","items":"{data:queue}","priority":1}]}}""")

    private fun listOnly() = CardFixtures.spec(
        """{"id":"w-list","type":"card","requires":6,"page":"home","x":0,"y":0,"w":2,"h":2,"title":"T",
           "capabilities":[{"kind":"ui.reload"}],
           "layouts":{"2x2":[{"type":"list","items":"{data:queue}","priority":9}]}}""")

    @Composable
    private fun CardUnderTest(spec: CardSpec.Spec, h: Float, data: String? = five) {
        CompositionLocalProvider(LocalDroppedRowsReport provides { id, n -> reports += id to n }) {
            CardTile(CardView(spec, CardFixtures.env(data), false), 80f, Modifier.size(160.dp, h.dp))
        }
    }

    @Test fun aDroppedFiveRowListAddsFive() {
        val h = mutableStateOf(40f)
        rule.setContent { CardUnderTest(listWhole(), h.value) }
        rule.waitForIdle()
        assertEquals("a dropped 5-row list adds 5: " + reports, 5, reports.last().second)
    }

    @Test fun aPartlyShownListCountsOnlyTheHiddenRows() {
        val h = mutableStateOf(40f)
        rule.setContent { CardUnderTest(listOnly(), h.value) }
        h.value = 120f
        rule.waitForIdle()
        assertEquals("a partly shown 5-row list counts only the hidden rows: " + reports, 3, reports.last().second)
        h.value = 40f
        rule.waitForIdle()
        h.value = 260f
        rule.waitForIdle()
        assertEquals("a list that fits reports 0: " + reports, 0, reports.last().second)
    }

    private fun rows(n: Int) = (1..n).joinToString(",") { """{"type":"text","text":"Row $it","priority":5}""" }

    private fun deep() = CardFixtures.spec(
        """{"id":"w-deep","type":"card","requires":6,"page":"home","x":0,"y":0,"w":2,"h":2,"title":"T",
           "capabilities":[{"kind":"ui.reload"}],
           "layouts":{"2x2":[{"type":"text","text":"Kept","priority":9},
             {"type":"column","priority":1,"children":[
               {"type":"column","children":[
                 {"type":"column","children":[${rows(4)}]}]}]}]}}""")

    private fun emptyContainer() = CardFixtures.spec(
        """{"id":"w-empty","type":"card","requires":6,"page":"home","x":0,"y":0,"w":2,"h":2,"title":"T",
           "capabilities":[{"kind":"ui.reload"}],
           "layouts":{"2x2":[{"type":"text","text":"Kept","priority":9},
             {"type":"column","priority":1,"children":[]}]}}""")

    @Test fun aThreeDeepNestedContainerDroppedWholeCountsItsLeaves() {
        rule.setContent { CardUnderTest(deep(), 40f, null) }
        rule.waitForIdle()
        assertEquals("3-deep nesting dropped whole counts its 4 leaves: " + reports, 4, reports.last().second)
    }

    @Test fun aDroppedEmptyContainerDoesNotTriggerTheNote() {
        rule.setContent { CardUnderTest(emptyContainer(), 40f, null) }
        rule.waitForIdle()
        println("EMPTY " + reports)
        assertTrue("an empty container does not count as a dropped row: " + reports, reports.all { it.second == 0 })
    }

    @Test fun aSpecChangeOnAPlacedCardDoesNotReportZeroBeforeTheNewLayout() {
        val spec = mutableStateOf(deep())
        rule.setContent { CardUnderTest(spec.value, 40f, null) }
        rule.waitForIdle()
        assertEquals(4, reports.last().second)
        val before = reports.size
        spec.value = deep().copy(title = "Changed")
        rule.waitForIdle()
        val seq = reports.drop(before).map { it.second }
        println("SPEC " + seq + " ALL " + reports)
        assertTrue("a spec change never reports 0 before the new layout: " + seq, seq.none { it == 0 })
    }
}

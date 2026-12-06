package dev.nasawa.configlauncher.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.config.ConfigCodec
import dev.nasawa.configlauncher.config.ParseResult
import dev.nasawa.configlauncher.consent.ConsentStore
import dev.nasawa.configlauncher.consent.ConsentUi
import dev.nasawa.configlauncher.model.LauncherConfig
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * #446: in an RTL layout the English fallback of a sentence that ends in a period or a bracket drew reordered
 * (`.widget needs your OK 1`). Each such review string is isolated as one LTR run (LRI … PDI), the same approach as
 * `wrapEnglishFallback` for `+N more`; an LTR layout is left alone. Exact text, so a call site that dropped the
 * isolate fails.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "ar-ldrtl-w320dp-h711dp-xhdpi")
class ReviewBidiTest {
    @get:Rule val rule = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()

    private fun lri(s: String) = "\u2066$s\u2069"
    private fun cfg(s: String): LauncherConfig = (ConfigCodec.decode(s) as? ParseResult.Ok)?.config ?: error("invalid")

    private val empty = cfg("""{"schemaVersion":1,"grid":{"columns":4,"rows":4},"pages":[{"id":"home","items":[]}]}""")
    private val oneCard = cfg("""{"schemaVersion":1,"grid":{"columns":4,"rows":6},"pages":[{"id":"home","items":[]}],"elements":[
      {"id":"w-1","type":"card","requires":4,"page":"home","x":0,"y":0,"w":2,"h":2,"title":"One","source":"status.example.com","capabilities":[{"kind":"data.file"},{"kind":"ui.openUrl"}],"layouts":{"2x2":[{"type":"text","text":"a"}]}}]}""")

    @Test fun theBannerSentenceIsOneLtrRunInRtl() {
        rule.setContent { MaterialTheme { B9Banner(1, {}, {}) } }
        rule.onNodeWithText(lri("1 widget needs your OK.")).assertExists()
    }

    @Test fun thePluralFormIsIsolatedToo() {
        rule.setContent { MaterialTheme { B9Banner(3, {}, {}) } }
        rule.onNodeWithText(lri("3 widgets need your OK.")).assertExists()
    }

    @Test fun theReviewListHeadingsAndEmptyLineAreIsolated() {
        val s = ConsentStore(tmp.newFolder()); s.settle(oneCard)
        val review = ConsentUi.review(oneCard, s.report(oneCard), s.entries())
        assertEquals(1, review.needs.size)
        rule.setContent { MaterialTheme { ReviewScreen(review, {}, {}, {}) } }
        rule.onNodeWithText(lri("Needs your OK (1)")).assertExists()
    }

    @Test fun theEmptyReviewListLineIsIsolated() {
        val s = ConsentStore(tmp.newFolder()); s.settle(empty)
        val review = ConsentUi.review(empty, s.report(empty), s.entries())
        rule.setContent { MaterialTheme { ReviewScreen(review, {}, {}, {}) } }
        rule.onNodeWithText(lri("No dashboard widgets yet.")).assertExists()
    }

    /** The count chip and the menu line have no first or last neutral character, so they are left as they were. */
    @Test fun theMenuLineAndChipAreNotWrapped() {
        rule.setContent { MaterialTheme { HomeMenuSheet(2, 12, {}, {}) } }
        rule.onNodeWithText("Review cards · 12").assertExists()
    }

    @Test @Config(sdk = [35], qualifiers = "en-ldltr-w320dp-h711dp-xhdpi")
    fun anLtrLayoutIsLeftAlone() {
        rule.setContent { MaterialTheme { B9Banner(1, {}, {}) } }
        rule.onNodeWithText("1 widget needs your OK.").assertExists()
        rule.onAllNodesWithText(lri("1 widget needs your OK.")).assertCountEquals(0)
    }
}

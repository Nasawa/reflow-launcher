package dev.nasawa.configlauncher.ui

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import dev.nasawa.configlauncher.R
import dev.nasawa.configlauncher.store.MergeCopy
import dev.nasawa.configlauncher.store.MergeNotice
import dev.nasawa.configlauncher.store.Issue
import dev.nasawa.configlauncher.store.Msg
import org.junit.Assert.assertTrue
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

    private val ctx: Context get() = ApplicationProvider.getApplicationContext()

    // ---- #456 ----

    /** 2026-12-06 14:05 in the test's zone, and "now" the same day: the line shows a time, from a clock the test sets. */
    private val at = java.util.Calendar.getInstance().apply { clear(); set(2026, java.util.Calendar.DECEMBER, 6, 14, 5) }.timeInMillis
    private val now = at + 3_600_000L

    private fun textMatching(re: Regex) = SemanticsMatcher("text matches $re") { n ->
        n.config.getOrNull(SemanticsProperties.Text)?.any { re.matches(it.text) } == true
    }

    @Test fun theReviewSourceLineIsOneLtrRunWithLatinDigits() {
        rule.setContent { MaterialTheme { Text(sourceLine(R.string.review_source_file, at, null, now)) } }
        // `in launcher.json · 2:05 PM` (any spacing before AM/PM): isolated, and no Arabic-Indic digit anywhere.
        rule.onNode(textMatching(Regex("\u2066in launcher\\.json · 2:05.*\u2069"))).assertExists()
        rule.onNode(textMatching(Regex(".*[\u0660-\u0669\u06F0-\u06F9].*"))).assertDoesNotExist()
    }

    /** The repro: the device's Arabic locale writes the time in Arabic-Indic digits, which is what the line used to show. */
    @Test fun anArabicLocaleWouldDrawTheTimeInNativeDigits() {
        assertTrue(consentTime(at, java.util.Locale.forLanguageTag("ar"), now).any { it in '\u0660'..'\u0669' })
        assertTrue(consentTime(at, java.util.Locale.US, now).none { it in '\u0660'..'\u0669' })
    }

    @Test fun theSourceLineWithAnAuthorIsOneRunToo() {
        rule.setContent { MaterialTheme { Text(sourceLine(R.string.review_source_file, at, "Alex", now)) } }
        rule.onNode(textMatching(Regex("\u2066in launcher\\.json · 2:05.* · says \"Alex\"\u2069"))).assertExists()
    }

    @Test @Config(sdk = [35], qualifiers = "en-ldltr-w320dp-h711dp-xhdpi")
    fun anLtrSourceLineIsLeftAlone() {
        rule.setContent { MaterialTheme { Text(sourceLine(R.string.review_source_file, at, null, now)) } }
        rule.onNode(textMatching(Regex("in launcher\\.json · 2:05.*"))).assertExists()
        rule.onNode(textMatching(Regex("\u2066.*"))).assertDoesNotExist()
    }

    @Test fun theTooLargeBannerSentenceIsOneLtrRunInRtl() {
        val m = Msg(R.string.b5_too_large, 5)
        assertEquals(lri("Couldn't save your change: launcher.json would be over 5 MB."), m.resolveBidi(ctx, rtl = true))
        assertEquals("Couldn't save your change: launcher.json would be over 5 MB.", m.resolveBidi(ctx, rtl = false))
    }

    @Test fun theMergeSnackbarSentenceIsOneLtrRunInRtl() {
        val copy = MergeCopy(ctx)
        val n = MergeNotice(kept = 0, skipped = 2, undo = false)
        assertTrue("a sentence that ends in a period", copy.text(n).endsWith("."))
        assertEquals(lri(copy.text(n)), copy.displayText(n, rtl = true))
        assertEquals(copy.text(n), copy.displayText(n, rtl = false))
    }

    @Test fun theTurnOffSnackbarSentenceIsOneLtrRunInRtl() {
        val doc = """{"schemaVersion":1,"grid":{"columns":4,"rows":6},"pages":[{"id":"home","items":[]}],"elements":[
            {"id":"w-1","type":"card","requires":4,"page":"home","x":0,"y":0,"w":2,"h":2,"title":"Weather",
             "capabilities":[{"kind":"data.file"}],"layouts":{"2x2":[{"type":"text","text":"hi"}]}}]}"""
        val c = cfg(doc)
        val s = ConsentStore(tmp.newFolder()); s.settle(c); s.allow("w-1", s.report(c).single().lines, c)
        val d = ConsentUi.detail(c, s.report(c).single(), s.entry("w-1"))!!
        var said: String? = null
        rule.setContent { MaterialTheme { DetailScreen(d, { it }, onTurnOff = { null }, onAllow = {}, onForget = {}, onRemoveSite = { null },
            onDismiss = {}, snack = null, onSnack = { said = it.text }, onUndo = {}) } }
        rule.onNodeWithText(ctx.getString(R.string.detail_turn_off)).performClick()
        rule.runOnIdle { assertEquals(lri(ctx.getString(R.string.turned_off_snack, "Weather")), said) }
    }

    /**
     * #456 follow-up (Grace's #462 nit 4): remaining sentence-final English fallbacks, isolated the same way.
     * The copy is unchanged; only an LRI…PDI wrap is added in an RTL layout.
     */

    @Test fun theSiteRemovedSnackbarIsOneLtrRunInRtl() {
        val doc = """{"schemaVersion":1,"grid":{"columns":4,"rows":6},"pages":[{"id":"home","items":[]}],"elements":[
            {"id":"w-1","type":"card","requires":4,"page":"home","x":0,"y":0,"w":2,"h":2,"title":"Weather",
             "capabilities":[{"kind":"data.file"},{"kind":"ui.openUrl"}],"layouts":{"2x2":[{"type":"text","text":"hi"}]}}]}"""
        val c = cfg(doc)
        val s = ConsentStore(tmp.newFolder()); s.settle(c); s.allow("w-1", s.report(c).single().lines, c)
        s.alwaysAllow("w-1", "https://news.example.org")
        val d = ConsentUi.detail(c, s.report(c).single(), s.entry("w-1"))!!
        var said: String? = null
        rule.setContent { MaterialTheme { DetailScreen(d, { it }, onTurnOff = { null }, onAllow = {}, onForget = {}, onRemoveSite = { null },
            onDismiss = {}, snack = null, onSnack = { said = it.text }, onUndo = {}) } }
        val host = ConsentUi.host("https://news.example.org")
        rule.onNodeWithContentDescription(ctx.getString(R.string.detail_site_remove_a11y, host)).performClick()
        rule.runOnIdle { assertEquals(lri(ctx.getString(R.string.site_removed_snack, host)), said) }
    }

    @Test fun theRemainingSentenceFinalEnglishFallbacksAreIsolatedInRtl() {
        val cases = listOf(
            R.string.removed_element to arrayOf<Any>("Clock"),
            R.string.removed_folder to arrayOf<Any>("Apps"),
            R.string.undo_element_moved to arrayOf<Any>("Clock", "Home"),
            R.string.undo_element_no_room to arrayOf<Any>("Clock"),
            R.string.undo_element_back to arrayOf<Any>("Clock"),
            R.string.undo_element_waiting to arrayOf<Any>("Clock"),
            R.string.site_removed_snack to arrayOf<Any>("example.com"),
            R.string.secret_forget_snack to arrayOf(),
            R.string.reload_hour_cap to arrayOf(),
            R.string.app_hidden to arrayOf<Any>("Clock"),
            R.string.b1_cant_read to arrayOf(),
            R.string.b3_access_lost to arrayOf(),
            R.string.b4_missing to arrayOf(),
            R.string.b7_too_new to arrayOf(),
        )
        for ((id, args) in cases) {
            val plain = if (args.isEmpty()) ctx.getString(id) else ctx.getString(id, *args)
            assertTrue("${ctx.resources.getResourceEntryName(id)} ends in a period", plain.endsWith("."))
            assertEquals(ctx.resources.getResourceEntryName(id), lri(plain), ResourceLocale.stringBidi(ctx, id, true, *args))
            assertEquals(ctx.resources.getResourceEntryName(id), plain, ResourceLocale.stringBidi(ctx, id, false, *args))
        }
    }

    @Test fun theProblemBannerTitlesAreIsolatedInRtl() {
        val cases = listOf(
            Issue.Missing to R.string.b4_missing,
            Issue.AccessLost("gone") to R.string.b3_access_lost,
            Issue.TooNew("needs 2") to R.string.b7_too_new,
            Issue.ReadFailed("gone") to R.string.b1_cant_read,
        )
        rule.setContent {
            MaterialTheme {
                Column {
                    for ((issue, _) in cases) {
                        IssueBanner(issue, reconnectable = false, locate = { l -> l.map { null } },
                            onReconnect = {}, onCreate = {}, onUseAppStorage = {}, onRetry = {})
                    }
                }
            }
        }
        for ((_, id) in cases) rule.onNodeWithText(lri(ctx.getString(id))).assertExists()
    }
}

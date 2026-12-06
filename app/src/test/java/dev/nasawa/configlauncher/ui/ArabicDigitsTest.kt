package dev.nasawa.configlauncher.ui

import android.appwidget.AppWidgetProviderInfo
import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.config.ConfigCodec
import dev.nasawa.configlauncher.config.ParseResult
import dev.nasawa.configlauncher.consent.ConsentStore
import dev.nasawa.configlauncher.consent.ConsentUi
import dev.nasawa.configlauncher.hosted.WidgetRuntime
import dev.nasawa.configlauncher.model.AppItem
import dev.nasawa.configlauncher.model.FolderItem
import dev.nasawa.configlauncher.model.Grid
import dev.nasawa.configlauncher.model.LauncherConfig
import dev.nasawa.configlauncher.model.RecipeEdits
import dev.nasawa.configlauncher.model.ResolvedItem
import dev.nasawa.configlauncher.model.ResolvedPage
import dev.nasawa.configlauncher.model.TitleBarModel
import dev.nasawa.configlauncher.store.ConfigEngine
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.ZoneOffset
import java.time.ZonedDateTime

/**
 * #438 and Grace's #437 nits: with an Arabic device locale and no `values-ar`, every count and number in these
 * screens is spoken and drawn in Latin digits (the resolved English resource, #431), at each call site.
 * Each assertion names the exact Latin text, so a call site that went back to `stringResource` / `getString`
 * (device digits, `١٢`) fails it. Robolectric; the title bar reads a fixed clock, never the real one.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "ar-ldrtl-w320dp-h711dp-xhdpi")
class ArabicDigitsTest {
    @get:Rule val rule = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()
    private val ctx: Context get() = ApplicationProvider.getApplicationContext()

    private fun cfg(s: String): LauncherConfig = (ConfigCodec.decode(s) as? ParseResult.Ok)?.config ?: error("invalid")

    private val twoPages = cfg("""{"schemaVersion":1,"grid":{"columns":4,"rows":4},"pages":[{"id":"home","items":[]},{"id":"two","items":[]}],"elements":[{"id":"w-a","type":"appWidget","requires":5,"page":"home","x":0,"y":0,"w":2,"h":1,"content":{"provider":{"package":"com.example","class":".W"}}}]}""")

    @Test fun elementMoveDialogStepsInLatinDigits() {
        rule.setContent { MaterialTheme { ElementMoveDialog("Clock", twoPages, "w-a", onMove = { _, _, _ -> }, onDismiss = {}) } }
        rule.onNodeWithText("Page 1 of 2").assertExists()      // move_to_page (ElementActions)
        rule.onNodeWithText("Row 1").assertExists()            // move_to_row
        rule.onNodeWithText("Column 1").assertExists()         // move_to_column
        rule.onNodeWithContentDescription("Increase: Column 1").performClick()
        rule.onNodeWithText("Column 2").assertExists()
    }

    @Test fun elementMoveDialogNoRoomLabelKeepsLatinDigits() {
        val c = cfg("""{"schemaVersion":1,"grid":{"columns":4,"rows":4},"pages":[{"id":"home","items":[]},{"id":"two","items":[{"id":"x","type":"app","package":"p.x","x":1,"y":1}]}],"elements":[{"id":"w-a","type":"appWidget","requires":5,"page":"home","x":0,"y":0,"w":3,"h":3,"content":{"provider":{"package":"com.example","class":".W"}}}]}""")
        rule.setContent { MaterialTheme { ElementMoveDialog("Clock", c, "w-a", onMove = { _, _, _ -> }, onDismiss = {}) } }
        rule.onNodeWithContentDescription("Increase: Page 1 of 2").performClick()
        rule.onNodeWithText("Page 2 of 2, No room").assertExists()
    }

    @Test fun tileMoveDialogStepsInLatinDigits() {
        val r = ResolvedItem(AppItem("a", "p.a", x = 0, y = 0), null)
        rule.setContent { MaterialTheme { MoveToDialog(r, listOf("home", "two"), Grid(4, 4), onMove = { _, _, _ -> }, onDismiss = {}) } }
        rule.onNodeWithText("Page 1 of 2").assertExists()      // move_to_page (TileActions)
        rule.onNodeWithText("Row 1").assertExists()
        rule.onNodeWithText("Column 1").assertExists()
        rule.onNodeWithContentDescription("Increase: Row 1").performClick()
        rule.onNodeWithText("Row 2").assertExists()
    }

    @Test fun resizeDialogSaysSizesAndRangeInLatinDigits() {
        rule.setContent { MaterialTheme { ElementResizeDialog("Clock", twoPages, "w-a", ElementInfo.Limits(2, 4, 1, 2), onDone = { _, _ -> }, onDismiss = {}) } }
        rule.onNodeWithText("Width, 2 of 4").assertExists()
        rule.onNodeWithText("Height, 1 of 2").assertExists()
        // The range line sits in the dialog text when it is shown; the steppers above are the resize_width/resize_height sites.
        rule.onNodeWithText("Smallest 2 × 1, largest 4 × 2", substring = true).assertExists()
    }

    @Test fun widgetPickerSizeChipIsLatin() {
        val pick = WidgetRuntime.Pick("com.example.w", ".W", "Weather", "Example", 3, 2, AppWidgetProviderInfo(), sized = true)
        rule.setContent { MaterialTheme { WidgetPicker(listOf(pick), {}, {}, {}, recipes = listOf(RecipeEdits.Recipe.AtAGlance), onPickRecipe = {}) } }
        rule.waitForIdle()
        rule.onNodeWithText("4 × 1").assertExists()   // recipe row
        rule.onNodeWithText("3 × 2").assertExists()   // pick row (widget_size_chip)
    }

    @Test fun reviewListSectionsAndWhereAreLatin() {
        val doc = """{"schemaVersion":1,"grid":{"columns":4,"rows":6},"pages":[{"id":"home","items":[]},{"id":"two","items":[]}],"elements":[
          {"id":"w-1","type":"card","requires":4,"page":"home","x":0,"y":0,"w":2,"h":2,"title":"One","source":"status.example.com","capabilities":[{"kind":"data.file"},{"kind":"ui.openUrl"}],"layouts":{"2x2":[{"type":"text","text":"a"}]}},
          {"id":"w-2","type":"card","requires":4,"page":"home","x":0,"y":2,"w":2,"h":2,"title":"Two","capabilities":[{"kind":"data.file"}],"layouts":{"2x2":[{"type":"text","text":"b"}]}},
          {"id":"w-3","type":"card","requires":4,"page":"two","x":0,"y":0,"w":4,"h":2,"title":"Three","capabilities":[{"kind":"data.file"}],"layouts":{"2x2":[{"type":"text","text":"c"}]}}]}"""
        val c = cfg(doc)
        val s = ConsentStore(tmp.newFolder())
        s.settle(c); s.turnOff("w-3")
        val review = ConsentUi.review(c, s.report(c), s.entries())
        assertTrue("needs, allowed and off each have a row: ${review.needs.size}/${review.allowed.size}/${review.off.size}",
            review.needs.size == 1 && review.allowed.size == 1 && review.off.size == 1)
        rule.setContent { MaterialTheme { ReviewScreen(review, {}, {}, {}) } }
        rule.onNodeWithText("\u2066Needs your OK (1)\u2069").assertExists()     // review_section_needs
        rule.onNodeWithText("\u2066Allowed (1)\u2069").assertExists()           // review_section_allowed
        rule.onNodeWithText("\u2066Turned off (1)\u2069").assertExists()        // review_section_off
        rule.onAllNodesWithText("Page 1 · 2 × 2", substring = true).assertCountEquals(2)   // review_row_where (ConsentReview)
        rule.onAllNodesWithText("Page 2 · 4 × 2", substring = true).assertCountEquals(1)
    }

    @Test fun reviewChipAndMenuCountsAreLatin() {
        rule.setContent { MaterialTheme { Column {
            ReviewCountChip(12, {})
            HomeMenuSheet(2, 12, {}, {})
        } } }
        rule.onNodeWithContentDescription("Widget permissions, 12 need your OK").assertExists()   // chip_review_a11y
        rule.onNodeWithText("Review cards · 12").assertExists()                                    // menu_widgets_review
    }

    @Test fun capabilityListMoreIsLatin() {
        val origins = (1..6).map { "https://h$it.example.com" }
        rule.setContent { MaterialTheme { Text(netText(origins, expanded = false)) } }
        rule.onNodeWithText("and 3 more", substring = true).assertExists()                          // cap_list_more
    }

    @Test fun folderSheetAndWarningsAndMoveDialogCountsAreLatin() {
        val kids = (1..12).map { AppItem("k$it", "p.k$it") }
        val folder = ResolvedItem(FolderItem("f", "Stuff", kids, 0, 0), null)
        rule.setContent { MaterialTheme { Column {
            ItemSheet(folder, onAction = {}, onDismiss = {})
            WarningsDialog((1..12).map { "w$it" }, onCopy = {}, onDismiss = {})
            MoveDialog(ConfigEngine.Inspection.Valid(12, 13), onChoose = {}, onDismiss = {})
        } } }
        rule.onNodeWithText("Folder, 12 apps").assertExists()                                       // sheet_folder_apps
        rule.onNodeWithText("12 warnings").assertExists()                                           // warnings_header
        rule.onNodeWithText("It has 12 pages and 13 items.", substring = true).assertExists()       // move_pages, move_items
    }

    @Test fun untitledPageNameInTheTitleBarIsLatin() {
        val c = cfg("""{"schemaVersion":1,"grid":{"columns":4,"rows":5},"pages":[{"id":"home","items":[]}],"elements":[
          {"id":"t-main","type":"titleBar","anchor":"top","content":{"slots":{"center":"{page}"}}}]}""")
        val bar = TitleBarModel.forPage(c, "home")!!
        val pages = listOf(ResolvedPage("home", null, emptyList()), ResolvedPage("two", null, emptyList()))
        val now = ZonedDateTime.of(2026, 5, 4, 12, 0, 0, 0, ZoneOffset.UTC)
        rule.setContent { CompositionLocalProvider(LocalTitleBarNow provides now) { MaterialTheme { TitleBarRow(bar, pages, 0, enabled = true, labelBackdrop = false) {} } } }
        rule.waitForIdle()
        rule.onNode(hasText("Page 1", substring = true)).assertExists()                             // page_untitled (TitleBarRow)
    }
}

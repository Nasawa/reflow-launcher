package dev.nasawa.configlauncher.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.card.CardLinks
import dev.nasawa.configlauncher.consent.ConsentUi
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** #362 RW-2: the long-press sheet's title, caption and Reload, and the link confirm sheet (ux.md §17.9). */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w320dp-h711dp-xhdpi")
class CardSheetsTest {
    @get:Rule val rule = createComposeRule()

    private fun ask(url: String = "https://other.example.com/a/b", http: Boolean = false) =
        LinkAsk("w-1", "Example Co", CardLinks.Decision.Confirm(url, "other.example.com", "https://other.example.com", if (http) "http://other.example.com" else "other.example.com", http))

    // ---- long-press sheet

    @Test fun sheetShowsTitleAndAsOfCaptionAndReload() {
        val acted = mutableListOf<ConsentUi.SheetAction>()
        rule.setContent { MaterialTheme { WidgetItemSheet("Agent usage", live = true, caption = "as of 08:38", reload = true, onAction = { acted += it }, onDismiss = {}) } }
        rule.onNodeWithText("Agent usage").assertExists()
        rule.onNodeWithText("as of 08:38").assertExists()
        rule.onNodeWithText("Reload data").performClick()
        assertEquals(listOf(ConsentUi.SheetAction.RELOAD), acted)
    }

    @Test fun noReloadRowWithoutTheCapabilityAndNoCaptionWithoutUpdatedAt() {
        rule.setContent { MaterialTheme { WidgetItemSheet("Agent usage", live = true, onAction = {}, onDismiss = {}) } }
        rule.onNodeWithText("Reload data").assertDoesNotExist()
        rule.onNodeWithText("as of 08:38").assertDoesNotExist()
        rule.onNodeWithText("Permissions").assertExists()
    }

    @Test fun sheetActionOrderPutsReloadBetweenPermissionsAndEditLayout() {
        assertEquals(listOf(ConsentUi.SheetAction.PERMISSIONS, ConsentUi.SheetAction.RELOAD, ConsentUi.SheetAction.EDIT_LAYOUT, ConsentUi.SheetAction.REMOVE),
            ConsentUi.sheetActions(live = true, reload = true))
        assertEquals(listOf(ConsentUi.SheetAction.PERMISSIONS, ConsentUi.SheetAction.EDIT_LAYOUT, ConsentUi.SheetAction.REMOVE), ConsentUi.sheetActions(live = true))
        assertFalse("a card still waiting for OK has nothing to reload", ConsentUi.SheetAction.RELOAD in ConsentUi.sheetActions(live = false, reload = true))
    }

    /** #460: `Resize` right after the first action; `Move to…` only for the keyboard / TalkBack sheet, just before `Remove from home`. */
    @Test fun sheetActionOrderGainsResizeAfterTheFirstActionAndMoveBeforeRemove() {
        val a = ConsentUi.SheetAction.values().associateBy { it.name }
        fun l(vararg n: String) = n.map { a.getValue(it) }
        assertEquals(l("PERMISSIONS", "RESIZE", "RELOAD", "EDIT_LAYOUT", "REMOVE"), ConsentUi.sheetActions(live = true, reload = true, resize = true))
        assertEquals(l("PERMISSIONS", "RESIZE", "RELOAD", "EDIT_LAYOUT", "MOVE_TO", "REMOVE"), ConsentUi.sheetActions(live = true, reload = true, resize = true, move = true))
        assertEquals(l("REVIEW", "RESIZE", "EDIT_LAYOUT", "REMOVE"), ConsentUi.sheetActions(live = false, resize = true))
        assertEquals(l("REVIEW", "RESIZE", "EDIT_LAYOUT", "MOVE_TO", "REMOVE"), ConsentUi.sheetActions(live = false, resize = true, move = true))
    }

    // ---- link confirm sheet

    @Test fun confirmSheetNamesTheHostTheCardAndTheAddressAndCancelHasFocus() {
        rule.setContent { MaterialTheme { LinkConfirmSheet(ask(), onOpen = {}, onCancel = {}) } }
        rule.mainClock.advanceTimeBy(300); rule.waitForIdle()
        rule.onNodeWithText("Open other.example.com?").assertExists()
        rule.onNodeWithText("From \"Example Co\"").assertExists()
        rule.onNodeWithContentDescription("Address: https://other.example.com/a/b").assertExists()
        rule.onNodeWithText("Cancel").assertIsFocused()
        rule.onNodeWithText("Always allow other.example.com").assertExists()
    }

    @Test fun alwaysAllowStartsUntickedAndOpenReportsIt() {
        var opened: Boolean? = null
        rule.setContent { MaterialTheme { LinkConfirmSheet(ask(), onOpen = { opened = it }, onCancel = {}) } }
        rule.onNodeWithText("Always allow other.example.com").assertIsOff()
        rule.onNodeWithText("Open").performClick()
        assertEquals("unticked by default", false, opened)
    }

    @Test fun tickingAlwaysAllowIsReportedOnOpen() {
        var opened: Boolean? = null
        rule.setContent { MaterialTheme { LinkConfirmSheet(ask(), onOpen = { opened = it }, onCancel = {}) } }
        rule.onNodeWithText("Always allow other.example.com").performClick()
        rule.onNodeWithText("Always allow other.example.com").assertIsOn()
        rule.onNodeWithText("Open").performClick()
        assertEquals(true, opened)
    }

    @Test fun cancelReportsCancelAndNeverOpens() {
        var cancelled = 0; var opened = 0
        rule.setContent { MaterialTheme { LinkConfirmSheet(ask(), onOpen = { opened++ }, onCancel = { cancelled++ }) } }
        rule.onNodeWithText("Cancel").performClick()
        assertEquals(1, cancelled); assertEquals(0, opened)
    }

    @Test fun httpsSheetHasNoNote() {
        // The https sheet has no note.
        rule.setContent { MaterialTheme { LinkConfirmSheet(ask(), onOpen = {}, onCancel = {}) } }
        rule.onNode(androidx.compose.ui.test.hasText("aren't private", substring = true)).assertDoesNotExist()
    }

    @Test fun httpSheetHasTheNoteAndAnHttpAlwaysLabel() {
        rule.setContent { MaterialTheme { LinkConfirmSheet(ask("http://other.example.com/x", http = true), onOpen = {}, onCancel = {}) } }
        rule.onNodeWithText("Always allow http://other.example.com").assertExists()
        rule.onNode(androidx.compose.ui.test.hasText("aren't private", substring = true)).assertExists()
    }
}

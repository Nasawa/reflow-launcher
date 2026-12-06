package dev.nasawa.configlauncher.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.config.ConfigCodec
import dev.nasawa.configlauncher.config.ParseResult
import dev.nasawa.configlauncher.model.ResolvedPage
import dev.nasawa.configlauncher.model.TitleBarModel
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * #459 / #461 nit: `pageFocus` is applied only to the first tappable `{page}` slot, not to every page button.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class TitleBarPageFocusTest {
    @get:Rule val rule = createComposeRule()

    private val bar = TitleBarModel.forPage((ConfigCodec.decode("""{"schemaVersion":1,"grid":{"columns":4,"rows":5},
        "pages":[{"id":"home","title":"Home","items":[]},{"id":"second","title":"Second","items":[]}],
        "elements":[{"id":"t-main","type":"titleBar","anchor":"top",
          "content":{"slots":{"start":"{page}","center":"{page}","end":"{page}"}},
          "style":{"size":"large","color":"light"}}]}""") as ParseResult.Ok).config, "home")!!
    private val pages = listOf(ResolvedPage("home", "Home", emptyList()), ResolvedPage("second", "Second", emptyList()))

    @Test fun onlyTheFirstTappablePageSlotGetsPageFocus() {
        rule.setContent {
            MaterialTheme {
                TitleBarRow(bar, pages, 0, enabled = true, labelBackdrop = false,
                    pageFocus = Modifier.testTag("page-focus-stop")) {}
            }
        }
        rule.onAllNodesWithTag("page-focus-stop").assertCountEquals(1)
    }
}

package dev.nasawa.configlauncher.ui

import android.view.KeyEvent
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.card.CardFixtures
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Grace's #437 nit (b): a card's own stop is a keyboard focus target and handles the activate key. Without
 * `focusable` the stop cannot take focus (Tab skips the card); without `onKeyEvent` a held Enter on it does nothing.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class CardStopKeysTest {
    @get:Rule val rule = createComposeRule()
    private var longs = 0

    private val stop = SemanticsMatcher("the card's focusable stop") {
        SemanticsActions.OnLongClick in it.config && SemanticsActions.CustomActions in it.config && SemanticsProperties.Focused in it.config
    }

    private fun show() {
        val el = CardFixtures.spec(
            """{"id":"w-x","type":"card","requires":6,"page":"home","x":0,"y":0,"w":4,"h":2,"title":"Q","header":false,
               "layouts":{"4x2":[{"type":"list","label":"Queue","items":"{data:queue}","maxItems":1}]}}""")
        rule.setContent {
            HomeThemed(false) {
                Box(Modifier.size(304.dp, 152.dp)) {
                    CardTile(CardView(el, CardFixtures.env("""{"queue":["alpha","beta"]}"""), false), 76f, Modifier.size(304.dp, 152.dp), onLongPress = { longs++ })
                }
            }
        }
        rule.waitForIdle()
    }

    @Test fun theCardStopIsFocusable() {
        show()
        val n = rule.onNode(stop, useUnmergedTree = true)
        assertEquals("a focus state, so Tab can land on the card", false, n.fetchSemanticsNode().config.getOrNull(SemanticsProperties.Focused))
        assertEquals(true, SemanticsActions.RequestFocus in n.fetchSemanticsNode().config)
        n.performSemanticsAction(SemanticsActions.RequestFocus)
        rule.waitForIdle()
        n.assertIsFocused()
    }

    @Test fun aHeldEnterOnTheCardStopOpensItsSheetOnce() {
        show()
        val n = rule.onNode(stop, useUnmergedTree = true)
        n.performSemanticsAction(SemanticsActions.RequestFocus)
        rule.waitForIdle()
        val view = n.fetchSemanticsNode().root as View
        fun send(action: Int, repeat: Int, t: Long) = view.dispatchKeyEvent(KeyEvent(0L, t, action, KeyEvent.KEYCODE_ENTER, repeat))
        send(KeyEvent.ACTION_DOWN, 0, 0L); send(KeyEvent.ACTION_DOWN, 1, 500L); send(KeyEvent.ACTION_DOWN, 2, 550L); send(KeyEvent.ACTION_UP, 0, 600L)
        rule.waitForIdle()
        assertEquals(1, longs)
    }

    /** #468: a card with a Reload data control: Menu on the focused control opens the card's sheet, the same as on the card's stop. */
    @Test fun theMenuKeyOnAReloadControlOpensTheCardsSheetOnce() {
        val el = CardFixtures.spec(
            """{"id":"w-x","type":"card","requires":6,"page":"home","x":0,"y":0,"w":4,"h":2,"title":"Q","header":false,
               "capabilities":[{"kind":"data.file"},{"kind":"ui.reload"}],
               "layouts":{"4x2":[{"type":"button","label":"Reload","icon":"refresh","tap":{"kind":"ui.reload"}}]}}""")
        rule.setContent {
            HomeThemed(false) {
                Box(Modifier.size(304.dp, 152.dp)) {
                    CardTile(CardView(el, CardFixtures.env("""{"queue":["alpha"]}"""), false), 76f, Modifier.size(304.dp, 152.dp), onLongPress = { longs++ })
                }
            }
        }
        rule.waitForIdle()
        val button = rule.onNode(SemanticsMatcher("the Reload data control") { n ->
            n.config.getOrNull(SemanticsProperties.Role) == androidx.compose.ui.semantics.Role.Button && SemanticsActions.RequestFocus in n.config
        }, useUnmergedTree = true)
        button.performSemanticsAction(SemanticsActions.RequestFocus)
        rule.waitForIdle()
        button.assertIsFocused()
        val view = button.fetchSemanticsNode().root as View
        fun send(action: Int, repeat: Int = 0) = view.dispatchKeyEvent(KeyEvent(0L, 0L, action, KeyEvent.KEYCODE_MENU, repeat))
        send(KeyEvent.ACTION_DOWN); send(KeyEvent.ACTION_DOWN, 1); send(KeyEvent.ACTION_UP)
        rule.waitForIdle()
        assertEquals("opens once, on the first down", 1, longs)
    }
}

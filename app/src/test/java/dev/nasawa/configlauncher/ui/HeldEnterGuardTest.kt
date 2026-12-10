package dev.nasawa.configlauncher.ui

import androidx.compose.ui.input.key.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.robolectric.annotation.Config

/** #190: what a long-press sheet does with the events of a hold that began before it opened. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class HeldEnterGuardTest {
    private fun key(action: Int, repeat: Int, code: Int = android.view.KeyEvent.KEYCODE_ENTER, flags: Int = 0) =
        KeyEvent(android.view.KeyEvent(0L, 0L, action, code, repeat, 0, 0, 0, flags))
    private val down = android.view.KeyEvent.ACTION_DOWN
    private val up = android.view.KeyEvent.ACTION_UP

    @Test fun repeatsAndTheKeyUpOfAnEarlierHoldAreConsumed() {
        val g = HeldEnterGuard()
        assertEquals(true, g.consume(key(down, 2)))
        assertEquals(true, g.consume(key(down, 3)))
        assertEquals(true, g.consume(key(up, 0)))
    }

    @Test fun aFreshPressInTheSheetPassesDownAndUpAndLaterRepeatsOfItToo() {
        val g = HeldEnterGuard()
        assertEquals(false, g.consume(key(down, 0)))
        assertEquals(false, g.consume(key(down, 1)))
        assertEquals(false, g.consume(key(up, 0)))
        assertEquals("the next stray up is consumed again", true, g.consume(key(up, 0)))
    }

    @Test fun eachConfirmKeyIsTrackedAlone() {
        val g = HeldEnterGuard()
        assertEquals(false, g.consume(key(down, 0, android.view.KeyEvent.KEYCODE_DPAD_CENTER)))
        assertEquals(true, g.consume(key(up, 0, android.view.KeyEvent.KEYCODE_ENTER)))
        assertEquals(false, g.consume(key(up, 0, android.view.KeyEvent.KEYCODE_DPAD_CENTER)))
        assertEquals(true, g.consume(key(down, 5, android.view.KeyEvent.KEYCODE_NUMPAD_ENTER)))
    }

    @Test fun aLongPressFlaggedDownThatStartedHereIsNotFresh() {
        val g = HeldEnterGuard()
        assertEquals(true, g.consume(key(down, 0, flags = android.view.KeyEvent.FLAG_LONG_PRESS)))
    }

    @Test fun otherKeysPassThrough() {
        val g = HeldEnterGuard()
        for (code in listOf(android.view.KeyEvent.KEYCODE_TAB, android.view.KeyEvent.KEYCODE_DPAD_DOWN, android.view.KeyEvent.KEYCODE_SPACE, android.view.KeyEvent.KEYCODE_MENU))
            for (a in listOf(down, up)) assertEquals("code $code action $a", false, g.consume(key(a, 2, code)))
    }
}

package dev.nasawa.configlauncher.ui

import androidx.compose.ui.focus.FocusRequester
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** #504 / #505 (recheck 12 rows 191, 192, 194): what a touch on the banner's close button holds, driven in the A51's event order. */
class HomeTabBannerFocus504Test {
    private val apps = FocusRequester()
    private val undo = FocusRequester()

    @Test fun anEarlierTouchThatEndedWithNothingFocusedLeavesNothingToGiveBack() {
        // Row 191: Apps focused, touch the empty grid (drops focus, finger lifts), then touch close.
        val t = HomeTab()
        t.noteFocus(apps, true)
        t.noteFocus(apps, false)   // the grid touch costs Apps its focus before its down is counted
        t.touchStarted(); t.touchEnded()
        t.bannerPressed()
        assertEquals(HomeTab.BannerFocus.NONE, t.bannerActed())
        assertNull(t.keptStop())
    }

    @Test fun aSecondFingerOnCloseWhileTheFirstIsHeldOnTheGridGivesNothingBack() {
        // Row 192: finger held on the grid, second finger taps close.
        val t = HomeTab()
        t.noteFocus(apps, true)
        t.noteFocus(apps, false)
        t.touchStarted()           // first finger still down
        t.bannerPressed()          // second finger on close, before its own down is counted
        assertEquals(HomeTab.BannerFocus.NONE, t.bannerActed())
    }

    @Test fun theCloseTouchItselfStillCountsAsHeld() {
        val t = HomeTab()
        t.noteFocus(apps, true)
        t.noteFocus(apps, false)   // this touch on close cost Apps its focus
        t.bannerPressed()
        assertEquals(HomeTab.BannerFocus.KEEP, t.bannerActed())
        assertSame(apps, t.keptStop())
    }

    @Test fun focusOnTheSnackbarUndoIsKept() {
        val t = HomeTab()
        t.noteFocus(undo, true)
        t.bannerPressed()
        assertEquals(HomeTab.BannerFocus.KEEP, t.bannerActed())
        assertSame(undo, t.keptStop())
        val u = HomeTab()
        u.noteFocus(undo, true); u.noteFocus(undo, false)
        u.bannerPressed()
        assertEquals(HomeTab.BannerFocus.KEEP, u.bannerActed())
        assertSame(undo, u.keptStop())
    }

    @Test fun theBannerLeavingDropsARememberedStop() {
        val t = HomeTab()
        t.noteFocus(apps, true); t.noteFocus(apps, false)
        t.bannerLeft()
        t.bannerPressed()
        assertEquals(HomeTab.BannerFocus.NONE, t.bannerActed())
    }
}

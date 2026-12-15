package dev.nasawa.configlauncher.ui

import androidx.compose.ui.focus.FocusRequester
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** #504 / #505 (recheck 12 rows 191, 192, 194): what a touch on the banner's close button holds, driven in the A51's event order. */
class HomeTabBannerFocus504Test {
    private val apps = FocusRequester()
    private val undo = FocusRequester()

    @Test fun anEarlierTouchThatEndedWithNothingFocusedLeavesNothingToGiveBack() {
        // Row 191, in the A51 order: Apps focused; the grid touch goes down and is counted; it drops the focus; it lifts.
        val t = HomeTab()
        t.noteFocus(apps, true)
        t.touchStarted()
        t.noteFocus(apps, false)
        t.touchEnded()
        t.bannerPressed()
        assertEquals(HomeTab.BannerFocus.NONE, t.bannerActed())
        assertNull(t.keptStop())
    }

    @Test fun aSecondFingerOnCloseWhileTheFirstIsHeldOnTheGridGivesNothingBack() {
        // Row 192: Apps focused; the first finger goes down on the grid and stays; it drops the focus; the second finger
        // touches close while the first is still down.
        val t = HomeTab()
        t.noteFocus(apps, true)
        t.touchStarted()
        t.noteFocus(apps, false)
        t.bannerPressed()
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

    /** Grace #508 nit: the all-up reset alone (a missed up) drops a lost focus, so a later close touch gives nothing back. */
    @Test fun theAllUpResetAloneDropsALostFocusWhenAnUpWasMissed() {
        val t = HomeTab()
        t.noteFocus(apps, true)
        t.touchStarted()
        t.noteFocus(apps, false)
        // The up is never counted by touchEnded; the Final pass sees no finger pressed.
        t.touchesAllUp()
        t.bannerPressed()
        assertEquals(HomeTab.BannerFocus.NONE, t.bannerActed())
    }

    /** Control: without any reset, the close touch itself still counts the focus it cost as held. */
    @Test fun withoutAResetTheCloseTouchItselfStillCountsAsHeldAfterADown() {
        val t = HomeTab()
        t.noteFocus(apps, true)
        t.noteFocus(apps, false)
        t.bannerPressed()
        assertEquals(HomeTab.BannerFocus.KEEP, t.bannerActed())
    }

    /**
     * #509 (rows 220, 221): a close touch that started with nothing focused blocks the banner's buttons from taking focus
     * while the banner collapses, and the banner leaving lifts that block again.
     */
    @Test fun aCloseTouchWithNothingFocusedBlocksTheBannerButtonsUntilTheBannerHasLeft() {
        val t = HomeTab()
        t.noteFocus(apps, true)
        t.touchStarted()
        t.noteFocus(apps, false)
        t.touchEnded()
        t.bannerPressed()
        assertEquals(HomeTab.BannerFocus.NONE, t.bannerActed())
        assertTrue("banner buttons blocked", t.bannerBlocksFocus)
        t.bannerLeft()
        assertFalse("block lifted once the banner left", t.bannerBlocksFocus)
    }

    /** A close touch that holds focus elsewhere does not block the banner's buttons. */
    @Test fun aCloseTouchThatKeepsFocusDoesNotBlockTheBannerButtons() {
        val t = HomeTab()
        t.noteFocus(apps, true)
        t.bannerPressed()
        assertEquals(HomeTab.BannerFocus.KEEP, t.bannerActed())
        assertFalse(t.bannerBlocksFocus)
    }
}

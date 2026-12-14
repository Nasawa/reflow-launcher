package dev.nasawa.configlauncher.ui

import androidx.compose.ui.focus.FocusRequester
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * #497: what [HomeTab] remembers about keyboard focus when a finger lands on a banner button. On the A51 the touch costs the
 * focused stop its focus BEFORE the first pointer event reaches the button (#491 saved focus at that event and so found
 * nothing for the top bar, the page label and the banner's own buttons). These drive the notes the focus modifiers send
 * ([HomeTab.noteFocus], [HomeTab.noteBannerFocus], [HomeTab.touchStarted]) in the order the A51 sends them.
 */
class HomeTabBannerFocus497Test {
    private val tab = HomeTab()
    private val apps = FocusRequester()
    private val more = FocusRequester()
    private val label = FocusRequester()
    private val tile = FocusRequester()
    private val dock = FocusRequester()

    private fun focus(r: FocusRequester) = tab.noteFocus(r, true)
    private fun lose(r: FocusRequester) = tab.noteFocus(r, false)

    /** The A51: focus is lost, then the finger goes down on the button, then the button is clicked. */
    private fun touchAfterLoss(): HomeTab.BannerFocus { tab.bannerPressed(); return tab.bannerActed() }

    @Test fun focusLostBeforeTheFingerLandsOnTheTopBarGoesBackToIt() {
        focus(apps); lose(apps)
        assertEquals(HomeTab.BannerFocus.KEEP, touchAfterLoss())
        assertSame(apps, tab.keptStop())
    }

    @Test fun theSameForTheLastTopBarButtonThePageLabelATileAndADockIcon() {
        for (r in listOf(more, label, tile, dock)) {
            val t = HomeTab()
            t.noteFocus(r, true); t.noteFocus(r, false)
            t.bannerPressed()
            assertEquals(HomeTab.BannerFocus.KEEP, t.bannerActed())
            assertSame(r, t.keptStop())
        }
    }

    @Test fun focusStillOnAStopWhenTheFingerLandsIsKept() {
        focus(label)
        assertEquals(HomeTab.BannerFocus.KEEP, touchAfterLoss())
        assertSame(label, tab.keptStop())
    }

    @Test fun focusThatMovedOnIsTheStopItMovedTo() {
        focus(apps); lose(apps); focus(more)
        assertEquals(HomeTab.BannerFocus.KEEP, touchAfterLoss())
        assertSame(more, tab.keptStop())
        // The platform may report the new stop before the old one lets go.
        val t = HomeTab()
        t.noteFocus(apps, true); t.noteFocus(more, true); t.noteFocus(apps, false)
        t.bannerPressed(); assertEquals(HomeTab.BannerFocus.KEEP, t.bannerActed()); assertSame(more, t.keptStop())
    }

    @Test fun focusLostOnReviewOrDismissBeforeTheFingerLandsGoesToThePage() {
        for (review in listOf(true, false)) {
            val t = HomeTab()
            t.noteBannerFocus(review, true); t.noteBannerFocus(review, false)
            t.bannerPressed()
            assertEquals("review=$review", HomeTab.BannerFocus.PAGE, t.bannerActed())
            assertNull(t.keptStop())
        }
    }

    @Test fun focusMovingFromReviewToDismissIsStillOnTheBanner() {
        tab.noteBannerFocus(true, true); tab.noteBannerFocus(true, false); tab.noteBannerFocus(false, true)
        assertEquals(true, tab.bannerHasFocus())
        tab.bannerPressed()
        assertEquals(HomeTab.BannerFocus.PAGE, tab.bannerActed())
    }

    @Test fun focusMovingFromAStopOntoTheBannerIsInside() {
        focus(label); lose(label); tab.noteBannerFocus(true, true)
        tab.bannerPressed()
        assertEquals(HomeTab.BannerFocus.PAGE, tab.bannerActed())
    }

    @Test fun focusLostByAnEarlierTouchIsNotGivenBack() {
        focus(apps); lose(apps)
        tab.touchStarted() // a touch somewhere else cost the focus; the banner is touched later, with nothing focused
        assertEquals("a touch with nothing focused moves nothing", HomeTab.BannerFocus.NONE, touchAfterLoss())
        val t = HomeTab()
        t.noteBannerFocus(false, true); t.noteBannerFocus(false, false)
        t.touchStarted()
        t.bannerPressed()
        assertEquals(HomeTab.BannerFocus.NONE, t.bannerActed())
    }

    @Test fun nothingEverFocusedMovesNothing() {
        // The first composition reports every stop as not focused: that is not a loss.
        for (r in listOf(apps, more, label, tile, dock)) lose(r)
        tab.noteBannerFocus(true, false); tab.noteBannerFocus(false, false)
        assertEquals(HomeTab.BannerFocus.NONE, touchAfterLoss())
    }

    @Test fun aHandOffIsUsedUpByTheClick() {
        focus(apps); lose(apps)
        assertEquals(HomeTab.BannerFocus.KEEP, touchAfterLoss())
        assertEquals("a click with no touch before it moves nothing", HomeTab.BannerFocus.NONE, tab.bannerActed())
    }

    @Test fun theBannerLeavingWhileItHeldFocusIsNotALossToGiveBack() {
        tab.noteBannerFocus(false, true)
        tab.bannerLeft()
        assertEquals(HomeTab.BannerFocus.NONE, touchAfterLoss())
    }
}

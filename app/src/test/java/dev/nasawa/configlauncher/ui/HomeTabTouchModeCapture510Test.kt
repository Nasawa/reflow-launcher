package dev.nasawa.configlauncher.ui

import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.ui.focus.FocusRequester
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric

/**
 * #509 (row 191) / #510: a banner touch holds what had keyboard focus when the window entered touch mode, read in the
 * OnTouchModeChangeListener (which the framework calls before it moves or drops that focus), not what the focus records say
 * by the time the close button's first down arrives; those can change in between, by a frame-timing margin that differed
 * between the debug and R8 builds on the A51.
 */
@RunWith(AndroidJUnit4::class)
class HomeTabTouchModeCapture510Test {
    private val apps = FocusRequester()
    private val pageLabel = FocusRequester()
    private lateinit var activity: ComponentActivity
    private lateinit var root: FrameLayout
    private lateinit var t: HomeTab

    @Before fun setUp() {
        activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        root = FrameLayout(activity)
        activity.setContentView(root)
        t = HomeTab()
        t.rootView = root
        root.viewTreeObserver.addOnTouchModeChangeListener { t.touchModeChanged(it) }
        windowTouchMode(activity.window.decorView, false)
    }

    private fun touchMode(on: Boolean) = windowTouchMode(activity.window.decorView, on)

    @Test fun focusThatMovedToThePageLabelAfterTheCloseTouchEnteredTouchModeIsNotWhatIsHeld() {
        t.noteFocus(apps, true)
        touchMode(true)                 // the close finger goes down: touch mode first
        t.noteFocus(apps, false)        // then focus moves (Compose reports it before the down reaches the button)
        t.noteFocus(pageLabel, true)
        t.bannerPressed()
        assertEquals(HomeTab.BannerFocus.KEEP, t.bannerActed())
        assertSame("what had focus when the touch began", apps, t.keptStop())
    }

    @Test fun aLateLossAfterAnEarlierQuickTapLeavesNothingHeld() {
        // Row 191: Apps focused; a quick grid tap enters touch mode, goes down, lifts; Compose has not yet reported Apps losing focus
        // when the close finger goes down.
        t.noteFocus(apps, true)
        touchMode(true)
        t.touchStarted(); t.touchEnded()
        t.bannerPressed()
        t.noteFocus(apps, false)
        assertEquals(HomeTab.BannerFocus.NONE, t.bannerActed())
    }

    @Test fun keyboardUseInBetweenStartsAFreshCapture() {
        t.noteFocus(apps, true)
        touchMode(true)
        t.touchStarted(); t.noteFocus(apps, false); t.touchEnded()
        touchMode(false)                // a key: out of touch mode, Apps focused again
        t.noteFocus(apps, true)
        touchMode(true)                 // the close finger
        t.bannerPressed()
        assertEquals(HomeTab.BannerFocus.KEEP, t.bannerActed())
        assertSame(apps, t.keptStop())
    }

    @Test fun focusOnAControlNothingNamesGoesToThePage() {
        // Grace #516 should-fix 1: home has focus (its root's onFocusChanged) but no stop, card control, banner or widget view does.
        t.noteHomeFocus(true)
        touchMode(true)
        t.bannerPressed()
        assertEquals(HomeTab.BannerFocus.PAGE, t.bannerActed())
    }
}

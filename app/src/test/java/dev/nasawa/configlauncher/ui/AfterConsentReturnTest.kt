package dev.nasawa.configlauncher.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Recheck 21 slice 3 (Grace #550 W3): the pure after-consent decision, including the late live card Robolectric can't show. */
class AfterConsentReturnTest {
    private val neighbours = listOf("a:next", "a:prev")

    @Test fun aGoneTileWhoseLiveCardIsNotYetRegisteredWaitsForTheLiveCardItself() {
        val r = afterConsentReturn(FocusReturn("t:w-ok", neighbours), tileAttached = false)
        assertEquals("l:w-ok", r.key)
        assertEquals(neighbours, r.neighbours)
        assertTrue("arriving", r.arriving)
        assertTrue("waits for the live card itself", r.awaitSelf)
        assertFalse(r.removed)
    }

    @Test fun aTileStillThereKeepsItsOwnReturn() {
        val fr = FocusReturn("t:w-ok", neighbours)
        assertSame(fr, afterConsentReturn(fr, tileAttached = true))
    }

    @Test fun aRemovedTileKeepsItsRemovedReturnAndDoesNotWait() {
        val fr = FocusReturn("t:w-ok", neighbours).removing()
        val r = afterConsentReturn(fr, tileAttached = false)
        assertSame(fr, r)
        assertTrue(r.removed)
        assertFalse("no wait for a live card that never comes", r.awaitSelf)
        assertEquals("t:w-ok", r.key)
    }

    @Test fun anAllowedCardWhoseTileIsStillAttachedGoesToTheLiveCardAndWaitsForIt() {
        // Recheck 22 slice 1: the store already has the card allowed, but its tile is still drawn when the prompt closes.
        val r = afterConsentReturn(FocusReturn("t:w-ok", neighbours), tileAttached = true, allowed = true)
        assertEquals("l:w-ok", r.key)
        assertEquals(neighbours, r.neighbours)
        assertTrue("arriving", r.arriving)
        assertTrue("waits for the live card itself", r.awaitSelf)
    }

    @Test fun anAllowedCardThatWasRemovedStillGoesToANeighbour() {
        val fr = FocusReturn("t:w-ok", neighbours).removing()
        assertSame(fr, afterConsentReturn(fr, tileAttached = true, allowed = true))
    }

    @Test fun aReturnThatIsNotATileIsUnchanged() {
        val fr = FocusReturn("l:w-ok", neighbours)
        assertSame(fr, afterConsentReturn(fr, tileAttached = false))
    }
}

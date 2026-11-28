package dev.nasawa.configlauncher.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/** ux.md §17.14: Reloading… is held 400 ms, or not at all with reduced motion. */
class ReloadHoldTest {
    @Test fun honoursReducedMotion() {
        assertEquals(0L, reloadHoldMs(reducedMotion = true, minReloadMs = 400L))
        assertEquals(0L, reloadHoldMs(reducedMotion = true, minReloadMs = 10_000L))
        assertEquals(400L, reloadHoldMs(reducedMotion = false, minReloadMs = 400L))
        assertEquals(400L, reloadHoldMs(reducedMotion = false))
    }
}

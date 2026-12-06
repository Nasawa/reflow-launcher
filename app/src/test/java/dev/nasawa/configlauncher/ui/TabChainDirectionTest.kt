package dev.nasawa.configlauncher.ui

import androidx.compose.ui.focus.FocusDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** #453 / #461 nit: [TabChain.requestAfter] must pass [FocusDirection.Next], not a directionless request. */
class TabChainDirectionTest {
    @Test fun requestAfterPassesNext() {
        val seen = mutableListOf<FocusDirection>()
        val was = TabChain.ask
        TabChain.ask = { _, d -> seen += d; true }
        try {
            val c = TabChain(listOf("a", "b"))
            assertTrue(c.requestAfter("a"))
            assertEquals(listOf(FocusDirection.Next), seen)
        } finally { TabChain.ask = was }
    }

    @Test fun requestBeforePassesPrevious() {
        val seen = mutableListOf<FocusDirection>()
        val was = TabChain.ask
        TabChain.ask = { _, d -> seen += d; true }
        try {
            val c = TabChain(listOf("a", "b"))
            assertTrue(c.requestBefore("b"))
            assertEquals(listOf(FocusDirection.Previous), seen)
        } finally { TabChain.ask = was }
    }
}

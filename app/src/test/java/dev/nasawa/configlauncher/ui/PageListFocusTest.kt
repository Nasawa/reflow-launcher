package dev.nasawa.configlauncher.ui

import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * #459: the wait for the pager to settle is bounded, so an interrupted page turn cannot restore focus later.
 * Virtual time only (never the real clock).
 */
class PageListFocusTest {
    @Test fun aPageThatNeverSettlesDoesNotRestoreFocusAfterTheTimeout() = runTest {
        val was = PageListFocus.settleTimeoutMs
        PageListFocus.settleTimeoutMs = 1_000L
        try {
            val settled = mutableStateOf(0)
            val reached = async { PageListFocus.awaitSettled({ settled.value }, 1) }
            advanceTimeBy(1_000)
            assertFalse("the wait gives up", reached.await())
        } finally { PageListFocus.settleTimeoutMs = was }
    }

    @Test fun aPageThatSettlesInTimeIsReported() = runTest {
        val was = PageListFocus.settleTimeoutMs
        PageListFocus.settleTimeoutMs = 1_000L
        try {
            val settled = mutableStateOf(0)
            val reached = async { PageListFocus.awaitSettled({ settled.value }, 1) }
            settled.value = 1
            advanceTimeBy(1)
            assertTrue(reached.await())
        } finally { PageListFocus.settleTimeoutMs = was }
    }
}

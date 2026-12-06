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

    @Test fun aNewerPickCancelsThePreviousWait() = runTest {
        val was = PageListFocus.settleTimeoutMs
        PageListFocus.settleTimeoutMs = 2_000L
        try {
            val settled = mutableStateOf(0)
            var first = false
            val j1 = PageListFocus.start(this, null) {
                if (PageListFocus.awaitSettled({ settled.value }, 1)) first = true
            }
            // A newer pick must cancel this wait so a later settle cannot restore for the old pick.
            PageListFocus.start(this, j1) { }
            settled.value = 1
            advanceTimeBy(10)
            assertFalse("the cancelled pick must not restore", first)
            assertTrue("the previous job was cancelled", j1.isCancelled)
        } finally { PageListFocus.settleTimeoutMs = was }
    }
}

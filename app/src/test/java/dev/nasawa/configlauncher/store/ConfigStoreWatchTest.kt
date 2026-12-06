package dev.nasawa.configlauncher.store

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.testing.NoFileObserver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * #441 note: the debug build's `FileObserver` on app storage is wired in product code with no test check; Robolectric
 * gets a no-op shadow instead (`robolectric.properties`), so a store started again and again never opens a real
 * inotify instance. 200 starts is above the default cap of 128.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class ConfigStoreWatchTest {
    @Test fun startingAndStoppingTheStoreRepeatedlyNeverLeaksAnObserver() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val before = NoFileObserver.started.get()
        repeat(200) {
            // A scope whose coroutines never run: only the synchronous wiring counts.
            val store = ConfigStore(app, CoroutineScope(Job().apply { cancel() }))
            store.start(); store.stop()
        }
        assertEquals("every start() watched app storage through the shadow", 200, NoFileObserver.started.get() - before)
        assertTrue("and every stop() stopped it", NoFileObserver.stopped.get() >= 200)
    }
}

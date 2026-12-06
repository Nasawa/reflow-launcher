package dev.nasawa.configlauncher.testing

import android.os.FileObserver
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import java.util.concurrent.atomic.AtomicInteger

/**
 * Replaces Robolectric's `ShadowFileObserver`, which opens a `WatchService` it never closes: every `startWatching()`
 * leaks an inotify instance for the rest of the JVM (the default cap is 128), which a long run of `MainActivity` tests
 * reaches. Registered for every test in `robolectric.properties`, so product code carries no test check (#441 note).
 */
@Implements(FileObserver::class)
class NoFileObserver {
    @Implementation fun startWatching() { started.incrementAndGet() }
    @Implementation fun stopWatching() { stopped.incrementAndGet() }

    companion object {
        val started = AtomicInteger()
        val stopped = AtomicInteger()
    }
}

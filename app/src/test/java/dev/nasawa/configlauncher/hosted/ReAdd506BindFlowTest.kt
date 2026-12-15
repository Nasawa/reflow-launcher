package dev.nasawa.configlauncher.hosted

import dev.nasawa.configlauncher.hosted.BindFlow.Target
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** #506 (row 208): a widget bound silently, removed, its binding released, then re-added with the same id binds silently again, like a new id. */
class ReAdd506BindFlowTest {
    @get:Rule val tmp = TemporaryFolder()
    private class Fake : BindFlow.Platform {
        var next = 1
        override fun target(pkg: String, cls: String) = Target(pkg, cls, null, configureRequired = false, reconfigurable = false)
        override fun allocate() = next++
        override fun bindIfAllowed(appWidgetId: Int, t: Target) = true
        override fun launchBind(appWidgetId: Int, t: Target) = false
        override fun launchConfigure(appWidgetId: Int) = false
    }
    private class Host : WidgetBindings.Host {
        override fun ids() = IntArray(0)
        override fun delete(appWidgetId: Int) {}
    }
    @Test fun sameIdReAddedAfterReleaseIsSilentlyBoundAgain() {
        val bindings = WidgetBindings(tmp.newFolder(), Host())
        val flow = BindFlow(Fake(), bindings, object : BindFlow.Explained { override fun has(pkg: String) = true; override fun add(pkg: String) {} })
        flow.resumed = true
        val t = Target("p", "c", null, false, false)
        val present = setOf("w-1")
        flow.silentBindAll(listOf("w-1" to t))
        assertEquals(1, bindings.all().size)
        // Removed; the window ends and the binding is released.
        bindings.hold("w-1")
        bindings.release("w-1")
        flow.forgetGone(emptySet()); flow.silentBindAll(emptyList())
        // Re-added with the same id.
        assertTrue("a same-id re-add is tried like a new id", flow.silentPending("w-1", t))
        flow.silentBindAll(listOf("w-1" to t))
        assertEquals(1, bindings.all().size)
    }
}

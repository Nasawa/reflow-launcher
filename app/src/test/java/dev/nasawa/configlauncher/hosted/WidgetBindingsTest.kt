package dev.nasawa.configlauncher.hosted

import dev.nasawa.configlauncher.config.ConfigCodec
import dev.nasawa.configlauncher.config.ParseResult
import dev.nasawa.configlauncher.hosted.WidgetBindings.Binding
import dev.nasawa.configlauncher.hosted.WidgetBindings.Provider
import dev.nasawa.configlauncher.hosted.WidgetBindings.State
import dev.nasawa.configlauncher.store.ConfigEngine
import dev.nasawa.configlauncher.store.LastGoodStore
import dev.nasawa.configlauncher.store.LocalFileSource
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** #299 NW-2: device-local appWidget bindings (native-widgets.md §2.5). */
class WidgetBindingsTest {
    @get:Rule val tmp = TemporaryFolder()

    /** Our host's allocated IDs; [deleted] records frees in order. */
    private class FakeHost(vararg ids: Int) : WidgetBindings.Host {
        val alive = ids.toMutableSet()
        val deleted = mutableListOf<Int>()
        override fun ids() = alive.toIntArray()
        override fun delete(appWidgetId: Int) { alive -= appWidgetId; deleted += appWidgetId }
    }

    private val weather = Provider("com.example.weather", ".WeatherWidget")
    private fun bound(id: Int, p: Provider = weather, profile: String = "personal") = Binding(id, p, profile, State.BOUND)

    private fun aw(id: String, cls: String = ".WeatherWidget", x: Int = 0, extra: String = "") =
        """{"id":"$id","type":"appWidget","requires":5$extra,"page":"home","x":$x,"y":1,"w":1,"h":1,"content":{"provider":{"package":"com.example.weather","class":"$cls"}}}"""
    private fun doc(vararg els: String) =
        """{"schemaVersion":1,"pages":[{"id":"home","items":[]}],"elements":[${els.joinToString(",")}]}"""
    private fun cfg(s: String) = (ConfigCodec.decode(s) as ParseResult.Ok).config

    @Test fun saveAndLoadSurviveANewInstance() {
        val dir = tmp.newFolder()
        val host = FakeHost(7)
        WidgetBindings(dir, host).put("w-1", bound(7))
        assertTrue(File(dir, WidgetBindings.FILE).isFile)
        assertFalse(File(dir, "${WidgetBindings.FILE}.tmp").exists())
        // Process death: a new store reads the same binding back.
        assertEquals(bound(7), WidgetBindings(dir, host).binding("w-1"))
    }

    @Test fun corruptFileStartsEmptyAndFreesOrphansOnTheNextSettle() {
        val dir = tmp.newFolder()
        File(dir, WidgetBindings.FILE).writeText("{not json")
        val host = FakeHost(7, 8)
        val b = WidgetBindings(dir, host)
        assertTrue(b.all().isEmpty())
        b.settle(cfg(doc(aw("w-1"))))
        assertEquals(listOf(7, 8), host.deleted.sorted())
    }

    @Test fun elementThatLeftTheFileIsFreedOnSettle() {
        val host = FakeHost(7, 8)
        val b = WidgetBindings(tmp.newFolder(), host).apply { put("w-1", bound(7)); put("w-2", bound(8)) }
        b.settle(cfg(doc(aw("w-1"))))
        assertEquals(listOf(8), host.deleted)
        assertEquals(setOf("w-1"), b.all().keys)
    }

    @Test fun providerOrProfileChangeFreesTheIdForSetup() {
        val host = FakeHost(7, 8, 9)
        val b = WidgetBindings(tmp.newFolder(), host)
        b.put("w-1", bound(7)); b.put("w-2", bound(8)); b.put("w-3", bound(9, Provider("com.example.weather", "com.example.weather.WeatherWidget")))
        b.settle(cfg(doc(aw("w-1", cls = ".Other"), aw("w-2", x = 1).replace("\"}}}", "\"},\"profile\":\"work\"}}"), aw("w-3", x = 2))))
        assertEquals(listOf(7, 8), host.deleted)   // w-3: the same class written in full is not a change
        assertEquals(setOf("w-3"), b.all().keys)
    }

    @Test fun skippedElementKeepsItsBinding() {
        val host = FakeHost(7)
        val b = WidgetBindings(tmp.newFolder(), host).apply { put("w-1", bound(7)) }
        b.settle(cfg(doc(aw("w-1", cls = ".Other").replace("\"requires\":5", "\"requires\":9"))))
        assertTrue(host.deleted.isEmpty())
        assertEquals(bound(7), b.binding("w-1"))
    }

    @Test fun holdRestoreRelease() {
        val host = FakeHost(7, 8)
        val b = WidgetBindings(tmp.newFolder(), host).apply { put("w-1", bound(7)); put("w-2", bound(8)) }
        // #303: held before the Remove write; the settle inside that write sets them aside (IDs kept, not orphans).
        assertTrue(b.hold("w-1")); assertTrue(b.hold("w-2"))
        assertFalse(b.hold("w-none"))
        b.settle(cfg(doc()))
        assertTrue(host.deleted.isEmpty())
        assertTrue(b.isAside("w-1")); assertTrue(b.all().isEmpty())
        // Undo for w-1: restored right after the Undo edit (before its write), then settled with the element back.
        b.restore("w-1")
        assertEquals(bound(7), b.binding("w-1"))
        b.settle(cfg(doc(aw("w-1"))))
        assertEquals(bound(7), b.binding("w-1"))
        assertFalse(b.isHeld("w-1"))
        // The window for w-2 ends: its ID is freed (deleteAppWidgetId).
        b.release("w-2")
        assertEquals(listOf(8), host.deleted)
        assertEquals(setOf("w-1"), b.all().keys)
        // Released after a successful Undo: nothing freed.
        b.release("w-1")
        assertEquals(listOf(8), host.deleted)
    }

    // #499 (row 166), Archimedes: the agent re-adds the same id during an Undo window. The held binding goes back to it (no
    // placeholder next to an unused held id), and the window's release or a later settle must not free it from under the element.
    @Test fun heldBindingGoesBackToAnElementTheAgentReAddsAndIsNotFreedFromUnderIt() {
        val dir = tmp.newFolder(); val host = FakeHost(7)
        val b = WidgetBindings(dir, host).apply { put("w-1", bound(7)) }
        b.hold("w-1")
        b.settle(cfg(doc()))                 // the Remove write
        assertTrue(b.isAside("w-1")); assertNull(b.binding("w-1"))
        b.settle(cfg(doc(aw("w-1"))))        // the agent adds a widget with the same id during the window
        assertEquals(bound(7), b.binding("w-1")); assertFalse(b.isAside("w-1")); assertFalse(b.isHeld("w-1"))
        assertEquals("kept on disk too", bound(7), WidgetBindings(dir, host).binding("w-1"))
        b.release("w-1")                     // the window ends (Undo said undo_element_back and wrote nothing)
        assertTrue("not freed from under the element", host.deleted.isEmpty())
        assertEquals(bound(7), b.binding("w-1"))
        b.settle(cfg(doc(aw("w-1"))))
        assertTrue(host.deleted.isEmpty()); assertEquals(bound(7), b.binding("w-1"))
        b.restore("w-1")                     // a late restore is a no-op
        assertEquals(bound(7), b.binding("w-1")); assertTrue(host.deleted.isEmpty())
        // From then on it is an ordinary binding: the element leaving the file frees it.
        b.settle(cfg(doc()))
        assertEquals(listOf(7), host.deleted)
    }

    @Test fun heldBindingIsNotHandedToAnElementWithAnotherProviderOrProfile() {
        val host = FakeHost(7, 8)
        val b = WidgetBindings(tmp.newFolder(), host).apply { put("w-1", bound(7)); put("w-2", bound(8)) }
        b.hold("w-1"); b.hold("w-2"); b.settle(cfg(doc()))
        b.settle(cfg(doc(aw("w-1", cls = ".Other"), aw("w-2", x = 1).replace("\"}}}", "\"},\"profile\":\"work\"}}"))))
        assertNull(b.binding("w-1")); assertNull(b.binding("w-2"))
        assertTrue(b.isAside("w-1")); assertTrue(b.isAside("w-2"))
        assertTrue(host.deleted.isEmpty())
        b.release("w-1"); b.release("w-2")
        assertEquals(listOf(7, 8), host.deleted)
    }

    @Test fun heldBindingStaysAsideWhenTheReAddedElementAlreadyHasABindingOfItsOwn() {
        val host = FakeHost(7)
        val b = WidgetBindings(tmp.newFolder(), host).apply { put("w-1", bound(7)) }
        b.hold("w-1"); b.settle(cfg(doc()))
        host.alive += 9; b.put("w-1", bound(9))          // the agent's element was bound (9) before the next load
        b.settle(cfg(doc(aw("w-1"))))
        assertEquals(bound(9), b.binding("w-1")); assertTrue(b.isAside("w-1"))
        b.release("w-1")                                  // frees only the held id, never the element's own
        assertEquals(listOf(7), host.deleted)
        assertEquals(bound(9), b.binding("w-1"))
        b.settle(cfg(doc(aw("w-1")))); assertEquals(listOf(7), host.deleted)
    }

    @Test fun aDeadHeldIdIsDroppedWhenItIsHandedBack() {
        val host = FakeHost(7, 8)
        val b = WidgetBindings(tmp.newFolder(), host).apply { put("w-1", bound(7)); put("w-2", bound(8)) }
        b.hold("w-1"); b.settle(cfg(doc(aw("w-2", x = 1))))
        host.alive -= 7                                   // Android deleted it meanwhile (provider uninstalled)
        b.settle(cfg(doc(aw("w-1"), aw("w-2", x = 1))))
        assertNull(b.binding("w-1")); assertEquals(bound(8), b.binding("w-2"))
    }

    @Test fun shownAddsTheSetAsideBindingsAndAnEntryOfItsOwnWins() {
        val host = FakeHost(7, 8)
        val b = WidgetBindings(tmp.newFolder(), host).apply { put("w-1", bound(7)); put("w-2", bound(8)) }
        assertEquals(b.all(), b.shown())
        b.hold("w-1"); b.settle(cfg(doc(aw("w-2", x = 1))))
        assertEquals(setOf("w-2"), b.all().keys)
        assertEquals(mapOf("w-1" to bound(7), "w-2" to bound(8)), b.shown())
        host.alive += 9; b.put("w-1", bound(9))
        assertEquals(bound(9), b.shown()["w-1"])
        b.release("w-1")
        b.settle(cfg(doc(aw("w-1"), aw("w-2", x = 1))))
        assertEquals(b.all(), b.shown())
    }

    @Test fun forgetDropsADeadSetAsideBindingToo() {
        val host = FakeHost(7)
        val b = WidgetBindings(tmp.newFolder(), host).apply { put("w-1", bound(7)) }
        b.hold("w-1"); b.settle(cfg(doc()))
        b.forget("w-1", 99)                               // another id: nothing
        assertTrue(b.isAside("w-1")); assertTrue(host.deleted.isEmpty())
        b.forget("w-1", 7)
        assertFalse(b.isAside("w-1")); assertNull(b.shown()["w-1"]); assertEquals(listOf(7), host.deleted)
        b.restore("w-1")                                  // the Undo write later finds nothing to put back: setup placeholder
        assertNull(b.binding("w-1"))
    }

    @Test fun restoreFreesTheIdARelatedReAddGotMeanwhile() {
        val host = FakeHost(7)
        val b = WidgetBindings(tmp.newFolder(), host).apply { put("w-1", bound(7)) }
        b.hold("w-1"); b.settle(cfg(doc()))
        // The agent's re-add was bound (ID 9), then left again; Undo puts the set-aside binding back and frees 9.
        host.alive += 9; b.put("w-1", bound(9))
        b.restore("w-1")
        assertEquals(bound(7), b.binding("w-1"))
        assertEquals(listOf(9), host.deleted)
    }

    // #502 review (Grace): remove -> the agent re-adds the same id (handover) -> remove again while the first window is open ->
    // the first window ends. Its release is keyed to its own removal, so it must not free the id the second removal holds.
    @Test fun theFirstWindowsReleaseDoesNotFreeTheIdTheSecondRemovalHolds() {
        val host = FakeHost(7)
        val b = WidgetBindings(tmp.newFolder(), host).apply { put("w-1", bound(7)) }
        b.settle(cfg(doc(aw("w-1"))))
        assertTrue(b.hold("w-1")); val first = b.holdToken("w-1")
        b.settle(cfg(doc()))                                  // first Remove write
        assertTrue(b.isAside("w-1"))
        b.settle(cfg(doc(aw("w-1"))))                         // the agent re-adds w-1: handover
        assertEquals(bound(7), b.binding("w-1"))
        assertTrue(b.hold("w-1")); val second = b.holdToken("w-1")
        assertTrue(first != second)
        b.settle(cfg(doc()))                                  // second Remove write
        assertTrue(b.isAside("w-1"))
        b.release("w-1", first)                               // the first window ends (the second removal replaced its snackbar)
        assertTrue("still held for the second Undo", b.isAside("w-1"))
        assertTrue(host.deleted.isEmpty())
        b.restore("w-1")                                      // the second Undo
        assertEquals(bound(7), b.binding("w-1"))
        b.settle(cfg(doc(aw("w-1"))))
        assertEquals(bound(7), b.binding("w-1")); assertTrue(host.deleted.isEmpty())
        // Removed a third time and not undone: its own window frees the id, exactly once; older tokens free nothing.
        b.hold("w-1"); val third = b.holdToken("w-1")
        b.settle(cfg(doc()))
        b.release("w-1", second)
        assertTrue(b.isAside("w-1")); assertTrue(host.deleted.isEmpty())
        b.release("w-1", third)
        assertEquals(listOf(7), host.deleted); assertFalse(b.isAside("w-1"))
        b.release("w-1", third)
        assertEquals(listOf(7), host.deleted)
    }

    @Test fun aReleaseWithNoTokenOfItsOwnOrAnOldTokenFreesNothing() {
        val host = FakeHost(7)
        val b = WidgetBindings(tmp.newFolder(), host).apply { put("w-1", bound(7)) }
        b.hold("w-1"); val t = b.holdToken("w-1")
        b.settle(cfg(doc()))
        b.release("w-1", -1L)                                 // a removal that held nothing
        b.release("w-1", t + 1)
        assertTrue(b.isAside("w-1")); assertTrue(host.deleted.isEmpty())
        b.release("w-1", t)
        assertEquals(listOf(7), host.deleted)
    }

    @Test fun aSkippedReAddedElementDoesNotTakeTheHeldBinding() {
        // #502 review nit (M9): a re-added element skipped by requires above this app's level is not a shown widget: the binding stays aside.
        val host = FakeHost(7)
        val b = WidgetBindings(tmp.newFolder(), host).apply { put("w-1", bound(7)) }
        b.hold("w-1"); b.settle(cfg(doc()))
        b.settle(cfg(doc(aw("w-1").replace("\"requires\":5", "\"requires\":9"))))
        assertNull(b.binding("w-1")); assertTrue(b.isAside("w-1"))
        assertEquals(bound(7), b.shown()["w-1"])
        b.release("w-1")
        assertEquals(listOf(7), host.deleted)
    }

    @Test fun releaseOfAnAsideBindingBumpsTheVersionSoTheGridRedraws() {
        // #502 review nit: an Undo whose write failed while the element is still shown draws the aside id; the release must notify.
        val host = FakeHost(7)
        val b = WidgetBindings(tmp.newFolder(), host).apply { put("w-1", bound(7)) }
        b.hold("w-1"); b.settle(cfg(doc()))
        assertTrue(b.isAside("w-1"))
        val v = b.version.value
        b.release("w-1")
        assertTrue("version bumped", b.version.value > v)
        assertNull(b.shown()["w-1"])
    }

    @Test fun releaseBeforeAnySettleSawTheRemoval() {
        val host = FakeHost(7)
        val b = WidgetBindings(tmp.newFolder(), host).apply { put("w-1", bound(7)) }
        b.settle(cfg(doc(aw("w-1"))))
        // Window ended before the Remove write settled: the element is still in the last settled file → kept for now…
        b.hold("w-1"); b.release("w-1")
        assertEquals(bound(7), b.binding("w-1")); assertTrue(host.deleted.isEmpty())
        // …and the write's settle then frees it as an ordinary GC (no longer held).
        b.settle(cfg(doc()))
        assertEquals(listOf(7), host.deleted)
        // Never settled at all (fresh store): release frees it at once.
        val host2 = FakeHost(8)
        val b2 = WidgetBindings(tmp.newFolder(), host2).apply { put("w-2", bound(8)) }
        b2.hold("w-2"); b2.release("w-2")
        assertEquals(listOf(8), host2.deleted); assertNull(b2.binding("w-2"))
    }

    @Test fun anUnreleasedHoldIsGoneAfterTheAppCloses() {
        val dir = tmp.newFolder(); val host = FakeHost(7)
        WidgetBindings(dir, host).apply { put("w-1", bound(7)); hold("w-1"); settle(cfg(doc())) }
        assertTrue(host.deleted.isEmpty())
        // A new process: the file no longer lists it, so its ID is an orphan and the next settle frees it.
        WidgetBindings(dir, host).settle(cfg(doc()))
        assertEquals(listOf(7), host.deleted)
    }

    @Test fun bindInProgressIsNotAnOrphanAndPutReplacesOldId() {
        val host = FakeHost(7, 9)
        val b = WidgetBindings(tmp.newFolder(), host).apply { put("w-1", bound(7)) }
        b.beginBind(9)
        b.settle(cfg(doc(aw("w-1"))))
        assertTrue(host.deleted.isEmpty())
        b.put("w-1", bound(9))
        assertEquals(listOf(7), host.deleted)
        b.beginBind(10); b.abandonBind(10)
        assertEquals(listOf(7, 10), host.deleted)
    }

    @Test fun engineSettlesOnGoodLoadsOnlyNeverOnB2() = runBlocking {
        val dir = tmp.newFolder()
        val src = LocalFileSource(dir); src.file.writeText(doc(aw("w-1")))
        val host = FakeHost(7)
        val b = WidgetBindings(tmp.newFolder(), host).apply { put("w-1", bound(7)) }
        val e = ConfigEngine(src, LastGoodStore(tmp.newFolder()), 0, bindings = b)
        e.poll(force = true)
        assertEquals(bound(7), b.binding("w-1"))
        // A B2 file without the widget (overlap) deletes nothing.
        src.file.writeText(doc(aw("w-2"), aw("w-3")))
        e.poll(force = true)
        assertNotNull(e.state.value.issue)
        assertTrue(host.deleted.isEmpty())
        // The next good load without it frees the ID.
        src.file.writeText(doc())
        e.poll(force = true)
        assertEquals(listOf(7), host.deleted)
        assertNull(b.binding("w-1"))
    }

    // #308 review (5): Android already deleted the ID (provider uninstalled) → binding pruned, back to needsSetup.
    @Test fun bindingWhoseIdAndroidDeletedIsPruned() {
        val dir = tmp.newFolder()
        val host = FakeHost(7, 8)
        val b = WidgetBindings(dir, host)
        b.put("w-1", bound(7)); b.put("w-2", bound(8))
        host.alive -= 7                                  // the system removed it, not us
        b.prune()
        assertNull(b.binding("w-1"))
        assertEquals(bound(8), b.binding("w-2"))
        assertNull(WidgetBindings(dir, host).binding("w-1"))
        assertTrue(host.deleted.isEmpty())
        // The only binding's ID gone: the host list is empty, so (#310 review (a)) it's kept here; the grid's
        // view check (WidgetRuntime.viewMissing) frees it instead.
        host.alive -= 8
        b.prune()
        assertEquals(bound(8), b.binding("w-2"))
    }

    @Test fun pruneKeepsEverythingWhenTheHostCantList() {
        val host = object : WidgetBindings.Host { override fun ids(): IntArray = error("binder died"); override fun delete(appWidgetId: Int) {} }
        val b = WidgetBindings(tmp.newFolder(), host)
        b.put("w-1", bound(7))
        b.prune()
        assertEquals(bound(7), b.binding("w-1"))
    }

    // #308 review (2): the save replaces the file through a rename (a new inode), never writes it in place.
    @Test fun saveIsAtomicRenameAndStaleTempIsCleaned() {
        val dir = tmp.newFolder()
        val host = FakeHost(7, 8)
        val file = File(dir, WidgetBindings.FILE)
        val b = WidgetBindings(dir, host)
        b.put("w-1", bound(7))
        val ino = java.nio.file.Files.getAttribute(file.toPath(), "unix:ino")
        b.put("w-2", bound(8))
        assertNotEquals("a direct write keeps the inode", ino, java.nio.file.Files.getAttribute(file.toPath(), "unix:ino"))
        assertFalse(File(dir, "${WidgetBindings.FILE}.tmp").exists())
        // A save that died before its rename leaves a temp; the next start drops it and keeps the real file.
        File(dir, "${WidgetBindings.FILE}.tmp").writeText("{half")
        val again = WidgetBindings(dir, host)
        assertFalse(File(dir, "${WidgetBindings.FILE}.tmp").exists())
        assertEquals(bound(8), again.binding("w-2"))
    }

    // #310 review (a): an empty ID list while bindings exist is suspicious; neither prune nor settle drops them.
    @Test fun emptyHostListNeverPrunesEverything() {
        val host = FakeHost(7)
        val b = WidgetBindings(tmp.newFolder(), host)
        b.put("w-1", bound(7))
        host.alive.clear()
        b.prune()
        assertEquals(bound(7), b.binding("w-1"))
        b.settle(cfg(doc(aw("w-1"))))
        assertEquals(bound(7), b.binding("w-1"))
    }

    // #310 review (b): settle drops a binding whose ID Android deleted, keeps the live ones, frees nothing extra.
    @Test fun settleDropsDeadIds() {
        val host = FakeHost(7, 8)
        val b = WidgetBindings(tmp.newFolder(), host)
        b.put("w-1", bound(7)); b.put("w-2", bound(8))
        host.alive -= 7
        b.settle(cfg(doc(aw("w-1"), aw("w-2", x = 1))))
        assertNull(b.binding("w-1"))
        assertEquals(bound(8), b.binding("w-2"))
        assertTrue(host.deleted.isEmpty())
    }

    @Test fun setAsideLeavesABindingThatIsNotHeldAlone() {
        // #319 review: only a held, restored binding goes back aside (kills the `!in held` guard mutant).
        val host = FakeHost(7, 8)
        val b = WidgetBindings(tmp.newFolder(), host)
        b.put("w-1", bound(7)); b.put("w-2", bound(8))
        b.setAside("w-1")
        assertEquals(bound(7), b.binding("w-1"))
        assertFalse(b.isAside("w-1"))
        // Held and restored after a set-aside: goes aside again; a second call changes nothing.
        b.hold("w-2"); b.settle(cfg(doc(aw("w-1")))); assertTrue(b.isAside("w-2"))
        b.restore("w-2"); assertEquals(bound(8), b.binding("w-2"))
        b.setAside("w-2"); b.setAside("w-2")
        assertNull(b.binding("w-2")); assertTrue(b.isAside("w-2"))
        b.settle(cfg(doc(aw("w-1"), aw("w-2", x = 2))))
        assertEquals("#499: an agent's re-added w-2 gets the held ID 8 back", bound(8), b.binding("w-2"))
        assertTrue(host.deleted.isEmpty())
    }
}

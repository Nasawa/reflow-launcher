package dev.nasawa.configlauncher.fetch

import dev.nasawa.configlauncher.fetch.RefreshScheduler.Gates
import org.junit.Assert.*
import org.junit.Test

/** #369 RW-9: what home and the phone say becomes [Gates]; the phone is listened to only between start and stop, and not at all below level 7. */
class RefreshGatesTest {
    private class Phone : RefreshGates.Platform {
        var screen = true; var keyguard = false; var online = true; var saver = false
        var listening = 0; var registered = 0; var unregistered = 0; var reads = 0
        private var cb: (() -> Unit)? = null
        override fun screenOn(): Boolean { reads++; return screen }
        override fun keyguardUp() = keyguard
        override fun online() = online
        override fun dataSaver() = saver
        override fun listen(changed: () -> Unit): () -> Unit { listening++; registered++; cb = changed; return { listening--; unregistered++; cb = null } }
        fun change(f: Phone.() -> Unit) { f(); cb?.invoke() }
    }
    private fun gates(level: Int = 7): Triple<Phone, MutableList<Gates>, RefreshGates> {
        val p = Phone(); val out = mutableListOf<Gates>()
        return Triple(p, out, RefreshGates(p, { out += it }, level))
    }

    @Test fun nothingIsListenedToOrReadBeforeStartOrAfterStop() {
        val (p, out, g) = gates()
        g.setPage("home"); g.setCovered(false)
        assertEquals(0, p.registered); assertEquals(0, p.reads); assertTrue(out.none { it.open })
        g.start(); assertEquals(1, p.listening); assertTrue(out.last().open)
        g.stop(); assertEquals(0, p.listening); assertFalse(out.last().open); assertFalse(out.last().started)
        val reads = p.reads; p.change { screen = false }; g.setPage("two"); assertEquals("a stopped home reads nothing", reads, p.reads)
    }

    @Test fun eachPhoneStateClosesAndReopensTheGates() {
        val (p, out, g) = gates(); g.setPage("home"); g.start(); assertTrue(out.last().open)
        for ((name, set) in mapOf<String, (Phone, Boolean) -> Unit>("screen" to { x, bad -> x.screen = !bad }, "keyguard" to { x, bad -> x.keyguard = bad }, "network" to { x, bad -> x.online = !bad }, "data saver" to { x, bad -> x.saver = bad })) {
            p.change { set(this, true) }; assertFalse(name, out.last().open)
            p.change { set(this, false) }; assertTrue(name, out.last().open)
        }
        g.setCovered(true); assertFalse(out.last().open); g.setCovered(false); assertTrue(out.last().open)
    }

    @Test fun thePageIsPassedThroughAndNothingIsPublishedTwice() {
        val (_, out, g) = gates(); g.start(); g.setPage("home")
        assertEquals("home", out.last().page)
        val n = out.size; g.setPage("home"); g.setCovered(false); assertEquals(n, out.size)
        g.setPage(null); assertNull(out.last().page)
    }

    @Test fun startingTwiceRegistersOnce() { val (p, _, g) = gates(); g.start(); g.start(); assertEquals(1, p.registered); g.stop(); g.stop(); assertEquals(1, p.unregistered) }

    @Test fun belowLevelSevenItListensToNothingAndNeverOpens() {
        val (p, out, g) = gates(level = 6)
        g.setPage("home"); g.start(); g.setCovered(false); p.change { }
        assertEquals(0, p.registered); assertEquals(0, p.reads); assertTrue(out.isEmpty())
    }
}

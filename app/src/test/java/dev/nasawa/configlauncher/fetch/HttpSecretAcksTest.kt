package dev.nasawa.configlauncher.fetch

import dev.nasawa.configlauncher.fetch.HttpSecretPrompts.Prompt
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** #368 RW-8: the device-local http acknowledgement and the prompt queue in front of it. */
class HttpSecretAcksTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dir get() = File(tmp.root, "consent")
    private val a = "http://ha.lan:8123"; private val b = "http://nas.lan:80"

    @Test fun anAcknowledgementIsPerNameAndOriginAndPersists() {
        val acks = HttpSecretAcks(dir)
        assertFalse(acks.isAcknowledged("ha", a))
        acks.acknowledge("ha", a); acks.acknowledge("ha", a)
        assertTrue(acks.isAcknowledged("ha", a)); assertFalse(acks.isAcknowledged("ha", b)); assertFalse(acks.isAcknowledged("x", a))
        assertTrue(HttpSecretAcks(dir).isAcknowledged("ha", a))
        assertEquals(setOf("http-secret-acks.json"), dir.list()!!.toSet())          // written atomically: no temp file is left
    }

    @Test fun forgetRemovesItInMemoryAndOnDisk() {
        val acks = HttpSecretAcks(dir)
        acks.acknowledge("ha", a); acks.acknowledge("ha", b)
        assertTrue(acks.forget("ha", a)); assertFalse(acks.forget("ha", a))
        assertFalse(HttpSecretAcks(dir).isAcknowledged("ha", a)); assertTrue(HttpSecretAcks(dir).isAcknowledged("ha", b))
    }

    @Test fun theVersionChangesOnEveryChangeOnly() {
        val acks = HttpSecretAcks(dir); val v0 = acks.version.value
        acks.acknowledge("ha", a); val v1 = acks.version.value; assertTrue(v1 > v0)
        acks.acknowledge("ha", a); assertEquals(v1, acks.version.value)
        acks.forget("ha", a); assertTrue(acks.version.value > v1)
    }

    @Test fun anUnreadableFileAcknowledgesNothingAndIsReplacedOnTheNextChange() {
        dir.mkdirs(); File(dir, HttpSecretAcks.FILE).writeText("{not json")
        val acks = HttpSecretAcks(dir)
        assertFalse(acks.isAcknowledged("ha", a))
        acks.acknowledge("ha", a)
        assertTrue(HttpSecretAcks(dir).isAcknowledged("ha", a))
        File(dir, HttpSecretAcks.FILE).writeText("""{"version":1,"acks":[{"name":"ha"}]}""")
        assertFalse(HttpSecretAcks(dir).isAcknowledged("ha", a))
    }

    @Test fun theFileHoldsNamesAndOriginsOnly() {
        val acks = HttpSecretAcks(dir); acks.acknowledge("ha", a)
        assertEquals("""{"version":1,"acks":[{"name":"ha","origin":"http://ha.lan:8123"}]}""", File(dir, HttpSecretAcks.FILE).readText())
    }

    @Test fun inMemoryWhenThereIsNoDirectory() {
        val acks = HttpSecretAcks(null); acks.acknowledge("ha", a); assertTrue(acks.isAcknowledged("ha", a))
    }

    @Test fun anUnwritableDirectoryKeepsTheAnswerInMemory() {
        val blocked = File(tmp.root, "file"); blocked.writeText("x")
        val acks = HttpSecretAcks(File(blocked, "consent"))
        acks.acknowledge("ha", a); assertTrue(acks.isAcknowledged("ha", a))
    }

    // ---- prompts ----

    @Test fun oneAtATimeAndDedupedAndSendAcknowledges() {
        val acks = HttpSecretAcks(null); val p = HttpSecretPrompts(acks)
        val one = Prompt("agent", "ha", a); val two = Prompt("agent", "k", a)
        p.ask(one); p.ask(one); p.ask(two)
        assertEquals(one, p.current.value)
        p.send(); assertTrue(acks.isAcknowledged("ha", a)); assertFalse(acks.isAcknowledged("k", a))
        assertEquals(two, p.current.value)
        p.send(); assertNull(p.current.value); assertTrue(acks.isAcknowledged("k", a))
        p.send(); p.cancel(); assertNull(p.current.value)       // nothing showing: nothing happens
    }

    @Test fun noPromptWhenAlreadyAcknowledged() {
        val acks = HttpSecretAcks(null); val p = HttpSecretPrompts(acks)
        acks.acknowledge("ha", a); p.ask(Prompt("agent", "ha", a)); assertNull(p.current.value)
    }

    @Test fun cancelRecordsNothingMovesOnToTheNextAndAskingAgainShowsItAgain() {
        val acks = HttpSecretAcks(null); val p = HttpSecretPrompts(acks); val one = Prompt("agent", "ha", a); val two = Prompt("agent", "k", a)
        p.ask(one); p.ask(two); p.cancel()
        assertEquals("cancel leaves that row waiting and moves on", two, p.current.value); assertFalse(acks.isAcknowledged("ha", a))
        p.cancel(); assertNull(p.current.value); assertFalse(acks.isAcknowledged("k", a))
        // The row's `Send unencrypted…` asks again; nothing a load does can.
        p.ask(one); assertEquals(one, p.current.value)
    }
}

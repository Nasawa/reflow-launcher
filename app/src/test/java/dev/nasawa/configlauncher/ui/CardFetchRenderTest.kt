package dev.nasawa.configlauncher.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.config.ConfigCodec
import dev.nasawa.configlauncher.config.Elements
import dev.nasawa.configlauncher.config.ParseResult
import dev.nasawa.configlauncher.fetch.RefreshScheduler
import dev.nasawa.configlauncher.fetch.RefreshSchedulerTest
import dev.nasawa.configlauncher.fetch.SourceFetcher.Failure
import dev.nasawa.configlauncher.fetch.SourceFetcher.Outcome
import dev.nasawa.configlauncher.fetch.SourceFetcher.SourceRequest
import dev.nasawa.configlauncher.store.ConfigEngine
import dev.nasawa.configlauncher.store.LastGoodStore
import dev.nasawa.configlauncher.store.LocalFileSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Instant

/**
 * #369 RW-9b: a published fetch answer redraws the card, on screen, within one second of fake time (RW-9 acceptance: "redraws within 1 s of the
 * answer"). The scheduler is the real one with a fake clock, a manual timer and a manual starter, and the tile is the real [CardTile] fed by a
 * [CardHost] built at level 7 (the shipped level, 6, never binds a fetch answer). No real clock, thread or socket.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w420dp-h711dp-xhdpi")
class CardFetchRenderTest {
    @get:Rule val rule = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()

    private val raw = """{"schemaVersion":1,"grid":{"columns":4,"rows":12},"pages":[{"id":"home","items":[]}],"elements":[
        {"id":"w-1","type":"card","requires":7,"page":"home","x":0,"y":0,"w":4,"h":3,
         "capabilities":[{"kind":"net.fetch","origins":["https://ha.example"]}],
         "data":{"sources":[{"name":"usage","url":"https://ha.example/usage","every":"PT5M"}]},
         "layouts":{"1x1":[{"type":"text","text":"Used {fetch:usage.ctx|round}"},{"type":"text","text":"{fetch:usage.note|default:none}"}]}}]}"""

    private class Clock { var now = 1_000_000L; val calls = mutableListOf<Pair<SourceRequest, (Outcome) -> Unit>>() }

    /** The tile's text is one merged node whose description is every drawn line, so a line is found as part of it. */
    private fun see(s: String) = rule.onNode(hasContentDescription(s, substring = true)).assertExists()
    private fun gone(s: String) = rule.onNode(hasContentDescription(s, substring = true)).assertDoesNotExist()

    private fun body(s: String): Outcome = Json.parseToJsonElement(s).jsonObject.let { Outcome.Data(it, s.toByteArray(), "https://ha.example/usage") }

    private fun launch(level: Int): Pair<RefreshScheduler, Clock> {
        val c = Clock()
        val sched = RefreshScheduler({ req, done -> c.calls += req to done }, { _, _ -> {} }, { c.now }, featureLevel = level)
        sched.setSources(listOf(RefreshSchedulerTest.source("usage", id = "w-1", origin = "https://ha.example", every = 5 * 60_000L)))
        sched.setGates(RefreshSchedulerTest.OPEN)
        val engine = ConfigEngine(LocalFileSource(tmp.newFolder()), LastGoodStore(tmp.newFolder()), 0)
        val host = CardHost(ApplicationProvider.getApplicationContext(), CoroutineScope(Dispatchers.Unconfined), engine, null, minReloadMs = 0, featureLevel = level)
        host.config = (ConfigCodec.decode(raw, featureLevel = Elements.FL_FETCH) as ParseResult.Ok).config
        host.now = Instant.parse("2026-10-19T15:00:00Z")
        rule.setContent {
            val snaps by sched.snapshots.collectAsState()
            host.fetched = snaps   // what rememberCardHost does with the scheduler's flow
            HomeThemed(false) { Box(Modifier.size(320.dp, 240.dp)) { host.view("w-1")?.let { CardTile(it, 80f, Modifier.size(320.dp, 240.dp)) } } }
        }
        rule.waitForIdle()
        return sched to c
    }

    @Test fun beforeTheFirstAnswerTheTokensAreMissingAndTheDefaultShows() {
        val (_, c) = launch(Elements.FL_FETCH)
        assertEquals("the scheduler started the one fetch", 1, c.calls.size)
        see("Used —")
        see("none")
    }

    @Test fun aPublishedAnswerRedrawsTheCardWithinOneSecondOfFakeTime() {
        val (_, c) = launch(Elements.FL_FETCH)
        val answeredAt = c.now
        c.calls[0].second(body("""{"ctx":79.43,"note":"all good"}"""))
        rule.mainClock.advanceTimeBy(999)
        assertEquals("the scheduler's clock did not move", answeredAt, c.now)
        see("Used 79")
        see("all good")
        gone("Used —")
    }

    @Test fun aLaterAnswerReplacesItAndAFailureKeepsTheLastGoodValues() {
        val (sched, c) = launch(Elements.FL_FETCH)
        c.calls[0].second(body("""{"ctx":10.2,"note":"one"}""")); rule.waitForIdle()
        see("Used 10")
        // a manual refresh (the timer is manual, so this is how a second fetch starts) answers with new values
        c.now += 11_000L
        assertEquals(RefreshScheduler.Reload.Started(1), sched.reload("w-1"))
        c.calls[1].second(body("""{"ctx":55.5,"note":"two"}""")); rule.waitForIdle()
        see("Used 56"); see("two")
        // the next one fails: the card keeps what it had, never a blank
        c.now += 11_000L
        assertEquals(RefreshScheduler.Reload.Started(1), sched.reload("w-1"))
        c.calls[2].second(Outcome.Failed(Failure.Unreachable, "elements[0].data.sources[0]: down")); rule.waitForIdle()
        see("Used 56"); see("two")
        assertEquals(listOf("elements[0].data.sources[0]: down"), sched.warnings.value)
    }

    @Test fun belowLevelSevenNothingIsBoundAndTheShippedLevelStaysMissing() {
        val (sched, c) = launch(Elements.FL_CARDS_READOUT)
        assertTrue("the scheduler is inert below 7", c.calls.isEmpty())
        assertTrue(sched.snapshots.value.isEmpty())
        see("Used —")
        see("none")
    }
}

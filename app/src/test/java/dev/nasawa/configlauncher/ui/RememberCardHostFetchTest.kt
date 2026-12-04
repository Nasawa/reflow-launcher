package dev.nasawa.configlauncher.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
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
import kotlinx.serialization.json.Json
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
 * #369 RW-9b (Grace's S1): [rememberCardHost] itself, the one place the scheduler's three flows reach the card host. The tile is a **child** composable that takes only the
 * host, so it redraws only if the host's own state changed: a plain `var`, or an assignment that is missing, shows up as a card that doesn't update. Each assertion below
 * fails when its line in [rememberCardHost] is removed or the property stops being Compose state (checked by hand: see the PR).
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w420dp-h711dp-xhdpi")
class RememberCardHostFetchTest {
    @get:Rule val rule = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()

    private val raw = """{"schemaVersion":1,"grid":{"columns":4,"rows":12},"pages":[{"id":"home","items":[]}],"elements":[
        {"id":"w-1","type":"card","requires":7,"page":"home","x":0,"y":0,"w":4,"h":3,
         "capabilities":[{"kind":"net.fetch","origins":["https://ha.example"]}],
         "data":{"sources":[{"name":"usage","url":"https://ha.example/usage","every":"PT5M"}]},
         "layouts":{"1x1":[{"type":"text","text":"Used {fetch:usage.ctx|round}"}]}}]}"""

    private val t0 = Instant.parse("2026-10-19T15:00:00Z")
    private var wall = t0.toEpochMilli()
    private val calls = mutableListOf<Pair<SourceRequest, (Outcome) -> Unit>>()
    private lateinit var sched: RefreshScheduler
    private lateinit var host: CardHost
    private val ctx get() = ApplicationProvider.getApplicationContext<android.content.Context>()

    /** Reads only the host it is given, the way [CardTile] is used on home: a stable host and nothing else changes. */
    @Composable private fun Tile(host: CardHost) {
        HomeThemed(false) { Box(Modifier.size(320.dp, 240.dp)) { host.view("w-1")?.let { CardTile(it, 80f, Modifier.size(320.dp, 240.dp)) } } }
    }

    // For the tests that move one flow at a time (the scheduler always moves a time with an answer).
    private val fetched = kotlinx.coroutines.flow.MutableStateFlow<Map<String, Map<String, kotlinx.serialization.json.JsonElement>>>(emptyMap())
    private val fetchedAt = kotlinx.coroutines.flow.MutableStateFlow<Map<String, Map<String, Long>>>(emptyMap())
    private val neverGood = kotlinx.coroutines.flow.MutableStateFlow<Map<String, Set<String>>>(emptyMap())

    /** The host's clock is [hostNow]: 11 minutes after [t0], past the 10 minute default staleAfter of an `every` of PT5M. */
    private val hostNow = t0.plusSeconds(11 * 60)

    private fun launch(own: Boolean = false) {
        sched = RefreshScheduler({ req, done -> calls += req to done }, { _, _ -> {} }, { wall }, featureLevel = Elements.FL_FETCH, wall = { wall })
        sched.setSources(listOf(RefreshSchedulerTest.source("usage", id = "w-1", origin = "https://ha.example", every = 5 * 60_000L)))
        sched.setGates(RefreshSchedulerTest.OPEN)
        val engine = ConfigEngine(LocalFileSource(tmp.newFolder()), LastGoodStore(tmp.newFolder()), 0)
        val config = (ConfigCodec.decode(raw, featureLevel = Elements.FL_FETCH) as ParseResult.Ok).config
        rule.setContent {
            host = rememberCardHost(engine, null, config, clock = { hostNow }, fetched = if (own) fetched else sched.snapshots, fetchedAt = if (own) fetchedAt else sched.fetchedAt, neverGood = if (own) neverGood else sched.neverGood, featureLevel = Elements.FL_FETCH)
            Tile(host)
        }
        rule.waitForIdle()
    }

    private fun see(s: String) = rule.onNode(hasContentDescription(s, substring = true)).assertExists()
    private fun gone(s: String) = rule.onNode(hasContentDescription(s, substring = true)).assertDoesNotExist()
    private fun answer(i: Int, body: String) { calls[i].second(Outcome.Data(Json.parseToJsonElement(body).jsonObject, body.toByteArray(), "https://ha.example/usage")); rule.waitForIdle() }

    @Test fun aPublishedAnswerReachesTheChildTileThroughTheHost() {
        launch()
        see("Used, no value")
        answer(0, """{"ctx":79.4}""")
        see("Used 79"); gone("Used —")          // fails if `host.fetched = …` is dropped, or `fetched` is not Compose state
    }

    @Test fun aNewTimeWithTheSameValuesStillReachesTheChromeButNotTheLayoutBindings() {
        launch()
        answer(0, """{"ctx":79.4}""")
        see("stale, as of")                       // answered at t0, the host clock is 11 minutes on: stale, from fetchedAt
        val layoutEnv = host.env("w-1")
        // an hour-and-a-bit of fake time passes; the scheduler's next answer has the same body at t0 + 9 minutes: only fetchedAt moves
        wall = t0.plusSeconds(9 * 60).toEpochMilli()
        rule.runOnIdle { sched.reload("w-1") }
        wall += 11_000; calls.size.let { assertEquals(2, it) }
        answer(1, """{"ctx":79.4}""")
        gone("stale, as of")                      // fails if `host.fetchedAt = …` is dropped or `fetchedAt` is not Compose state: this is the only thing that changed
        assertEquals("the layout's bindings are equal: an identical body re-renders nothing", layoutEnv, host.env("w-1"))
        see("Used 79")
    }

    @Test fun aSourceThatNeverAnsweredIsStaleAtOnceAndAnAnswerClearsIt() {
        launch()
        gone("stale")
        calls[0].second(Outcome.Failed(Failure.Unreachable, "elements[0].data.sources[0]: down")); rule.waitForIdle()
        see("stale")                              // fails if `host.neverGood = …` is dropped or not Compose state; no snapshot or time changed here
        gone("stale, as of")                      // never an as-of for it
        wall += 11_000
        // the backoff isn't the point: a manual refresh starts the next try
        rule.runOnIdle { sched.reload("w-1") }
        assertEquals(2, calls.size)
        answer(1, """{"ctx":12}""")
        see("Used 12")
    }

    @Test fun eachFlowReachesTheChildTileOnItsOwn() {
        launch(own = true)
        see("Used, no value"); gone("stale")
        // the values alone (no time with them): the child still redraws, so `fetched` is Compose state and is assigned
        fetched.value = mapOf("w-1" to mapOf("usage" to Json.parseToJsonElement("""{"ctx":79.4}""")))
        rule.waitForIdle(); see("Used 79")
        // the time alone: an answer from 11 minutes ago is stale on the host's clock, and the as-of is drawn
        fetchedAt.value = mapOf("w-1" to mapOf("usage" to t0.toEpochMilli()))
        rule.waitForIdle(); see("stale, as of")
        fetchedAt.value = mapOf("w-1" to mapOf("usage" to t0.plusSeconds(9 * 60).toEpochMilli()))
        rule.waitForIdle(); gone("stale")
        // a source that never answered, alone
        neverGood.value = mapOf("w-1" to setOf("usage"))
        rule.waitForIdle(); see("stale")
        neverGood.value = emptyMap()
        rule.waitForIdle(); gone("stale")
    }
}

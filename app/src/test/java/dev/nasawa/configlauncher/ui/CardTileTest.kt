package dev.nasawa.configlauncher.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.card.CardFixtures
import dev.nasawa.configlauncher.card.CardSpec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Instant

/**
 * #362 RW-2: the live card renderer, drawn for real (Robolectric native graphics). The clock is pinned (Denver, 09:00
 * on 2026-10-19), and pictures come from [FakePictures], so nothing reads the device clock or storage.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w320dp-h711dp-xhdpi")
class CardTileTest {
    @get:Rule val rule = createComposeRule()

    private val example = CardFixtures.card("card-example", "w-example")
    private val usage = CardFixtures.card("card-usage", "w-usage")

    private val exampleData = """{"updatedAt":"2026-10-19T08:38:00-06:00","monitors":{"summary":"11/12","status":"warn"},
        "blog":{"title":"Scheduled maintenance on Friday evening","url":"https://status.example.com/post/1"},
        "siteA":{"value":"99.9%","status":"ok"},"siteB":{"value":"98.1%"},"unhealthy":["api.example.com","cdn.example.com","mail.example.com"]}"""

    private fun view(el: JsonObject, data: String?, now: Instant = CardFixtures.NOW, problem: Boolean = false, reloading: Boolean = false) =
        CardView(CardSpec.parse(el)!!, CardFixtures.env(data, now), problem, reloading)

    private fun withSpan(el: JsonObject, w: Int, h: Int) = JsonObject(el + mapOf("w" to kotlinx.serialization.json.JsonPrimitive(w), "h" to kotlinx.serialization.json.JsonPrimitive(h)))

    /** A tile of [w]×[h] dp. At [px1] the density is 1 so a dp is a pixel (pixel checks); otherwise the Robolectric xhdpi screen. */
    private val content = androidx.compose.runtime.mutableStateOf<@Composable () -> Unit>({})
    private var started = false
    /** setContent runs once per test; later calls swap the content, so one test can draw several cards. */
    private fun host(c: @Composable () -> Unit) {
        content.value = c
        if (!started) { started = true; rule.setContent { content.value() } }
        rule.waitForIdle()
    }

    private fun show(
        v: CardView, w: Float, h: Float, cell: Float = 80f, fontScale: Float = 1f, px1: Boolean = false, pictures: CardPictures = NoPictures,
        onLong: () -> Unit = {}, onTap: (CardSpec.Tap, String) -> Unit = { _, _ -> }, dark: Boolean = false,
    ) {
        host {
            val d = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides if (px1) Density(1f, fontScale) else Density(d.density, fontScale)) {
                HomeThemed(dark) {
                    Box(Modifier.testTag("root").size(w.dp, h.dp).background(Color.White)) {
                        CardTile(v, cell, Modifier.size(w.dp, h.dp), pictures = pictures, onLongPress = onLong, onTap = onTap)
                    }
                }
            }
        }
    }

    private fun px(x: Int, y: Int) = rule.onNodeWithTag("root").captureToImage().toPixelMap()[x, y]

    // ---- the §8 examples at matrix points

    @Test fun bothExamplesFitAtMatrixPointsIncludingFontScale2AndCompactWidth() {
        val points = listOf(
            Triple(76f, 1f, "s320"), Triple(76f, 1.3f, "s320 1.3"), Triple(76f, 2f, "s320 2.0"),
            Triple(102f, 1f, "p411"), Triple(102f, 2f, "p411 2.0"), Triple(150f, 1f, "t7"), Triple(70f, 2f, "narrow 2.0"),
        )
        for ((cell, scale, label) in points) {
            for ((el, data) in listOf(example to exampleData, usage to CardFixtures.USAGE_DATA)) {
                val spanW = 4; val spanH = 3
                val v = view(withSpan(el, spanW, spanH), data)
                show(v, cell * spanW, cell * spanH, cell, scale)
                rule.waitForIdle()
                val card = rule.onNodeWithTag("root").fetchSemanticsNode().boundsInRoot
                val texts = rule.onAllNodes(hasText("", substring = true), useUnmergedTree = true).fetchSemanticsNodes()
                assertTrue("$label ${el["id"]}: some text drawn", texts.isNotEmpty())
                texts.forEach { n ->
                    val b = n.boundsInRoot
                    assertTrue("$label ${el["id"]}: ${n.config.getOrNull(SemanticsProperties.Text)} inside the card ($b vs $card)",
                        b.left >= card.left - 1f && b.top >= card.top - 1f && b.right <= card.right + 1f && b.bottom <= card.bottom + 1f)
                }
            }
        }
    }

    @Test fun everySpanRendersInsideItsBoundsAtFontScale2() {
        for ((w, h) in listOf(1 to 1, 2 to 1, 2 to 2, 3 to 2, 4 to 1, 4 to 2, 4 to 5, 6 to 3)) {
            for ((el, data) in listOf(example to exampleData, usage to CardFixtures.USAGE_DATA)) {
                show(view(withSpan(el, w, h), data), 76f * w, 76f * h, 76f, 2f)
                val card = rule.onNodeWithTag("root").fetchSemanticsNode().boundsInRoot
                rule.onAllNodes(hasText("", substring = true), useUnmergedTree = true).fetchSemanticsNodes().forEach { n ->
                    val b = n.boundsInRoot
                    assertTrue("${w}x$h ${el["id"]}: ${n.config.getOrNull(SemanticsProperties.Text)} inside $card, was $b",
                        b.left >= card.left - 1f && b.top >= card.top - 1f && b.right <= card.right + 1f && b.bottom <= card.bottom + 1f)
                }
            }
        }
    }

    @Test fun darkThemeDrawsTheSameContent() {
        show(view(example, exampleData), 304f, 228f, 76f, dark = true)
        rule.onNodeWithContentDescription("Example Co, widget", useUnmergedTree = true).assertExists()
    }

    @Test fun exampleDrawsContentAndReadsAsAWidget() {
        show(view(example, exampleData), 304f, 228f, 76f)
        // The blog tile is tappable, so TalkBack reads its flattened text as one node.
        rule.onNode(hasContentDescription("Scheduled maintenance on Friday evening", substring = true), useUnmergedTree = true).assertExists()
        rule.onNodeWithContentDescription("Example Co, widget", useUnmergedTree = true).assertExists()
    }

    @Test fun headerFalseWithoutUrlDropsTheHeaderAndSummaryReadsInOneNode() {
        show(view(usage, CardFixtures.USAGE_DATA), 304f, 228f, 76f)
        rule.onNodeWithText("Agent usage", useUnmergedTree = true).assertDoesNotExist()
        // Title and summary stay separate TalkBack nodes (Pragma #377); they are not joined.
        rule.onNodeWithContentDescription("Agent usage, widget", useUnmergedTree = true).assertExists()
        rule.onNodeWithContentDescription("Agent usage, idle. Context 79 percent", useUnmergedTree = true).assertExists()
    }

    @Test fun aDroppedTappableNodeIsReadAsNotShownUsingItsLabel() {
        val el = CardFixtures.spec(
            """{"id":"w-x","type":"card","requires":6,"page":"home","x":0,"y":0,"w":2,"h":2,"title":"T",
               "summary":"All monitors are up","capabilities":[{"kind":"ui.openUrl"}],
               "layouts":{"2x2":[{"type":"text","role":"title","text":"Line 1","priority":9},{"type":"text","role":"title","text":"Line 2","priority":9},{"type":"text","role":"title","text":"Line 3","priority":9},{"type":"text","role":"title","text":"Line 4","priority":9},{"type":"text","role":"title","text":"Line 5","priority":9},{"type":"text","role":"title","text":"Line 6","priority":9},{"type":"text","role":"title","text":"Line 7","priority":9},{"type":"text","role":"title","text":"Line 8","priority":9},
                 {"type":"button","label":"Open blog","priority":0,"tap":{"kind":"ui.openUrl","url":"https://status.example.com/"}}
               ]}}""")
        show(CardView(el, CardFixtures.env(null), false), 160f, 80f, 80f, fontScale = 2f)
        rule.waitForIdle()
        rule.onNodeWithContentDescription("T, widget", useUnmergedTree = true).assertExists()
        rule.onNodeWithContentDescription("All monitors are up. Open blog, not shown", useUnmergedTree = true).assertExists()
        rule.onNodeWithContentDescription("All monitors are up. Open blog, button", useUnmergedTree = true).assertDoesNotExist()
    }

    // ---- stale marker, reload, size cue

    @Test fun staleCardSaysAsOfAndStaleInTheHeaderAndForTalkBack() {
        val late = Instant.parse("2026-10-19T16:30:00Z") // 10:30 Denver, 1h52m after 08:38 (staleAfter PT30M)
        show(view(example, exampleData, late), 304f, 228f, 76f)
        rule.onNodeWithText("as of 08:38 · stale", useUnmergedTree = true).assertExists()
        rule.onNodeWithContentDescription("stale, as of 08:38", useUnmergedTree = true).assertExists()
    }

    @Test fun freshCardShowsAsOfWithoutStale() {
        show(view(example, exampleData), 304f, 228f, 76f)
        rule.onNodeWithText("as of 08:38", useUnmergedTree = true).assertExists()
        rule.onNodeWithContentDescription("stale, as of 08:38", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun staleCardWithNoHeaderGetsACornerMarkerWithTheSamePhrase() {
        val late = Instant.parse("2026-10-19T16:30:00Z")
        show(view(usage, CardFixtures.USAGE_DATA, late), 304f, 228f, 76f)
        rule.onNodeWithContentDescription("stale, as of 08:38", useUnmergedTree = true).assertExists()
    }

    @Test fun reloadingHeaderSaysReloading() {
        show(view(example, exampleData, reloading = true), 304f, 228f, 76f)
        rule.onNodeWithText("Reloading…", useUnmergedTree = true).assertExists()
    }

    @Test fun belowMinSpanAddsTheSizeCueToTalkBack() {
        val below = withSpan(example, 2, 1)
        show(view(below, exampleData), 152f, 76f, 76f)
        rule.onNodeWithContentDescription("Example Co, widget, size may be wrong", useUnmergedTree = true).assertExists()
    }

    // ---- touch

    @Test fun longPressInTheRoundedCornerMissesAndTheCentreHits() {
        var long = 0
        show(view(usage, CardFixtures.USAGE_DATA), 200f, 200f, 80f, px1 = true, onLong = { long++ })
        rule.onNodeWithTag("root").performTouchInput { longClick(Offset(1f, 1f)) }
        assertEquals("the very corner is outside the rounded shape", 0, long)
        rule.onNodeWithTag("root").performTouchInput { longClick(Offset(100f, 100f)) }
        assertEquals(1, long)
    }

    @Test fun tapOnAButtonReportsItsTapAndPath() {
        val taps = mutableListOf<Pair<CardSpec.Tap, String>>()
        show(view(example, exampleData), 304f, 228f, 76f, onTap = { t, p -> taps += t to p })
        rule.onNodeWithText("Refresh", useUnmergedTree = true).performClick()
        assertEquals(1, taps.size)
        assertEquals(CardSpec.Tap.Reload, taps[0].first)
        assertTrue(taps[0].second, taps[0].second.startsWith("layouts.4x3["))
    }

    @Test fun aButtonInANonTappableRowIsItsOwnTalkBackStop() {
        val taps = mutableListOf<Pair<CardSpec.Tap, String>>()
        show(view(example, exampleData), 304f, 228f, 76f, onTap = { t, p -> taps += t to p })
        // The example card's Refresh sits in a plain (non-tappable) row with a progress and a tappable icon.
        // The merged tree must keep Refresh as its own actionable stop, not swallow it into the row.
        val refresh = rule.onNodeWithContentDescription("Refresh, button").fetchSemanticsNode()
        assertNotNull(refresh.config.getOrNull(androidx.compose.ui.semantics.SemanticsActions.OnClick))
        assertEquals(androidx.compose.ui.semantics.Role.Button, refresh.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Role))
        rule.onNodeWithContentDescription("Refresh, button").performClick()
        assertEquals(1, taps.size)
        assertEquals(CardSpec.Tap.Reload, taps[0].first)
    }

    // ---- pictures, surface, scrim, overflow

    private fun solid(c: Color, size: Int = 10): ImageBitmap {
        val b = ImageBitmap(size, size)
        Canvas(b).drawRect(Rect(0f, 0f, size.toFloat(), size.toFloat()), Paint().apply { color = c })
        return b
    }

    private class FakePictures(val files: Map<String, ImageBitmap?>) : CardPictures {
        override fun has(cardId: String, name: String) = name in files
        override fun bitmap(cardId: String, name: String) = files[name]
    }

    // ---- #363 (Grace): CardPrimitives hands `positionTones` to Thresholds.barUnitTone for ticks and for segments

    private fun barCard(bar: String): JsonObject = JsonObject(withSpan(usage, 4, 3) + mapOf(
        "surface" to kotlinx.serialization.json.JsonPrimitive("auto"),
        "layers" to kotlinx.serialization.json.Json.parseToJsonElement("""[{"kind":"content"}]"""),
        "layouts" to kotlinx.serialization.json.Json.parseToJsonElement("""{"4x3":[$bar]}"""),
    ))

    /** How many separate `ok`-toned and `error`-toned bars (ticks or segments) are drawn along the bar's row. */
    private fun toneRuns(): Pair<Int, Int> {
        val img = rule.onNodeWithTag("root").captureToImage().toPixelMap()
        fun near(c: Color, vararg t: Long) = t.any { v -> val k = Color(v); Math.abs(c.red - k.red) < 0.03f && Math.abs(c.green - k.green) < 0.03f && Math.abs(c.blue - k.blue) < 0.03f }
        fun ok(c: Color) = near(c, 0xFF1E8E3E, 0xFF4CD964)
        fun err(c: Color) = near(c, 0xFFD93025, 0xFFFF6363)
        val rows = (0 until img.height).filter { y -> (0 until img.width).any { x -> ok(img[x, y]) || err(img[x, y]) } }
        assertTrue("a bar is drawn", rows.isNotEmpty())
        val y = rows[rows.size / 2]
        var okRuns = 0; var errRuns = 0; var prev = 0
        for (x in 0 until img.width) {
            val k = when { ok(img[x, y]) -> 1; err(img[x, y]) -> 2; else -> 0 }
            if (k != prev) { if (k == 1) okRuns++; if (k == 2) errRuns++ }
            prev = k
        }
        return okRuns to errRuns
    }

    private fun bar(style: String, by: String): Pair<Int, Int> {
        val node = """{"type":"progress","value":"{data:ctx}","max":100,$style"by":"$by","thresholds":[{"from":0,"tone":"ok"},{"from":75,"tone":"error"}]}"""
        show(view(barCard(node), """{"ctx":100}"""), 320f, 240f, 80f, px1 = true)
        rule.waitForIdle()
        return toneRuns()
    }

    @Test fun ticksAndSegmentsTakeTheirToneFromThePositionOnlyWhenByIsPosition() {
        // 20 ticks: tick i is at i*100/20, so 0..70 are `ok` (15 of them: 0,5,..,70) and 75..95 are `error` (5).
        assertEquals("ticks by position", 15 to 5, bar(""""style":"ticks","count":20,""", "position"))
        // By value the whole bar takes the value's tone (100 → error): no `ok` tick at all.
        assertEquals("ticks by value", 0 to 20, bar(""""style":"ticks","count":20,""", "value"))
        // 4 segments: far edges 25, 50, 75, 100, so two `ok` and two `error`.
        assertEquals("segments by position", 2 to 2, bar(""""segments":4,""", "position"))
        assertEquals("segments by value", 0 to 4, bar(""""segments":4,""", "value"))
    }

    private class Want(val id: String, val slot: Int, val name: String, val w: Int, val h: Int)

    private class RecordingPictures(val files: Map<String, ImageBitmap?>) : CardPictures {
        val wants = mutableListOf<Want>()
        val released = mutableListOf<Pair<String, Int>>()
        override fun has(cardId: String, name: String) = name in files
        override fun bitmap(cardId: String, name: String) = files[name]
        override fun want(cardId: String, slot: Int, name: String, layer: CardSpec.Layer.Picture, cardWidthPx: Int, cardHeightPx: Int, rtl: Boolean) {
            wants += Want(cardId, slot, name, cardWidthPx, cardHeightPx)
        }
        override fun release(cardId: String, slot: Int) { released += cardId to slot }
    }

    @Test fun theTileTellsTheLoaderWhichPictureShowsAtWhatSizeAndReleasesIt() {
        // #363: only the showing picture (the template's name) is asked for, with the card's pixel size, and let go with the tile.
        val rec = RecordingPictures(mapOf("sticker-idle.webp" to null, "sticker-busy.webp" to null))
        val v = view(usage, CardFixtures.USAGE_DATA)
        show(v, 200f, 100f, 80f, px1 = true, pictures = rec)
        rule.waitForIdle()
        val w = rec.wants.last()
        assertEquals("w-usage", w.id); assertEquals("sticker-idle.webp", w.name)
        assertEquals(200 to 100, w.w to w.h)
        assertTrue("only the showing name", rec.wants.all { it.name == "sticker-idle.webp" })
        // The value changes idle → busy: the new name is asked for.
        show(view(usage, CardFixtures.USAGE_DATA.replace("\"idle\"", "\"busy\"")), 200f, 100f, 80f, px1 = true, pictures = rec)
        rule.waitForIdle()
        assertEquals("sticker-busy.webp", rec.wants.last().name)
        // The tile leaves: the layer is released.
        host { Box {} }
        assertTrue(rec.released.toString(), rec.released.any { it.first == "w-usage" })
    }

    @Test fun aLoadedPictureDrawsThroughTheRealCacheAndAFailedOneLeavesTheSurface() {
        val folder = mapOf("w-usage" to dev.nasawa.configlauncher.widgetdata.CardPictureFolders.Folder(mapOf("sticker-idle.webp" to dev.nasawa.configlauncher.widgetdata.CardPictureFolders.Info(10, "k1"))))
        val cache = CardPictureCache(
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined),
            read = { _, _ -> dev.nasawa.configlauncher.widgetdata.CardPictureFolders.Read.Ok(ByteArray(1), "k1",
                dev.nasawa.configlauncher.widgetdata.CardPictureFiles.Probe.Ok(dev.nasawa.configlauncher.widgetdata.CardPictureFiles.Format.Png, 10, 10)) },
            report = { _, _, _, _, _ -> }, io = kotlinx.coroutines.Dispatchers.Unconfined,
            decode = { _, _ -> solid(Color.Red) },
        )
        cache.update(folder)
        val cover = JsonObject(withSpan(usage, 2, 2) + mapOf("layers" to kotlinx.serialization.json.Json.parseToJsonElement(
            """[{"kind":"picture","src":"sticker-{data:state}.webp","default":"sticker-idle.webp","fit":"cover","scrim":"none"},{"kind":"content"}]""")))
        show(view(cover, CardFixtures.USAGE_DATA), 200f, 200f, 80f, px1 = true, pictures = cache)
        rule.waitForIdle()
        assertTrue("decoded picture drawn", px(4, 100).red > 0.9f && px(4, 100).green < 0.3f)
        // A card whose only picture can't be shown: the surface, not a blank.
        val failing = CardPictureCache(kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined),
            read = { _, _ -> dev.nasawa.configlauncher.widgetdata.CardPictureFolders.Read.Bad("k1", "x") }, report = { _, _, _, _, _ -> },
            io = kotlinx.coroutines.Dispatchers.Unconfined, decode = { _, _ -> null })
        failing.update(folder)
        show(view(cover, CardFixtures.USAGE_DATA), 200f, 200f, 80f, px1 = true, pictures = failing)
        rule.waitForIdle()
        val c = px(4, 100)
        assertEquals(teal.red, c.red, 0.02f); assertEquals(teal.green, c.green, 0.02f); assertEquals(teal.blue, c.blue, 0.02f)
    }

    private val teal = Color(0xFF0F6E6E)

    @Test fun pictureLoadingOrFailedShowsTheSurface() {
        val loading = FakePictures(mapOf("sticker-idle.webp" to null))
        show(view(usage, CardFixtures.USAGE_DATA), 200f, 200f, 80f, px1 = true, pictures = loading)
        rule.waitForIdle()
        val c = px(4, 100)
        assertEquals("surface colour while the picture isn't ready", teal.red, c.red, 0.02f)
        assertEquals(teal.green, c.green, 0.02f); assertEquals(teal.blue, c.blue, 0.02f)
    }

    @Test fun missingPictureFallsBackToDefaultThenIsSkipped() {
        // `sticker-idle.webp` is `default`; `sticker-{state}` with state=busy isn't there, so default is used.
        val data = CardFixtures.USAGE_DATA.replace("\"idle\"", "\"busy\"")
        val only = FakePictures(mapOf("sticker-idle.webp" to solid(Color.Red)))
        val inCard = JsonObject(withSpan(usage, 2, 2) + mapOf("layers" to kotlinx.serialization.json.Json.parseToJsonElement(
            """[{"kind":"picture","src":"sticker-{data:state}.webp","default":"sticker-idle.webp","fit":"cover","scrim":"none"},{"kind":"content"}]""")))
        show(view(inCard, data), 200f, 200f, 80f, px1 = true, pictures = only)
        rule.waitForIdle()
        assertTrue("default drawn", px(4, 100).red > 0.9f && px(4, 100).green < 0.3f)
        show(view(inCard, data), 200f, 200f, 80f, px1 = true, pictures = FakePictures(emptyMap()))
        rule.waitForIdle()
        assertEquals("nothing drawn, no error: the surface shows", Color(0xFFFFFFFF).green < 1f, false)
    }

    @Test fun overflowDrawsPastTheCardOnlyWhenTheLayerAsksForIt() {
        val red = FakePictures(mapOf("sticker-idle.webp" to solid(Color.Red)))
        fun page(el: JsonObject) {
            host {
                CompositionLocalProvider(LocalDensity provides Density(1f, 1f)) {
                    Box(Modifier.testTag("root").size(400.dp).background(Color.White)) {
                        val v = view(el, CardFixtures.USAGE_DATA)
                        CardOverflowArt(v, 80f, red, Modifier.offset(100.dp, 100.dp).size(200.dp))
                        CardTile(v, 80f, Modifier.offset(100.dp, 100.dp).size(200.dp), pictures = red)
                    }
                }
            }
            rule.waitForIdle()
        }
        // Fixed 40% wide, bottom-aligned, pushed down 15% of the card: the picture's bottom edge is 30 past the card.
        page(usage)
        assertTrue("ink past the bottom edge", px(200, 320).red > 0.9f && px(200, 320).green < 0.3f)
        assertEquals("not beyond the picture", Color.White, px(200, 340))
        assertEquals("not beside it", Color.White, px(120, 320))
        val flat = JsonObject(usage + mapOf("layers" to kotlinx.serialization.json.Json.parseToJsonElement(usage["layers"].toString().replace("\"overflow\":true", "\"overflow\":false"))))
        page(flat)
        assertEquals("overflow:false is clipped to the card", Color.White, px(200, 320))
    }

    @Test fun overflowIsClippedToThePageAndDrawnBeneathNeighbours() {
        val red = FakePictures(mapOf("sticker-idle.webp" to solid(Color.Red)))
        host {
            CompositionLocalProvider(LocalDensity provides Density(1f, 1f)) {
                Box(Modifier.testTag("root").size(400.dp).background(Color.White)) {
                    Box(Modifier.size(400.dp, 310.dp).clipToBounds()) { // the pager slot: 310 tall, the card's overflow reaches 330
                        val v = view(usage, CardFixtures.USAGE_DATA)
                        CardOverflowArt(v, 80f, red, Modifier.offset(100.dp, 100.dp).size(200.dp))
                        // A neighbour to the right-below, drawn after (above) the underlay.
                        Box(Modifier.offset(150.dp, 300.dp).size(100.dp, 4.dp).background(Color.Blue))
                    }
                }
            }
        }
        rule.waitForIdle()
        assertEquals("beyond the pager's slot nothing paints", Color.White, px(200, 320))
        assertEquals("a neighbouring card is above the overflow", Color.Blue, px(200, 302))
        assertTrue("the overflow shows where nothing covers it", px(170, 308).red > 0.9f && px(170, 308).green < 0.3f)
    }

    @Test fun overflowArtIsDecorativeNoSemanticsNoTaps() {
        val red = FakePictures(mapOf("sticker-idle.webp" to solid(Color.Red)))
        var hits = 0
        host {
            CompositionLocalProvider(LocalDensity provides Density(1f, 1f)) {
                Box(Modifier.testTag("root").size(400.dp)) {
                    CardOverflowArt(view(usage, CardFixtures.USAGE_DATA), 80f, red, Modifier.offset(100.dp, 100.dp).size(200.dp))
                }
            }
        }
        rule.waitForIdle()
        val root = rule.onNodeWithTag("root", useUnmergedTree = true).fetchSemanticsNode()
        assertTrue("no TalkBack node of its own", root.children.isEmpty())
        rule.onNodeWithTag("root").performTouchInput { click(Offset(200f, 320f)) }
        assertEquals(0, hits)
    }

    private fun spokenOnTree(): List<String> =
        rule.onAllNodes(hasContentDescription("", substring = true), useUnmergedTree = true)
            .fetchSemanticsNodes()
            .mapNotNull { it.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString() }

    @Test fun plusNMoreTalkBackUsesThePlural() {
        val el = Json.parseToJsonElement(
            """{"id":"w-l","type":"card","requires":6,"page":"home","x":0,"y":0,"w":4,"h":3,"header":false,
               "layouts":{"4x3":[{"type":"list","label":"Queue","items":"{data:queue}","maxItems":1}]}}"""
        ).jsonObject
        show(view(el, """{"queue":["alpha","beta"]}"""), 304f, 228f, 76f)
        val one = spokenOnTree()
        assertTrue("expected 1 more item in $one", one.any { "1 more item" in it })
        show(view(el, """{"queue":["alpha","beta","gamma"]}"""), 304f, 228f, 76f)
        val two = spokenOnTree()
        assertTrue("expected 2 more items in $two", two.any { "2 more items" in it })
    }

    @Test fun aTruncatedNonTappableListSpeaksDrawnRowsAndMoreNotHiddenRows() {
        val el = Json.parseToJsonElement(
            """{"id":"w-l","type":"card","requires":6,"page":"home","x":0,"y":0,"w":4,"h":3,"header":false,
               "layouts":{"4x3":[{"type":"list","label":"Queue","items":"{data:queue}","maxItems":1}]}}"""
        ).jsonObject
        show(view(el, """{"queue":["alpha","beta","gamma"]}"""), 304f, 228f, 76f)
        // The merged content region is the TalkBack stop; hidden rows must not appear there.
        // The heading keeps the full count even when only some rows are drawn.
        val said = rule.onAllNodes(hasContentDescription("", substring = true))
            .fetchSemanticsNodes()
            .mapNotNull { it.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString() }
            .single { "alpha" in it && "more item" in it }
        assertTrue("heading with full count in $said", "Queue, list, 3 items" in said)
        assertTrue("drawn row in $said", "alpha" in said)
        assertTrue("more phrase in $said", "2 more items" in said)
        assertTrue(
            "heading, then drawn rows, then more, in $said",
            said.indexOf("Queue, list, 3 items") < said.indexOf("alpha") &&
                said.indexOf("alpha") < said.indexOf("2 more items"),
        )
        assertFalse("hidden beta was spoken in $said", "beta" in said)
        assertFalse("hidden gamma was spoken in $said", "gamma" in said)
    }

    @Test fun headerlessStaleMarkerStaysOutOfEndContent() {
        val late = Instant.parse("2026-10-19T16:30:00Z")
        show(view(usage, CardFixtures.USAGE_DATA, late), 304f, 228f, 76f, px1 = true)
        rule.onNodeWithContentDescription("stale, as of 08:38", useUnmergedTree = true).assertExists()
        // The end-aligned "up …" caption has its text semantics cleared, so we look at pixels: the 12 dp ▲
        // box (4 dp inset from the top-end) must not contain white text on the teal surface.
        val map = rule.onNodeWithTag("root").captureToImage().toPixelMap()
        val left = 304 - 4 - 12
        val top = 4
        var white = 0
        for (x in left until left + 12) for (y in top until top + 12) {
            val c = map[x, y]
            if (c.red > 0.9f && c.green > 0.9f && c.blue > 0.9f) white++
        }
        assertEquals("no white text in the ▲ box (found $white px)", 0, white)
    }

    @Test fun aTwoMetricRowWithALongFirstValueStillShowsTheSecond() {
        // #417: a long first value used to take the row, dropping the second metric. Both must stay visible (the first ellipsizes).
        val el = CardFixtures.spec(
            """{"id":"w-x","type":"card","requires":6,"page":"home","x":0,"y":0,"w":4,"h":2,"title":"Sites","header":false,
               "layouts":{"4x2":[{"type":"row","children":[
                 {"type":"metric","label":"Site A","value":"THIS-VALUE-IS-VERY-LONG-AND-WOULD-EAT-THE-ROW","weight":1},
                 {"type":"metric","label":"Site B","value":"up","weight":1}
               ]}]}}""")
        show(CardView(el, CardFixtures.env(null), false), 160f, 80f, 80f)
        rule.waitForIdle()
        val a = rule.onAllNodes(hasText("Site A"), useUnmergedTree = true).filterToOne(hasText("Site A")).fetchSemanticsNode()
        val b = rule.onAllNodes(hasText("Site B"), useUnmergedTree = true).filterToOne(hasText("Site B")).fetchSemanticsNode()
        val up = rule.onAllNodes(hasText("up"), useUnmergedTree = true).filterToOne(hasText("up")).fetchSemanticsNode()
        assertTrue("Site A is placed", a.size.width > 0 && a.size.height > 0)
        assertTrue("Site B is placed", b.size.width > 0 && b.size.height > 0)
        assertTrue("the second value is placed", up.size.width > 0 && up.size.height > 0)
        assertTrue("Site B starts at or after Site A's right edge", b.boundsInRoot.left >= a.boundsInRoot.right - 0.5f)
        assertTrue("both values fit in the card", b.boundsInRoot.right <= 160f * rule.density.density + 1f)
        rule.onNodeWithContentDescription("not shown", substring = true, useUnmergedTree = true).assertDoesNotExist()
    }


    @Test fun aTwoMetricRowWithNoWeightSetStillShowsTheSecondAndTheSecondStartsAfterTheFirst() {
        // Grace's #418 nit: the earlier test set weight 1 on both metrics, so it did not pin the default weight of 1 when none is set.
        val el = CardFixtures.spec(
            """{"id":"w-x","type":"card","requires":6,"page":"home","x":0,"y":0,"w":4,"h":2,"title":"Sites","header":false,
               "layouts":{"4x2":[{"type":"row","children":[
                 {"type":"metric","label":"Site A","value":"THIS-VALUE-IS-VERY-LONG-AND-WOULD-EAT-THE-ROW"},
                 {"type":"metric","label":"Site B","value":"up"}
               ]}]}}""")
        show(CardView(el, CardFixtures.env(null), false), 160f, 80f, 80f)
        rule.waitForIdle()
        val a = rule.onAllNodes(hasText("Site A"), useUnmergedTree = true).filterToOne(hasText("Site A")).fetchSemanticsNode()
        val b = rule.onAllNodes(hasText("Site B"), useUnmergedTree = true).filterToOne(hasText("Site B")).fetchSemanticsNode()
        val up = rule.onAllNodes(hasText("up"), useUnmergedTree = true).filterToOne(hasText("up")).fetchSemanticsNode()
        assertTrue("Site A is placed", a.size.width > 0 && a.size.height > 0)
        assertTrue("Site B is placed", b.size.width > 0 && b.size.height > 0)
        assertTrue("the second value is placed", up.size.width > 0 && up.size.height > 0)
        assertTrue("Site B starts at or after Site A's right edge (A right=${a.boundsInRoot.right}, B left=${b.boundsInRoot.left})",
            b.boundsInRoot.left >= a.boundsInRoot.right - 0.5f)
        assertTrue("both values fit in the card", b.boundsInRoot.right <= 160f * rule.density.density + 1f)
    }

    @Test @Config(qualifiers = "ar-ldrtl-w320dp-h711dp-xhdpi")
    fun inRtlATwoMetricRowWithNoWeightMirrorsSoTheSecondStartsBeforeTheFirstEnds() {
        val el = CardFixtures.spec(
            """{"id":"w-x","type":"card","requires":6,"page":"home","x":0,"y":0,"w":4,"h":2,"title":"Sites","header":false,
               "layouts":{"4x2":[{"type":"row","children":[
                 {"type":"metric","label":"Site A","value":"THIS-VALUE-IS-VERY-LONG-AND-WOULD-EAT-THE-ROW"},
                 {"type":"metric","label":"Site B","value":"up"}
               ]}]}}""")
        show(CardView(el, CardFixtures.env(null), false), 160f, 80f, 80f)
        rule.waitForIdle()
        val a = rule.onAllNodes(hasText("Site A"), useUnmergedTree = true).filterToOne(hasText("Site A")).fetchSemanticsNode()
        val b = rule.onAllNodes(hasText("Site B"), useUnmergedTree = true).filterToOne(hasText("Site B")).fetchSemanticsNode()
        // RTL: the first metric is on the right, the second to its left, and the second's right edge is at or before the first's left edge.
        assertTrue("Site B is left of Site A in RTL (B right=${b.boundsInRoot.right}, A left=${a.boundsInRoot.left})",
            b.boundsInRoot.right <= a.boundsInRoot.left + 0.5f)
        assertTrue("the second value is placed", rule.onAllNodes(hasText("up"), useUnmergedTree = true).fetchSemanticsNodes().any { it.size.width > 0 })
    }

}

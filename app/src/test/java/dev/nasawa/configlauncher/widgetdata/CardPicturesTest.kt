package dev.nasawa.configlauncher.widgetdata

import dev.nasawa.configlauncher.card.CardLayers
import dev.nasawa.configlauncher.config.Bindings
import dev.nasawa.configlauncher.config.Card
import dev.nasawa.configlauncher.consent.ConsentStore
import dev.nasawa.configlauncher.store.ConfigEngine
import dev.nasawa.configlauncher.store.LastGoodStore
import dev.nasawa.configlauncher.store.LocalFileSource
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale

/**
 * #363 RW-3 (reflow-widgets.md §4.4–§4.6): a card's pictures folder and its data file. JVM only: path, size, template,
 * ignore and last-good rules; the decode itself is in CardPictureCacheTest. Time is a pinned clock, never the real one.
 */
class CardPicturesTest {
    @get:Rule val tmp = TemporaryFolder()

    // ---- pure rules

    @Test fun probeReadsPngJpegAndWebpHeaders() {
        assertEquals(CardPictureFiles.Probe.Ok(CardPictureFiles.Format.Png, 300, 200), CardPictureFiles.probe(TestImages.png(300, 200)))
        assertEquals(CardPictureFiles.Probe.Ok(CardPictureFiles.Format.Jpeg, 640, 480), CardPictureFiles.probe(TestImages.jpeg(640, 480)))
        assertEquals(CardPictureFiles.Probe.Ok(CardPictureFiles.Format.Webp, 512, 256), CardPictureFiles.probe(TestImages.webp(512, 256)))
        assertEquals(CardPictureFiles.Probe.Ok(CardPictureFiles.Format.Webp, 2048, 7), CardPictureFiles.probe(TestImages.webpLossless(2048, 7)))
        assertEquals(CardPictureFiles.Probe.Ok(CardPictureFiles.Format.Webp, 1000, 900), CardPictureFiles.probe(TestImages.webpExtended(1000, 900, animated = false)))
    }

    @Test fun probeRefusesWhatCannotBeShown() {
        fun bad(b: ByteArray) = CardPictureFiles.probe(b) is CardPictureFiles.Probe.Bad
        assertTrue("SVG", bad(TestImages.SVG))
        assertTrue("GIF", bad(TestImages.GIF))
        assertTrue("empty", bad(ByteArray(0)))
        assertTrue("an HTML page named .png", bad("<html>".toByteArray()))
        assertTrue("APNG", bad(TestImages.png(10, 10, animated = true)))
        assertTrue("animated WebP", bad(TestImages.webpExtended(10, 10, animated = true)))
        assertTrue("4000 px", bad(TestImages.png(4000, 100)))
        assertTrue("4000 px tall", bad(TestImages.jpeg(100, 4000)))
        assertTrue("one over ${CardPictureFiles.MAX_SIDE} px", bad(TestImages.webp(CardPictureFiles.MAX_SIDE + 1, 10)))
        assertFalse("exactly ${CardPictureFiles.MAX_SIDE} px is accepted", bad(TestImages.png(CardPictureFiles.MAX_SIDE, CardPictureFiles.MAX_SIDE)))
        assertFalse("exactly ${CardPictureFiles.MAX_SIDE} px tall", bad(TestImages.jpeg(10, CardPictureFiles.MAX_SIDE)))
        val exact = run {
            val base = TestImages.png(10, 10, pad = 0)
            TestImages.png(10, 10, pad = CardPictureFiles.MAX_BYTES - base.size)
        }
        assertEquals("fixture is exactly the cap", CardPictureFiles.MAX_BYTES, exact.size)
        assertFalse("exactly ${CardPictureFiles.MAX_BYTES} bytes is accepted", bad(exact))
        assertTrue("one byte over the cap", bad(exact + byteArrayOf(0)))
        assertTrue("cut short", bad(TestImages.png(10, 10).copyOf(15)))
        assertTrue("zero pixels", bad(TestImages.png(0, 10)))
        // A huge PNG chunk length must be Probe.Bad (not an exception, not retried every poll).
        assertTrue("chunk overflow", bad(TestImages.pngChunkOverflow()))
        CardPictureFiles.probe(TestImages.pngChunkOverflow()) // must not throw
    }

    // Grace #379 review 6099777057: each end-of-file rule has its own test.
    @Test fun aJpegWithNoEoiIsRefused() {
        val whole = TestImages.jpeg(10, 10)
        assertTrue(CardPictureFiles.probe(whole) is CardPictureFiles.Probe.Ok)
        val noEoi = whole.copyOf(whole.size - 2) // the FF D9 is the last two bytes
        assertTrue("no EOI", CardPictureFiles.probe(noEoi) is CardPictureFiles.Probe.Bad)
        assertFalse(CardPictureFiles.complete(noEoi))
    }

    @Test fun aPngCutExactlyAtAChunkBoundaryWithNoIendIsRefused() {
        val whole = TestImages.png(10, 10)
        assertTrue(CardPictureFiles.probe(whole) is CardPictureFiles.Probe.Ok)
        val noIend = whole.copyOf(whole.size - 12) // the IEND chunk is 12 bytes: length, type, CRC
        assertEquals("cut right after the last whole chunk", "IDAT", String(noIend, noIend.size - 8, 4)) // length, type, CRC
        assertTrue("no IEND", CardPictureFiles.probe(noIend) is CardPictureFiles.Probe.Bad)
        assertFalse(CardPictureFiles.complete(noIend))
    }

    @Test fun aWebpMustMatchItsRiffSizeExactly() {
        val whole = TestImages.webp(10, 10)
        assertTrue(CardPictureFiles.probe(whole) is CardPictureFiles.Probe.Ok)
        assertTrue("one byte short", CardPictureFiles.probe(whole.copyOf(whole.size - 1)) is CardPictureFiles.Probe.Bad)
        assertTrue("a byte past the declared size", CardPictureFiles.probe(whole + byteArrayOf(0)) is CardPictureFiles.Probe.Bad)
        assertFalse(CardPictureFiles.complete(whole + byteArrayOf(0)))
    }

    @Test fun nameRules() {
        for (ok in listOf("status-ok.webp", "status-idle.webp", "sticker.webp", "sticker-idle.webp", "sticker-brain_full.webp", "a.PNG", "a.b.jpeg", "x-1.jpg")) assertTrue(ok, CardPictureFiles.legal(ok))
        val bad = listOf(".sticker.webp", ".hidden.png", "sticker.webp.tmp", "sticker.png.part", "../x.png", "a/b.png", "a\\b.png", "..png", "x..y.png",
            "sticker-—.webp", "sticker-.svg", "sticker.gif", "sticker", "", " sticker.png", "a".repeat(77) + ".png")
        for (b in bad) assertFalse("'$b'", CardPictureFiles.legal(b))
        assertTrue(CardPictureFiles.legal("a".repeat(76) + ".png")) // 80 characters
        for (n in listOf(".x.webp.tmp", "x.webp.tmp", "x.part", ".DS_Store")) assertTrue(n, CardPictureFiles.ignored(n))
        assertFalse(CardPictureFiles.ignored("x.webp"))
        assertEquals("widgets-data/w-usage", CardPictureFiles.dir("w-usage"))
        assertNull(CardPictureFiles.dir("../w-usage")); assertNull(CardPictureFiles.dir("w/usage")); assertNull(CardPictureFiles.dir(".."))
        assertFalse(CardPictureFiles.legal("\u017Fticker.png"))
        assertFalse(CardPictureFiles.legal("sticker.pn\u212A"))
    }

    // ---- the engine: listing, checks, warnings

    private fun doc(vararg cards: String) =
        """{"schemaVersion":1,"grid":{"columns":4,"rows":6},"pages":[{"id":"home","items":[]}],"elements":[${cards.joinToString(",")}]}"""
    private val usageLayers = """"layers":[{"kind":"picture","src":"sticker-{data:state}.webp","default":"sticker-idle.webp","fit":"fixed","width":0.5,"scrim":"none"},{"kind":"content"}],"""
    private fun card(id: String = "w-usage", layers: String = usageLayers, y: Int = 0) =
        """{"id":"$id","type":"card","requires":6,"page":"home","x":0,"y":$y,"w":2,"h":2,"title":"Example Co",$layers"capabilities":[{"kind":"data.file"}],"layouts":{"2x2":[{"type":"text","text":"{data:state}"}]}}"""

    private class Env(val dir: File, val cards: File, val e: ConfigEngine, val now: LongArray) {
        val pics = File(dir, ".configlauncher/widgets-data")
        fun data(id: String, s: String?) {
            val f = File(pics, "$id.json")
            if (s == null) f.delete() else { f.parentFile.mkdirs(); f.writeText(s) }
        }
        fun pic(id: String, name: String, bytes: ByteArray?) {
            val f = File(pics, "$id/$name")
            if (bytes == null) f.delete() else { f.parentFile.mkdirs(); f.writeBytes(bytes) }
        }
        fun warnings() = Json.parseToJsonElement(File(dir, ".configlauncher/status.json").readText()).jsonObject["warnings"]!!.jsonArray.map { it.jsonPrimitive.content }
        suspend fun poll() = e.pollWidgets(force = true)
        /** The file [CardLayers.pick] would show for this card, using the folders' can-show rule. */
        fun showing(id: String, src: String, default: String?, dataJson: String): String? {
            val data = (WidgetData.parse(dataJson.toByteArray()) as WidgetData.Parsed.Ok).data.root
            val env = Bindings.Env(Instant.EPOCH, ZoneOffset.UTC, Locale.ROOT, true, data = data)
            val files = e.pictureFolders.value[id]?.files?.keys ?: emptySet()
            return CardLayers.pick(src, default, env, { n -> n in files && !e.pictureIsBad(id, n) }, { n -> n in files })
        }
        /** A hash of every file under widgets-data/, to prove loading wrote nothing there. */
        fun tree(): Map<String, String> = pics.walkTopDown().filter { it.isFile }.associate {
            it.relativeTo(pics).path to MessageDigest.getInstance("SHA-256").digest(it.readBytes()).joinToString("") { b -> "%02x".format(b) } + it.lastModified()
        }
    }

    private fun env(launcher: String, cards: File = tmp.newFolder("cards-${System.nanoTime()}"), asOf: ((Long) -> String)? = { "21:06" }): Env = runBlocking {
        val dir = tmp.newFolder()
        val src = LocalFileSource(dir); src.file.writeText(launcher)
        val now = longArrayOf(1_000_000)
        val e = ConfigEngine(src, LastGoodStore(tmp.newFolder()), 0, clock = { now[0] }, consent = ConsentStore(tmp.newFolder()), cardsDir = cards, asOfText = asOf)
        e.poll(force = true)
        Env(dir, cards, e, now)
    }

    private val idle = """{"updatedAt":"2026-11-27T21:06:00-07:00","state":"idle"}"""
    private val busy = """{"updatedAt":"2026-11-27T21:06:00-07:00","state":"busy"}"""

    @Test fun listsOnlyItsOwnFolderAndLegalNames() = runBlocking {
        val v = env(doc(card(), card(id = "w-other", y = 2)))
        v.data("w-usage", idle)
        v.pic("w-usage", "sticker-idle.webp", TestImages.webp(64, 64))
        v.pic("w-usage", ".sticker-idle.webp.tmp", TestImages.webp(64, 64))
        v.pic("w-usage", "sticker-busy.webp.tmp", TestImages.webp(64, 64))
        v.pic("w-usage", "sticker-x.webp.part", TestImages.webp(64, 64))
        v.pic("w-usage", ".hidden.png", TestImages.png(8, 8))
        v.pic("w-usage", "notes.txt", "hi".toByteArray())
        v.pic("w-other", "theirs.png", TestImages.png(8, 8))
        v.poll()
        assertEquals(setOf("sticker-idle.webp"), v.e.pictureFolders.value["w-usage"]!!.files.keys)
        assertEquals(setOf("theirs.png"), v.e.pictureFolders.value["w-other"]!!.files.keys)
        // A card can only ask for a name in its own folder: another card's file isn't readable through it.
        assertEquals(CardPictureFolders.Read.Gone, v.e.readPicture("w-usage", "theirs.png"))
        assertEquals(CardPictureFolders.Read.Gone, v.e.readPicture("w-usage", "../w-other/theirs.png"))
        assertEquals(CardPictureFolders.Read.Gone, v.e.readPicture("w-usage", ".sticker-idle.webp.tmp"))
        assertEquals(CardPictureFolders.Read.Gone, v.e.readPicture("../w-usage", "sticker-idle.webp"))
        assertTrue(v.e.readPicture("w-usage", "sticker-idle.webp") is CardPictureFolders.Read.Ok)
    }

    @Test fun symlinksAreNeverFollowed() = runBlocking {
        val v = env(doc(card(), card(id = "w-other", y = 2)))
        v.data("w-usage", idle)
        v.pic("w-other", "theirs.png", TestImages.png(8, 8))
        val secret = File(tmp.newFolder(), "secret.png").also { it.writeBytes(TestImages.png(8, 8)) }
        File(v.pics, "w-usage").mkdirs()
        Files.createSymbolicLink(File(v.pics, "w-usage/sticker-idle.webp").toPath(), secret.toPath()) // a file link out of the folder
        Files.createSymbolicLink(File(v.pics, "w-usage/sticker-busy.webp").toPath(), File(v.pics, "w-other/theirs.png").toPath()) // into another card's
        v.poll()
        assertEquals(emptySet<String>(), v.e.pictureFolders.value["w-usage"]!!.files.keys)
        // A folder link is refused too: w-linked → w-other.
        val v2 = env(doc(card(id = "w-linked")))
        v2.pic("w-other", "theirs.png", TestImages.png(8, 8))
        Files.createSymbolicLink(File(v2.pics, "w-linked").toPath(), File(v2.pics, "w-other").toPath())
        v2.poll()
        assertEquals(emptySet<String>(), v2.e.pictureFolders.value["w-linked"]!!.files.keys)
        assertEquals(CardPictureFolders.Read.Gone, v2.e.readPicture("w-linked", "theirs.png"))
    }

    private val missingSrc = """"layers":[{"kind":"picture","src":"status-ok.webp","default":"status-idle.webp","scrim":"none"},{"kind":"content"}],"""

    @Test fun staticLoadWarningsFromTheFolderListing() = runBlocking {
        val v = env(doc(card(layers = missingSrc)))
        v.poll()
        val w = v.warnings()
        assertTrue(w.toString(), """elements[0].layers[0].src: "status-ok.webp" isn't in this card's pictures folder, so the layer was skipped.""" in w)
        assertTrue(w.toString(), """elements[0].layers[0].default: "status-idle.webp" isn't in this card's pictures folder, so the default picture was skipped.""" in w)
        v.pic("w-usage", "status-ok.webp", TestImages.webp(32, 32)); v.pic("w-usage", "status-idle.webp", TestImages.webp(32, 32))
        v.poll()
        assertTrue(v.warnings().toString(), v.warnings().none { "pictures folder" in it })
    }

    @Test fun aTemplateSrcIsNotWarnedAtLoadAndMissingTokenFallsBack() = runBlocking {
        val v = env(doc(card()))
        v.data("w-usage", """{"updatedAt":"2026-11-27T21:06:00-07:00"}""") // no `state`: the token is missing
        v.pic("w-usage", "sticker-idle.webp", TestImages.webp(64, 64))
        v.poll()
        assertTrue(v.warnings().toString(), v.warnings().none { "pictures folder" in it || "can't be shown" in it })
    }

    @Test fun aTemplateThatResolvesToAMissingOrInvalidNameWarnsOnceAndStaysSticky() = runBlocking {
        val noDefault = """"layers":[{"kind":"picture","src":"status-{data:state}.webp","scrim":"none"},{"kind":"content"}],"""
        val v = env(doc(card(layers = noDefault)))
        v.data("w-usage", """{"updatedAt":"2026-11-27T21:06:00-07:00","state":"ok"}""") // status-ok.webp isn't there
        v.poll()
        val missing = """elements[0].layers[0].src: "status-ok.webp" isn't in this card's pictures folder, so the layer was skipped. Add the file there or fix the name."""
        assertEquals(missing, dev.nasawa.configlauncher.config.Card.imageSrcMissingWarning("elements[0].layers[0]", "status-ok.webp", usedDefault = false))
        assertTrue(v.warnings().toString(), missing in v.warnings())
        assertEquals(1, v.warnings().count { "status-ok.webp" in it })
        v.poll() // sticky: the same one line, not a new event on each poll
        assertEquals(listOf(missing), v.warnings().filter { "layers[0].src" in it })
        v.pic("w-usage", "status-ok.webp", TestImages.webp(64, 64)); v.poll()
        assertTrue(v.warnings().toString(), v.warnings().none { "layers[0].src" in it })
    }

    @Test fun aTemplateThatResolvesToAMissingNameUsesDefaultAndWarns() = runBlocking {
        val layers = """"layers":[{"kind":"picture","src":"status-{data:state}.webp","default":"status-idle.webp","fit":"fixed","width":0.5,"scrim":"none"},{"kind":"content"}],"""
        val v = env(doc(card(layers = layers)))
        v.data("w-usage", """{"updatedAt":"2026-11-27T21:06:00-07:00","state":"ok"}""")
        v.pic("w-usage", "status-idle.webp", TestImages.webp(64, 64))
        v.poll()
        val line = """elements[0].layers[0].src: "status-ok.webp" isn't in this card's pictures folder, so the default picture was used. Add the file there or fix the name."""
        assertEquals(line, dev.nasawa.configlauncher.config.Card.imageSrcMissingWarning("elements[0].layers[0]", "status-ok.webp", usedDefault = true))
        assertTrue(v.warnings().toString(), line in v.warnings())
        v.poll()
        assertEquals(listOf(line), v.warnings().filter { "layers[0].src" in it })
        v.pic("w-usage", "status-ok.webp", TestImages.webp(64, 64)); v.poll()
        assertTrue(v.warnings().toString(), v.warnings().none { "layers[0].src" in it })
    }

    @Test fun aTemplateThatResolvesToAnInvalidNameWarns() = runBlocking {
        // status{data:state}.webp with state " ok" resolves to the invalid name "status ok.webp" (a space).
        val layers = """"layers":[{"kind":"picture","src":"status{data:state}.webp","default":"status-idle.webp","fit":"fixed","width":0.5,"scrim":"none"},{"kind":"content"}],"""
        val v = env(doc(card(layers = layers)))
        v.data("w-usage", """{"updatedAt":"2026-11-27T21:06:00-07:00","state":" ok"}""")
        v.pic("w-usage", "status-idle.webp", TestImages.webp(64, 64))
        v.poll()
        val line = """elements[0].layers[0].src: "status ok.webp" isn't a valid picture file name, so the default picture was used. Use up to 80 ASCII letters, numbers, dashes, underscores and dots (never two dots in a row), starting with a letter or number."""
        assertEquals(line, dev.nasawa.configlauncher.config.Card.imageSrcInvalidWarning("elements[0].layers[0]", "status ok.webp", usedDefault = true))
        assertTrue(v.warnings().toString(), line in v.warnings())
        v.poll()
        assertEquals(listOf(line), v.warnings().filter { "valid picture file name" in it })
        // Skip variant: same invalid name, no default.
        val noDef = """"layers":[{"kind":"picture","src":"status{data:state}.webp","scrim":"none"},{"kind":"content"}],"""
        val v2 = env(doc(card(layers = noDef)))
        v2.data("w-usage", """{"updatedAt":"2026-11-27T21:06:00-07:00","state":" ok"}""")
        v2.poll()
        val skipped = """elements[0].layers[0].src: "status ok.webp" isn't a valid picture file name, so the layer was skipped. Use up to 80 ASCII letters, numbers, dashes, underscores and dots (never two dots in a row), starting with a letter or number."""
        assertEquals(skipped, dev.nasawa.configlauncher.config.Card.imageSrcInvalidWarning("elements[0].layers[0]", "status ok.webp", usedDefault = false))
        assertTrue(v2.warnings().toString(), skipped in v2.warnings())
        // A typo'd name that is legal but missing uses the folder sentence, not the invalid-name one.
        val typoLayers = """"layers":[{"kind":"picture","src":"status-{data:state}.webp","default":"status-idle.webp","fit":"fixed","width":0.5,"scrim":"none"},{"kind":"content"}],"""
        val v3 = env(doc(card(layers = typoLayers)))
        v3.data("w-usage", """{"updatedAt":"2026-11-27T21:06:00-07:00","state":"ok"}""")
        v3.pic("w-usage", "status-idle.webp", TestImages.webp(64, 64))
        v3.poll()
        val typo = """elements[0].layers[0].src: "status-ok.webp" isn't in this card's pictures folder, so the default picture was used. Add the file there or fix the name."""
        assertTrue(v3.warnings().toString(), typo in v3.warnings())
        assertTrue(v3.warnings().none { "valid picture file name" in it })
    }

    @Test fun aMissingTokenOrUnreadDataFileDoesNotWarnOnTheTemplate() = runBlocking {
        val v = env(doc(card()))
        v.pic("w-usage", "sticker-idle.webp", TestImages.webp(64, 64))
        v.poll() // no data file yet
        assertTrue("no data yet: ${v.warnings()}", v.warnings().none { "layers[0].src" in it })
        v.data("w-usage", """{"updatedAt":"2026-11-27T21:06:00-07:00"}""") // state is missing
        v.poll()
        assertTrue("missing token: ${v.warnings()}", v.warnings().none { "layers[0].src" in it || "can't be shown" in it })
        v.data("w-usage", """{"updatedAt":"2026-11-27T21:06:00-07:00","state":null}""")
        v.poll()
        assertTrue("null token: ${v.warnings()}", v.warnings().none { "layers[0].src" in it })
    }

    @Test fun warnImageBadForBigWrongFormatAndOversizedFiles() = runBlocking {
        val v = env(doc(card(layers = """"layers":[{"kind":"picture","src":"status-ok.webp","scrim":"none"},{"kind":"content"}],""")))
        val bad = """elements[0].layers[0]: "status-ok.webp" can't be shown (too big, damaged, animated, or not a PNG, JPEG or WebP), so the layer was skipped. Check the file, or replace it with a still PNG, JPEG or WebP."""
        for ((what, bytes) in listOf("5 MiB" to TestImages.webp(10, 10, pad = 5 shl 20), "4000 px" to TestImages.webp(4000, 100),
            "an SVG named .webp" to TestImages.SVG, "a GIF" to TestImages.GIF, "an empty file" to ByteArray(0))) {
            v.pic("w-usage", "status-ok.webp", bytes); v.poll()
            assertTrue("$what: ${v.warnings()}", bad in v.warnings())
        }
        v.pic("w-usage", "status-ok.webp", TestImages.webp(2048, 2048)); v.poll()
        assertFalse(v.warnings().toString(), bad in v.warnings())
        for ((n, b) in listOf("a.png" to TestImages.png(100, 100), "a.jpg" to TestImages.jpeg(100, 100), "a.webp" to TestImages.webp(100, 100)))
            v.pic("w-usage", n, b)
        v.poll()
        for (n in listOf("a.png", "a.jpg", "a.webp")) assertTrue(n, v.e.readPicture("w-usage", n) is CardPictureFolders.Read.Ok)
    }

    @Test fun onlyThePictureShowingIsChecked() = runBlocking {
        val v = env(doc(card()))
        v.data("w-usage", idle)
        v.pic("w-usage", "sticker-idle.webp", TestImages.webp(64, 64))
        v.pic("w-usage", "sticker-busy.webp", TestImages.SVG) // bad, but state is idle
        v.poll()
        assertTrue(v.warnings().toString(), v.warnings().none { "can't be shown" in it })
        // state idle → busy swaps the sticker: busy is in the folder but can't be decoded; default idle can be shown.
        v.data("w-usage", busy); v.poll()
        val usedDefault = Card.imageSrcDecodeWarning("elements[0].layers[0]", "sticker-busy.webp", usedDefault = true)
        assertEquals("""elements[0].layers[0].src: "sticker-busy.webp" can't be shown (too big, damaged, animated, or not a PNG, JPEG or WebP), so the default picture was used. Check the file, or replace it with a still PNG, JPEG or WebP.""", usedDefault)
        assertTrue(v.warnings().toString(), usedDefault in v.warnings())
        assertTrue(v.warnings().none { "sticker-busy.webp" in it && "layer was skipped" in it })
        assertTrue(v.warnings().none { "last good picture is kept" in it })
        assertEquals("sticker-idle.webp", v.showing("w-usage", "sticker-{data:state}.webp", "sticker-idle.webp", busy))
        // The agent replaces it with a real picture: the warning goes, and pick shows busy.
        v.pic("w-usage", "sticker-busy.webp", TestImages.webp(64, 64)); v.poll()
        assertTrue(v.warnings().toString(), v.warnings().none { "can't be shown" in it })
        assertEquals("sticker-busy.webp", v.showing("w-usage", "sticker-{data:state}.webp", "sticker-idle.webp", busy))
    }

    @Test fun templateMapsTheValueToTheExactName() {
        val data = (WidgetData.parse("""{"state":"brain_full"}""".toByteArray()) as WidgetData.Parsed.Ok).data.root
        val env = Bindings.Env(Instant.EPOCH, ZoneOffset.UTC, Locale.ROOT, true, data = data)
        val files = setOf("sticker-idle.webp", "sticker-brain_full.webp")
        assertEquals("sticker-brain_full.webp", dev.nasawa.configlauncher.card.CardLayers.pick("sticker-{data:state}.webp", "sticker-idle.webp", env, { it in files }))
        // A value that makes a bad name (a path, `..`, a leading dot) is invalid: default, else skipped.
        for (v in listOf("../x", "a/b", "x..y", "x y")) {
            val d = (WidgetData.parse("""{"state":"$v"}""".toByteArray()) as WidgetData.Parsed.Ok).data.root
            val e = Bindings.Env(Instant.EPOCH, ZoneOffset.UTC, Locale.ROOT, true, data = d)
            assertEquals(v, "sticker-idle.webp", dev.nasawa.configlauncher.card.CardLayers.pick("sticker-{data:state}.webp", "sticker-idle.webp", e, { true }))
            assertNull(v, dev.nasawa.configlauncher.card.CardLayers.pick("sticker-{data:state}.webp", null, e, { true }))
        }
        // A leading dot only happens when the token starts the name.
        val dot = Bindings.Env(Instant.EPOCH, ZoneOffset.UTC, Locale.ROOT, true, data = (WidgetData.parse("""{"state":".hidden.png"}""".toByteArray()) as WidgetData.Parsed.Ok).data.root)
        assertNull(dev.nasawa.configlauncher.card.CardLayers.pick("{data:state}", null, dot, { true }))
    }

    @Test fun aBadWriteOverAGoodPictureWarnsThatLastGoodIsKeptAndStaysSticky() = runBlocking {
        val layers = """"layers":[{"kind":"picture","src":"status-{data:state}.webp","scrim":"none"},{"kind":"content"}],"""
        val v = env(doc(card(layers = layers)))
        v.data("w-usage", """{"updatedAt":"2026-11-27T21:06:00-07:00","state":"ok"}""")
        v.pic("w-usage", "status-ok.webp", TestImages.webp(64, 64)); v.poll()
        v.e.pictureDecoded("w-usage", "status-ok.webp", v.e.pictureFolders.value["w-usage"]!!.files["status-ok.webp"]!!.key, ok = true, hadLastGood = true)
        v.pic("w-usage", "status-ok.webp", ByteArray(200)) // mid-sync garbage under the real name
        v.poll()
        val kept = """elements[0].layers[0]: "status-ok.webp" can't be shown (too big, damaged, animated, or not a PNG, JPEG or WebP), so the last good picture is kept. Check the file, or replace it with a still PNG, JPEG or WebP."""
        assertEquals(kept, dev.nasawa.configlauncher.config.Card.imageKeptWarning("elements[0].layers[0]", "status-ok.webp"))
        assertTrue(v.warnings().toString(), kept in v.warnings())
        assertTrue(v.warnings().none { "so the layer was skipped" in it })
        v.poll() // sticky
        assertEquals(listOf(kept), v.warnings().filter { "status-ok.webp" in it && "can't be shown" in it })
        // A later good write (different size, so the listing key changes) clears it.
        v.now[0] += 2_000
        v.pic("w-usage", "status-ok.webp", TestImages.webp(32, 32)); v.poll()
        val goodKey = v.e.pictureFolders.value["w-usage"]!!.files["status-ok.webp"]!!.key
        v.e.pictureDecoded("w-usage", "status-ok.webp", goodKey, ok = true, hadLastGood = true)
        assertTrue(v.warnings().toString(), v.warnings().none { "last good picture is kept" in it })
        // A different file that never decoded is warn_image_src (template src), not kept and not warn_image_bad.
        v.data("w-usage", """{"updatedAt":"2026-11-27T21:06:00-07:00","state":"off"}""")
        v.pic("w-usage", "status-off.webp", TestImages.SVG); v.poll()
        val info = v.e.pictureFolders.value["w-usage"]!!.files["status-off.webp"]!!
        v.e.pictureDecoded("w-usage", "status-off.webp", info.key, ok = false, hadLastGood = false)
        val skipped = Card.imageSrcDecodeWarning("elements[0].layers[0]", "status-off.webp", usedDefault = false)
        assertTrue(v.warnings().toString(), skipped in v.warnings())
        assertTrue(v.warnings().none { "status-off.webp" in it && !it.contains(".src:") })
        assertTrue(v.warnings().none { "status-off.webp" in it && "last good picture is kept" in it })
    }

    @Test fun everGoodAloneSelectsKeptOnADecodeFailure() = runBlocking {
        val v = env(doc(card(layers = """"layers":[{"kind":"picture","src":"status-ok.webp","scrim":"none"},{"kind":"content"}],""")))
        v.pic("w-usage", "status-ok.webp", TestImages.webp(64, 64)); v.poll()
        val key = v.e.pictureFolders.value["w-usage"]!!.files["status-ok.webp"]!!.key
        v.e.pictureDecoded("w-usage", "status-ok.webp", key, ok = true, hadLastGood = true)
        // The cache says it has nothing to keep (hadLastGood = false), but this file did decode once: kept, not skipped.
        v.e.pictureDecoded("w-usage", "status-ok.webp", key, ok = false, hadLastGood = false)
        assertEquals(listOf(Card.imageKeptWarning("elements[0].layers[0]", "status-ok.webp")), v.warnings().filter { "status-ok.webp" in it })
    }

    @Test fun aLaterAnimatedWriteOverAGoodPictureTakesTheKeptPath() = runBlocking {
        val v = env(doc(card(layers = """"layers":[{"kind":"picture","src":"status-ok.webp","scrim":"none"},{"kind":"content"}],""")))
        // Each write has its own size, so the listing key changes whatever the file system's time resolution is.
        v.pic("w-usage", "status-ok.webp", TestImages.webp(64, 64, pad = 8)); v.poll()
        v.e.pictureDecoded("w-usage", "status-ok.webp", v.e.pictureFolders.value["w-usage"]!!.files["status-ok.webp"]!!.key, ok = true, hadLastGood = true)
        v.pic("w-usage", "status-ok.webp", TestImages.webpExtended(64, 64, animated = true)); v.poll()
        val kept = Card.imageKeptWarning("elements[0].layers[0]", "status-ok.webp")
        assertEquals(listOf(kept), v.warnings().filter { "status-ok.webp" in it })
        // An animated PNG is the same.
        v.pic("w-usage", "status-ok.webp", TestImages.png(64, 64, animated = true)); v.poll()
        assertEquals(listOf(kept), v.warnings().filter { "status-ok.webp" in it })
    }

    @Test fun hadLastGoodOnDecodeSelectsKeptRatherThanSkipped() = runBlocking {
        val v = env(doc(card(layers = """"layers":[{"kind":"picture","src":"status-ok.webp","scrim":"none"},{"kind":"content"}],""")))
        v.pic("w-usage", "status-ok.webp", TestImages.SVG); v.poll()
        val key = v.e.pictureFolders.value["w-usage"]!!.files["status-ok.webp"]!!.key
        // The header already marked it bad (skipped). Reporting a failure *with* last-good switches to kept.
        v.e.pictureDecoded("w-usage", "status-ok.webp", key, ok = false, hadLastGood = true)
        val kept = """elements[0].layers[0]: "status-ok.webp" can't be shown (too big, damaged, animated, or not a PNG, JPEG or WebP), so the last good picture is kept. Check the file, or replace it with a still PNG, JPEG or WebP."""
        assertTrue(v.warnings().toString(), kept in v.warnings())
        assertTrue(v.warnings().none { "status-ok.webp" in it && "layer was skipped" in it })
        v.e.pictureDecoded("w-usage", "status-ok.webp", key, ok = false, hadLastGood = false)
        val skipped = """elements[0].layers[0]: "status-ok.webp" can't be shown (too big, damaged, animated, or not a PNG, JPEG or WebP), so the layer was skipped. Check the file, or replace it with a still PNG, JPEG or WebP."""
        assertTrue(v.warnings().toString(), skipped in v.warnings())
        assertTrue(v.warnings().none { "last good picture is kept" in it })
    }


    private val stateSrc = "status-{data:state}.webp"
    private val stateDefault = "status-idle.webp"
    private val okData = """{"updatedAt":"2026-11-27T21:06:00-07:00","state":"ok"}"""
    private val stateLayers = """"layers":[{"kind":"picture","src":"status-{data:state}.webp","default":"status-idle.webp","scrim":"none"},{"kind":"content"}],"""

    @Test fun aTemplateSrcThatCannotBeDecodedUsesDefaultAndWarnsImageSrc() = runBlocking {
        val v = env(doc(card(layers = stateLayers)))
        v.data("w-usage", okData)
        v.pic("w-usage", "status-idle.webp", TestImages.webp(64, 64))
        val used = Card.imageSrcDecodeWarning("elements[0].layers[0]", "status-ok.webp", usedDefault = true)
        val cases = listOf(
            "wrong format" to TestImages.SVG,
            "corrupt" to TestImages.png(10, 10).copyOf(15),
            "over the cap" to ByteArray(CardPictureFiles.MAX_BYTES + 1),
        )
        for ((label, bytes) in cases) {
            v.pic("w-usage", "status-ok.webp", bytes); v.poll()
            assertTrue("$label: ${v.warnings()}", used in v.warnings())
            assertTrue(label, v.warnings().none { "layer was skipped" in it })
            assertEquals(label, "status-idle.webp", v.showing("w-usage", stateSrc, stateDefault, okData))
        }
        // Sticky: a second poll without a change keeps the same line.
        val once = v.warnings().filter { "status-ok.webp" in it && "can't be shown" in it }
        v.poll()
        assertEquals(once, v.warnings().filter { "status-ok.webp" in it && "can't be shown" in it })
        // Clears when the file is fixed.
        v.pic("w-usage", "status-ok.webp", TestImages.webp(64, 64)); v.poll()
        assertTrue(v.warnings().toString(), v.warnings().none { "can't be shown" in it })
        assertEquals("status-ok.webp", v.showing("w-usage", stateSrc, stateDefault, okData))
        // Clears when the layer moves on to a name that works, even if the previous file stays bad.
        v.pic("w-usage", "status-ok.webp", TestImages.SVG); v.poll()
        assertTrue(used in v.warnings())
        v.data("w-usage", """{"updatedAt":"2026-11-27T21:06:00-07:00","state":"idle"}"""); v.poll()
        assertTrue(v.warnings().toString(), v.warnings().none { "status-ok.webp" in it && "can't be shown" in it })
        assertEquals("status-idle.webp", v.showing("w-usage", stateSrc, stateDefault, """{"updatedAt":"2026-11-27T21:06:00-07:00","state":"idle"}"""))
    }

    @Test fun aTemplateSrcThatCannotBeDecodedSkipsWhenDefaultCannotBeShown() = runBlocking {
        val usedSkip = Card.imageSrcDecodeWarning("elements[0].layers[0]", "status-ok.webp", usedDefault = false)
        // Default is also unusable.
        val v = env(doc(card(layers = stateLayers)))
        v.data("w-usage", okData)
        v.pic("w-usage", "status-ok.webp", TestImages.SVG)
        v.pic("w-usage", "status-idle.webp", TestImages.GIF)
        v.poll()
        assertTrue(v.warnings().toString(), usedSkip in v.warnings())
        assertTrue(v.warnings().none { "default picture was used" in it })
        assertNull(v.showing("w-usage", stateSrc, stateDefault, okData))
        // Default is missing.
        v.pic("w-usage", "status-idle.webp", null); v.poll()
        assertTrue(v.warnings().toString(), usedSkip in v.warnings())
        assertTrue(v.warnings().none { "default picture was used" in it })
        assertNull(v.showing("w-usage", stateSrc, stateDefault, okData))
    }

    @Test fun aBadRewriteOfAShowingPictureKeepsLastGoodAndDoesNotFallBackToDefault() = runBlocking {
        val v = env(doc(card(layers = stateLayers)))
        v.data("w-usage", okData)
        v.pic("w-usage", "status-ok.webp", TestImages.webp(64, 64))
        v.pic("w-usage", "status-idle.webp", TestImages.webp(32, 32))
        v.poll()
        v.e.pictureDecoded("w-usage", "status-ok.webp", v.e.pictureFolders.value["w-usage"]!!.files["status-ok.webp"]!!.key, ok = true, hadLastGood = true)
        v.pic("w-usage", "status-ok.webp", TestImages.SVG); v.poll()
        val kept = """elements[0].layers[0]: "status-ok.webp" can't be shown (too big, damaged, animated, or not a PNG, JPEG or WebP), so the last good picture is kept. Check the file, or replace it with a still PNG, JPEG or WebP."""
        assertTrue(v.warnings().toString(), kept in v.warnings())
        assertTrue(v.warnings().none { "default picture was used" in it })
        assertTrue(v.warnings().none { "layer was skipped" in it })
        assertEquals("status-ok.webp", v.showing("w-usage", stateSrc, stateDefault, okData))
    }

    @Test fun aTemplateThatResolvesToTheDefaultsOwnNameAndCannotBeDecodedIsSkipped() = runBlocking {
        val v = env(doc(card(layers = stateLayers)))
        val idleData = """{"updatedAt":"2026-11-27T21:06:00-07:00","state":"idle"}"""
        v.data("w-usage", idleData)
        // The resolved name is the default's own name, and that file is not decodable: there is no other picture to use.
        v.pic("w-usage", "status-idle.webp", TestImages.SVG)
        v.poll()
        val skipped = Card.imageSrcDecodeWarning("elements[0].layers[0]", "status-idle.webp", usedDefault = false)
        assertTrue(v.warnings().toString(), skipped in v.warnings())
        assertTrue(v.warnings().toString(), v.warnings().none { "default picture was used" in it })
        assertNull(v.showing("w-usage", stateSrc, stateDefault, idleData))
        // The agent fixes the file: the line clears and the picture shows.
        v.pic("w-usage", "status-idle.webp", TestImages.webp(64, 64)); v.poll()
        assertTrue(v.warnings().toString(), v.warnings().none { "can't be shown" in it })
        assertEquals("status-idle.webp", v.showing("w-usage", stateSrc, stateDefault, idleData))
    }

    @Test fun aPartFileNeverTriggersTheDecodeWarning() = runBlocking {
        val v = env(doc(card(layers = stateLayers)))
        v.data("w-usage", okData)
        // Garbage in a .part beside a missing resolved name: only the missing-file sentence, never "can't be shown".
        v.pic("w-usage", "status-ok.webp.part", ByteArray(200))
        v.pic("w-usage", "status-idle.webp", TestImages.webp(64, 64))
        v.poll()
        assertTrue(v.warnings().toString(), v.warnings().none { "can't be shown" in it })
        assertTrue(v.warnings().toString(), v.warnings().any { "status-ok.webp" in it && "isn't in this card's pictures folder" in it })
        // And beside a good resolved file.
        v.pic("w-usage", "status-ok.webp", TestImages.webp(64, 64)); v.poll()
        assertTrue(v.warnings().toString(), v.warnings().none { "can't be shown" in it || "status-ok.webp" in it })
        assertEquals("status-ok.webp", v.showing("w-usage", stateSrc, stateDefault, okData))
        assertEquals(CardPictureFolders.Read.Gone, v.e.readPicture("w-usage", "status-ok.webp.part"))
    }

    @Test fun aFixedSrcThatCannotBeDecodedStaysOnWarnImageBadAndDoesNotFallBack() = runBlocking {
        val layers = """"layers":[{"kind":"picture","src":"status-ok.webp","default":"status-idle.webp","scrim":"none"},{"kind":"content"}],"""
        val v = env(doc(card(layers = layers)))
        v.pic("w-usage", "status-ok.webp", TestImages.SVG)
        v.pic("w-usage", "status-idle.webp", TestImages.webp(64, 64))
        v.poll()
        val skipped = Card.imageBadWarning("elements[0].layers[0]", "status-ok.webp")
        assertTrue(v.warnings().toString(), skipped in v.warnings())
        assertTrue(v.warnings().none { ".src:" in it && "can't be shown" in it })
        assertTrue(v.warnings().none { "default picture was used" in it })
        assertEquals("status-ok.webp", v.showing("w-usage", "status-ok.webp", "status-idle.webp", okData))
    }

    @Test fun loadingNeverWritesIntoTheFolder() = runBlocking {
        val v = env(doc(card()))
        v.data("w-usage", """{"updatedAt":"2026-11-27T21:06"""") // truncated
        v.data("w-usage", idle)
        v.pic("w-usage", "sticker-idle.webp", TestImages.webp(64, 64))
        v.pic("w-usage", "sticker-busy.webp", TestImages.SVG)
        File(v.pics, ".w-usage.json.tmp").writeText("""{"state":""")
        File(v.pics, "w-usage.json.tmp").writeText("""{"state":""")
        v.pic("w-usage", ".sticker-busy.webp.tmp", ByteArray(10))
        val before = v.tree()
        v.poll(); v.poll(); v.data("w-usage", busy)
        val during = v.tree().toMutableMap().also { it.remove("w-usage.json") }
        v.poll()
        v.e.readPicture("w-usage", "sticker-busy.webp"); v.e.readPicture("w-usage", "sticker-idle.webp")
        val after = v.tree().toMutableMap().also { it.remove("w-usage.json") }
        val b = before.toMutableMap().also { it.remove("w-usage.json") }
        assertEquals(b, during); assertEquals(b, after) // no file added, changed or removed by loading
    }

    // ---- the data file (§4.6)

    @Test fun halfWrittenTempsAreIgnoredAndLastGoodStaysWithOneWarning() = runBlocking {
        val cards = tmp.newFolder("cards-a")
        val v = env(doc(card()), cards)
        v.data("w-usage", idle); v.poll()
        val good = v.e.widgetData.value["w-usage"]!!
        assertFalse(good.problem)
        // The agent is mid-write: temps next to the data file. They are never read, so nothing changes.
        File(v.pics, "w-usage.json.tmp").writeText("""{"state":"bu""")
        File(v.pics, ".w-usage.json.tmp").writeText("""{"state":""")
        v.now[0] += 60_000; v.poll()
        val s = v.e.widgetData.value["w-usage"]!!
        assertFalse(s.problem); assertEquals(good.data, s.data)
        assertTrue(v.warnings().toString(), v.warnings().none { "data file" in it })
        // Mid-sync under the real name: empty, then truncated. Last good stays, with its as-of time, one line.
        for (bad in listOf("", """{"state":"bu""")) {
            v.data("w-usage", bad); v.poll()
            val b = v.e.widgetData.value["w-usage"]!!
            assertTrue(b.problem); assertEquals(good.data, b.data)
            val line = """elements[0]: the data file for widget "w-usage" couldn't be read, so the last good values are shown (as of 21:06). Check that the file exists and is valid JSON."""
            assertEquals(v.warnings().toString(), 1, v.warnings().count { "data file" in it })
            assertTrue(v.warnings().toString(), line in v.warnings())
        }
        // It parses again: the warning goes.
        v.data("w-usage", busy); v.poll()
        assertFalse(v.e.widgetData.value["w-usage"]!!.problem)
        assertTrue(v.warnings().toString(), v.warnings().none { "data file" in it })
        // The last good copy is private, never in the synced folder.
        assertTrue(File(cards, "w-usage.json").isFile)
        assertFalse(File(v.pics, "cards").exists())
    }

    @Test fun noLastGoodYetSaysSo() = runBlocking {
        val v = env(doc(card()))
        v.data("w-usage", """{"state":""")
        v.poll()
        assertNull(v.e.widgetData.value["w-usage"]!!.data)
        assertTrue(v.warnings().toString(), """elements[0]: the data file for widget "w-usage" couldn't be read, and there are no last good values yet, so values show — and progress bars stay empty until the file can be read. Check that the file exists and is valid JSON.""" in v.warnings())
    }

    @Test fun lastGoodSurvivesARestartAndIsNeverRepairedIntoTheFolder() = runBlocking {
        val cards = tmp.newFolder("cards-b")
        val first = env(doc(card()), cards)
        first.data("w-usage", idle); first.poll()
        assertTrue(File(cards, "w-usage.json").isFile)
        // A new process: the folder now holds a mid-sync file. The private copy answers.
        val dir = first.dir
        File(first.pics, "w-usage.json").writeText("""{"state":""")
        val before = first.tree()
        val src = LocalFileSource(dir)
        val e = ConfigEngine(src, LastGoodStore(tmp.newFolder()), 0, clock = { 2_000_000 }, consent = ConsentStore(tmp.newFolder()), cardsDir = cards, asOfText = { "21:06" })
        e.poll(force = true); e.pollWidgets(force = true)
        val s = e.widgetData.value["w-usage"]!!
        assertTrue(s.problem); assertEquals("idle", WidgetData.text(s.data!!.root, "state"))
        assertEquals(before, first.tree()) // the broken file is left exactly as the agent wrote it
    }

    @Test fun pictureBudgetWarningsUseTheExactSentencesAndAreRechecked() = runBlocking {
        val v = env(doc(card()))
        v.pic("w-usage", "sticker-idle.webp", TestImages.webp(64, 64))
        v.poll()
        assertTrue(v.warnings().toString(), v.warnings().none { "4 MiB" in it })
        val dropped = """elements[0].layers[0].picture: pictures go over the 4 MiB limit for decoded pictures, so this picture isn't shown. Use fewer or smaller pictures."""
        val coarse = """elements[0].layers[0].picture: pictures go over the 4 MiB limit for decoded pictures, so this picture is shown at lower resolution. Use fewer or smaller pictures."""
        assertEquals(dropped, CardPictureFiles.budgetWarning("elements[0]", 0, dropped = true))
        assertEquals(coarse, CardPictureFiles.budgetWarning("elements[0]", 0, dropped = false))
        v.e.setPictureBudgetNotes(listOf(CardPictureFiles.BudgetNote("w-usage", 0, dropped = true)))
        assertTrue(v.warnings().toString(), dropped in v.warnings())
        assertFalse(v.warnings().toString(), coarse in v.warnings())
        // Rechecked: a later layout load replaces the set (the dropped line goes, the coarser one arrives).
        v.e.setPictureBudgetNotes(listOf(CardPictureFiles.BudgetNote("w-usage", 0, dropped = false)))
        assertTrue(v.warnings().toString(), coarse in v.warnings())
        assertFalse(v.warnings().toString(), dropped in v.warnings())
        v.e.setPictureBudgetNotes(emptyList())
        assertTrue(v.warnings().toString(), v.warnings().none { "4 MiB" in it })
        // An unknown card id is ignored (the path comes from the loaded file).
        v.e.setPictureBudgetNotes(listOf(CardPictureFiles.BudgetNote("nope", 0, dropped = true)))
        assertTrue(v.warnings().toString(), v.warnings().none { "4 MiB" in it })
    }

    @Test fun retainDeletesOnlyThisStoresSnapshots() {
        val dir = tmp.newFolder("cards-retain")
        val store = CardSnapshotStore(dir)
        store.save("w-usage", """{"state":"idle"}""".toByteArray(), "h1")
        val notes = File(dir, "notes.txt").also { it.writeText("keep me") }
        val other = File(dir, "README").also { it.writeText("unrelated") }
        val leftoverTmp = File(dir, "w-gone.json.tmp").also { it.writeText("{}") }
        assertTrue(File(dir, "w-usage.json").isFile)
        store.retain(emptySet())
        assertFalse(File(dir, "w-usage.json").exists())
        assertFalse(leftoverTmp.exists())
        assertTrue("unrelated text left alone", notes.isFile)
        assertTrue("unrelated README left alone", other.isFile)
    }

    @Test fun sidecarRefusesDotDotInTheSubdir() {
        val dir = tmp.newFolder()
        val src = LocalFileSource(dir)
        src.file.writeText("{}")
        val pic = File(dir, ".configlauncher/widgets-data/w-1/a.png")
        pic.parentFile.mkdirs(); pic.writeBytes(TestImages.png(8, 8))
        assertNull(src.readSidecar("widgets-data/w-1/../w-1", "a.png", CardPictureFiles.MAX_BYTES))
        assertNull(src.sidecarStamp("widgets-data/w-1/../w-1", "a.png"))
        assertTrue(src.listSidecar("widgets-data/w-1/../w-1").isEmpty())
        assertNull(src.readSidecar("widgets-data/../widgets-data/w-1", "a.png", CardPictureFiles.MAX_BYTES))
        assertNull(src.readSidecar("widgets-data/w-1", "..", CardPictureFiles.MAX_BYTES))
        assertNotNull(src.readSidecar("widgets-data/w-1", "a.png", CardPictureFiles.MAX_BYTES))
    }

    @Test fun aPngChunkOverflowIsRememberedAsBadUntilTheFileChanges() = runBlocking {
        val v = env(doc(card(layers = """"layers":[{"kind":"picture","src":"status-ok.webp","scrim":"none"},{"kind":"content"}],""")))
        v.pic("w-usage", "status-ok.webp", TestImages.pngChunkOverflow()); v.poll()
        val bad = """elements[0].layers[0]: "status-ok.webp" can't be shown (too big, damaged, animated, or not a PNG, JPEG or WebP), so the layer was skipped. Check the file, or replace it with a still PNG, JPEG or WebP."""
        assertTrue(v.warnings().toString(), bad in v.warnings())
        v.poll(); v.poll()
        assertEquals(listOf(bad), v.warnings().filter { "status-ok.webp" in it })
        v.pic("w-usage", "status-ok.webp", TestImages.webp(32, 32)); v.poll()
        assertTrue(v.warnings().toString(), v.warnings().none { "can't be shown" in it })
    }

    @Test fun aCardThatIsGoneLosesItsPrivateCopy() = runBlocking {
        val cards = tmp.newFolder("cards-c")
        val v = env(doc(card()), cards)
        v.data("w-usage", idle); v.poll()
        assertTrue(File(cards, "w-usage.json").isFile)
        v.e.pollWidgets(force = true)
        // No targets (e.g. the card was removed): the private copy is deleted with it.
        WidgetDataReader(store = CardSnapshotStore(cards)).poll(LocalFileSource(v.dir), emptyList())
        assertFalse(File(cards, "w-usage.json").exists())
    }
}

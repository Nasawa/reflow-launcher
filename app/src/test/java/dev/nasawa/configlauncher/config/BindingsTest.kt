package dev.nasawa.configlauncher.config

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/** #361 RW-4: tokens, formatters, missing vs empty, ambient tokens. Clock/zone/locale are injected. */
class BindingsTest {
    private val zone = ZoneId.of("America/Denver")
    private val now = Instant.parse("2026-11-28T16:38:00Z") // 9:38 AM MST
    private fun env(
        data: String? = """{"ctx":79.43,"started_at":"2026-11-28T07:35:00-07:00","state":"idle","updatedAt":"2026-11-28T09:33:00-07:00","blank":"","gone":null}""",
        is24Hour: Boolean = false,
        battery: Int? = 80,
        charging: Boolean = false,
        full: Boolean = false,
        plugged: Boolean = false,
        nextAlarm: Instant? = Instant.parse("2026-11-28T18:00:00Z"),
        locale: Locale = Locale.US,
        instant: Instant = now,
        fetch: Map<String, JsonObject> = emptyMap(),
    ) = Bindings.Env(
        now = instant,
        zone = zone,
        locale = locale,
        is24Hour = is24Hour,
        data = data?.let { Json.parseToJsonElement(it).jsonObject },
        fetch = fetch,
        batteryPercent = battery,
        charging = charging,
        full = full,
        plugged = plugged,
        nextAlarm = nextAlarm,
    )

    private fun text(s: String, e: Bindings.Env = env()) = Bindings.expand(s, e).text
    private fun value(s: String, e: Bindings.Env = env()) = Bindings.expand(s, e)

    @Test fun checkAcceptsDataAndFetchAndRejectsUnknown() {
        assertNull(Bindings.check("{data:ctx}", "elements[0].text"))
        assertNull(Bindings.check("{fetch:usage.state}", "elements[0].text"))
        assertEquals(
            "elements[0].text: unknown token {foo}, so the last working layout is shown. Use {data:…}, {fetch:…}, {time}, {date}, {battery}, {batteryFraction}, {batteryState}, {nextAlarm} or {relative}.",
            Bindings.check("{foo}", "elements[0].text"),
        )
        assertEquals(
            "elements[0].text: {data:ctx|round|duration|time} has 3 formatters, so the last working layout is shown. A token can have at most 2.",
            Bindings.check("{data:ctx|round|duration|time}", "elements[0].text"),
        )
        assertEquals(
            "elements[0].text: the number after round in {data:ctx|round:11} isn't a whole number from 0 to 10, so the last working layout is shown. Write {…|round} or {…|round:1}.",
            Bindings.check("{data:ctx|round:11}", "elements[0].text"),
        )
        assertEquals(
            "elements[0].text: {relative:bad path!} isn't a data path, so the last working layout is shown. Write {relative} or {relative:updatedAt}.",
            Bindings.check("{relative:bad path!}", "elements[0].text"),
        )
        assertEquals(
            "elements[0].text: {battery:foo} doesn't take a path, so the last working layout is shown. Write {battery}.",
            Bindings.check("{battery:foo}", "elements[0].text"),
        )
    }

    @Test fun roundDefaultsToZeroAndKeepsOneDigit() {
        assertEquals("79", text("{data:ctx|round}"))
        assertEquals("79.4", text("{data:ctx|round:1}"))
        assertEquals("-3", text("{data:neg|round}", env("""{"neg":-2.5}""")))
        assertEquals(Bindings.MISSING, text("{data:missing|round}"))
        assertEquals(Bindings.MISSING, text("{data:state|round}")) // "idle" isn't a number
    }

    @Test fun durationAndSince() {
        assertEquals("9h 3m", Bindings.formatDuration(9 * 3600 + 3 * 60))
        assertEquals("3m 5s", Bindings.formatDuration(185))
        assertEquals("0s", Bindings.formatDuration(0))
        assertEquals("-1h", Bindings.formatDuration(-3600))
        // started_at 07:35 local, now 09:38 local → 2h 3m
        assertEquals("2h 3m", text("{data:started_at|since}"))
        assertEquals(Bindings.MISSING, text("{data:state|since}"))
        // #415: a timestamp later than the injected clock is 0s, not a negative age. formatDuration itself still prints a minus for a negative duration.
        assertEquals("0s", text("{data:started_at|since}", env(instant = Instant.parse("2026-11-28T14:34:35Z")))) // 25s before started_at
        assertEquals("0s", text("{data:started_at|since}", env(instant = Instant.parse("2026-11-28T14:35:00Z")))) // equal
        assertEquals("0s", text("{fetch:status.last_updated|since}", env(
            fetch = mapOf("status" to Json.parseToJsonElement("""{"last_updated":"2026-11-28T09:38:25-07:00"}""").jsonObject),
        )))
        // #417 / Grace #416: a large future skew is also 0s (the zero clamp, not a minus).
        assertEquals("0s", text("{data:started_at|since}", env(instant = Instant.parse("2025-11-28T14:35:00Z"))))
        assertEquals("-1h", Bindings.formatDuration(-3600))
    }

    @Test fun twoFormattersLeftToRight() {
        assertEquals("79", text("{data:ctx|round:1|round}"))
        assertEquals("1m 19s", text("{data:ctx|round|duration}"))
    }

    @Test fun missingPathVsEmptyStringVsDefault() {
        val missing = value("{data:missing}")
        assertEquals(Bindings.MISSING, missing.text)
        assertFalse(missing.empty)
        val def = value("{data:missing|default:offline}")
        assertEquals("offline", def.text)
        assertFalse(def.empty)
        val empty = value("{data:blank}")
        assertEquals("", empty.text)
        assertTrue(empty.empty)
        assertNull(empty.drawn())
        // default does not apply to a present empty string
        val emptyDef = value("{data:blank|default:offline}")
        assertTrue(emptyDef.empty)
        assertNull(emptyDef.drawn())
    }

    @Test fun batteryTokens() {
        assertEquals("80", text("{battery}"))
        assertEquals("0.8", text("{batteryFraction}"))
        assertEquals("", value("{batteryState}").text)
        assertTrue(value("{batteryState}").empty)
        assertEquals("charging", text("{batteryState}", env(charging = true)))
        assertEquals("full", text("{batteryState}", env(battery = 100, charging = true)))
        assertEquals("low", text("{batteryState}", env(battery = 15)))
        assertEquals("not charging", text("{batteryState}", env(plugged = true)))
        assertEquals("", value("{batteryState}").text) // unplugged and healthy: empty, not drawn
        assertTrue(value("{batteryState}").empty)
        assertEquals(Bindings.MISSING, text("{battery}", env(battery = null)))
        assertTrue(value("{nextAlarm}", env(nextAlarm = null)).empty)
        // Path-less ambient empty is "no value", so default still fills it (a present empty data string still does not).
        assertEquals("not charging", text("{batteryState|default:not charging}"))
        assertEquals("charging", text("{batteryState|default:not charging}", env(charging = true)))
        assertEquals("No alarm set", text("{nextAlarm|default:No alarm set}", env(nextAlarm = null)))
        // A summary of optional parts must not keep trailing or doubled commas when a token is empty.
        assertEquals("80 percent", text("{battery} percent, {batteryState}"))
        assertEquals("80 percent.", text("{battery} percent."))
        assertEquals("80 percent, not charging", text("{battery} percent, {batteryState}", env(plugged = true)))
        assertEquals("15 percent, low", text("{battery} percent, {batteryState}", env(battery = 15)))
        assertEquals("15 percent, low", text("{battery} percent, {batteryState}", env(battery = 15, plugged = true)))
        assertEquals("100 percent, full", text("{battery} percent, {batteryState}", env(battery = 100, charging = true, full = true)))
        val noAlarm = env(nextAlarm = null)
        assertEquals(text("{time}", noAlarm) + ", " + text("{date}", noAlarm), text("{time}, {date}, {nextAlarm}, {batteryState}", noAlarm))
        val chargingNoAlarm = env(charging = true, nextAlarm = null)
        assertEquals(text("{time}", chargingNoAlarm) + ", " + text("{date}", chargingNoAlarm) + ", charging", text("{time}, {date}, {nextAlarm}, {batteryState}", chargingNoAlarm))
    }

    @Test fun expandKeepsLiteralOnlyTextAndSeparatorsExceptBeforeAnEmptyToken() {
        // Literal-only texts are drawn as written; they are not treated as droppable separators.
        for (lit in listOf("...", ".", ",", ":", ";", " ")) {
            val v = value(lit)
            assertEquals(lit, v.text)
            assertFalse(v.empty)
        }
        // Trailing separator after a non-empty token stays.
        assertEquals("idle, ", text("{data:state}, "))
        // Separators in a name around an empty token stay.
        assertEquals("idle..webp", text("{data:state}.{data:blank}.webp"))
        assertEquals("a..webp", text("a.{data:blank}.webp"))
        // A held separator is kept when a non-separator literal follows an empty token.
        assertEquals("idle, , rest", text("{data:state}, {data:blank}, rest"))
        assertEquals("..webp", text("{data:blank}.{data:blank}.webp"))
        // A leading empty token must not flush a pending separator (no leading comma).
        val noAlarm = env(nextAlarm = null, charging = true)
        assertEquals("charging", text("{nextAlarm}, {batteryState}", noAlarm))
        assertEquals("charging, ", text("{nextAlarm}, {batteryState}, ", noAlarm))
        assertTrue(value("{nextAlarm}, ", noAlarm).empty)
    }

    @Test fun relativeJustNowAndMinutes() {
        assertEquals("5 minutes ago", text("{relative}", env()))
        assertEquals("just now", text("{relative}", env(data = """{"updatedAt":"2026-11-28T09:37:30-07:00"}""")))
        assertEquals("1 minute ago", text("{relative}", env(data = """{"updatedAt":"2026-11-28T09:37:00-07:00"}""")))
        assertEquals("2 hours ago", text("{relative}", env(data = """{"updatedAt":"2026-11-28T07:38:00-07:00"}""")))
        assertEquals("1 hour ago", text("{relative}", env(data = """{"updatedAt":"2026-11-28T08:38:00-07:00"}""")))
        assertEquals("1 day ago", text("{relative}", env(data = """{"updatedAt":"2026-11-27T09:38:00-07:00"}""")))
        assertEquals("2 days ago", text("{relative}", env(data = """{"updatedAt":"2026-11-26T09:38:00-07:00"}""")))
        assertEquals("1 minute from now", text("{relative}", env(data = """{"updatedAt":"2026-11-28T09:39:00-07:00"}""")))
        assertEquals("2 hours from now", text("{relative}", env(data = """{"updatedAt":"2026-11-28T11:38:00-07:00"}""")))
    }

    @Test fun time12And24HourAndInjectedClock() {
        assertEquals("9:38 AM", text("{time}", env(is24Hour = false)))
        assertEquals("9:38", text("{time}", env(is24Hour = true)))
        assertEquals("9:38 AM", text("{time:h:mm a}"))
        assertEquals("09:38", text("{time:HH:mm}", env(is24Hour = true)))
    }

    @Test fun timeFormatterOnATimestampAndDst() {
        // 2026-03-08 02:00 MST → 03:00 MDT in America/Denver. 10:00Z is 04:00 MDT.
        val spring = Instant.parse("2026-03-08T10:00:00Z")
        assertEquals("4:00 AM", text("{data:t|time:h:mm a}", env(data = """{"t":"2026-03-08T10:00:00Z"}""", instant = spring)))
        // the day before, 10:00Z is 03:00 MST
        assertEquals("3:00 AM", text("{data:t|time:h:mm a}", env(data = """{"t":"2026-03-07T10:00:00Z"}""")))
    }

    @Test fun fetchIsParseOnlyUnlessSnapshotProvided() {
        assertNull(Bindings.check("{fetch:usage.state|round:1}", "elements[0].text"))
        assertEquals(Bindings.MISSING, text("{fetch:usage.state}"))
        val snap = Json.parseToJsonElement("""{"state":79.4}""").jsonObject
        assertEquals("79.4", text("{fetch:usage.state}", env(fetch = mapOf("usage" to snap))))
    }

    // ---- #369 RW-9b: {fetch:source.path} against the scheduler's last good answers, by the same rules as {data:…} (reflow-widgets.md §4.3) ----

    private fun answers(vararg pairs: Pair<String, String>) = pairs.associate { (k, v) -> k to Json.parseToJsonElement(v) }
    private fun fetchEnv(vararg pairs: Pair<String, String>, level: Int = Elements.FL_FETCH) = env(fetch = Bindings.fetchEnv(answers(*pairs), level))

    @Test fun fetchEnvIsEmptyBelowLevelSeven() {
        val a = answers("usage" to """{"state":"idle"}""")
        assertEquals(emptyMap<String, JsonObject>(), Bindings.fetchEnv(a, Elements.FL_CARDS_READOUT))
        assertEquals(setOf("usage"), Bindings.fetchEnv(a).keys)                              // FEATURE_LEVEL is 7 since #370
        assertEquals(setOf("usage"), Bindings.fetchEnv(a, Elements.FL_FETCH).keys)
        assertEquals(Bindings.MISSING, text("{fetch:usage.state}", env(fetch = Bindings.fetchEnv(a, Elements.FL_CARDS_READOUT))))
        assertEquals(emptyMap<String, JsonObject>(), Bindings.fetchEnv(null, Elements.FL_FETCH))
    }

    @Test fun beforeTheFirstFetchEveryTokenIsAMissingPathAndTheDefaultApplies() {
        val none = fetchEnv()
        assertEquals(Bindings.MISSING, text("{fetch:usage.state}", none))
        assertEquals("unknown", text("{fetch:usage.state|default:unknown}", none))
        assertEquals(Bindings.MISSING, text("{fetch:usage.state|round:1}", none))
        assertTrue(value("{fetch:usage.state}", none).let { !it.empty && it.number == null })
    }

    @Test fun pathsReachObjectsAndIndexesAndEveryOtherShapeIsMissing() {
        val e = fetchEnv("usage" to """{"state":"idle","attributes":{"ctx":79.43,"list":[{"n":"a"},{"n":"b"}],"on":true,"off":false},"gone":null,"blank":"","obj":{"x":1},"arr":[1,2]}""")
        assertEquals("idle", text("{fetch:usage.state}", e))
        assertEquals("79", text("{fetch:usage.attributes.ctx|round}", e))
        assertEquals("79.4", text("{fetch:usage.attributes.ctx|round:1}", e))
        assertEquals("b", text("{fetch:usage.attributes.list[1].n}", e))
        assertEquals("true", text("{fetch:usage.attributes.on}", e)); assertEquals("false", text("{fetch:usage.attributes.off}", e))
        // null, a missing key, an index past the end, an object and an array are all a missing path.
        for (p in listOf("gone", "nope", "attributes.list[9].n", "obj", "arr", "attributes.ctx.deeper", "state.deeper")) assertEquals(p, Bindings.MISSING, text("{fetch:usage.$p}", e))
        assertEquals("fallback", text("{fetch:usage.gone|default:fallback}", e)); assertEquals("fallback", text("{fetch:usage.obj|default:fallback}", e))
        assertEquals("idle", text("{fetch:usage.state|default:fallback}", e))
        // the empty string is not drawn, and the default does not replace it.
        assertTrue(value("{fetch:usage.blank}", e).empty); assertTrue(value("{fetch:usage.blank|default:x}", e).empty)
        // a source that never answered is missing even when another has.
        assertEquals(Bindings.MISSING, text("{fetch:other.state}", e))
    }

    @Test fun twoSourcesOfOneCardAreIndependentAndAnArrayAnswerIsNotAddressable() {
        val e = fetchEnv("a" to """{"v":1}""", "b" to """{"v":2}""", "list" to """[{"v":3}]""")
        assertEquals("1 2", text("{fetch:a.v} {fetch:b.v}", e))
        assertEquals(setOf("a", "b"), e.fetch.keys)
        // The §4.3 grammar starts every path with a key, so no token reaches into an array root.
        assertEquals(Bindings.MISSING, text("{fetch:list.v}", e)); assertEquals(Bindings.MISSING, text("{fetch:list.[0].v}", e))
        assertNotNull(Bindings.check("{fetch:list.[0].v}", "elements[0].text"))
    }

    @Test fun aFetchTokenAndADataTokenDoNotCollide() {
        val e = env(data = """{"state":"from-file"}""", fetch = Bindings.fetchEnv(answers("usage" to """{"state":"from-fetch"}"""), Elements.FL_FETCH))
        assertEquals("from-file / from-fetch", text("{data:state} / {fetch:usage.state}", e))
    }

    @Test fun pictureSrcRejectsFormattersAndAmbientTokens() {
        assertNull(Bindings.checkFileToken("data:state", "elements[0].layers[0].src"))
        assertEquals(
            "elements[0].layers[0].src: {data:state|round} has a formatter, so the last working layout is shown. Use a bare {data:…} or {fetch:…} in a picture file name.",
            Bindings.checkFileToken("data:state|round", "elements[0].layers[0].src"),
        )
        assertEquals(
            "elements[0].layers[0].src: \"{time}\" isn't allowed in a picture file name, so the last working layout is shown. Use {data:…} or {fetch:…}.",
            Bindings.checkFileToken("time", "elements[0].layers[0].src"),
        )
    }

    @Test fun asOfPath() {
        assertNull(Bindings.checkAsOf("updatedAt", "elements[0].data.asOf"))
        assertNull(Bindings.checkAsOf("data.last_updated", "elements[0].data.asOf"))
        assertEquals(
            "elements[0].data.asOf: \"bad path!\" isn't a data path, so the last working layout is shown. Use a path of dots and [index] like updatedAt.",
            Bindings.checkAsOf("bad path!", "elements[0].data.asOf"),
        )
        val at = Bindings.asOf(env().data, "updatedAt", zone)
        assertEquals(Instant.parse("2026-11-28T16:33:00Z"), at)
    }

    @Test fun widgetDataTextStillMapsEmptyToDash() {
        val root = env().data
        assertEquals("—", dev.nasawa.configlauncher.widgetdata.WidgetData.text(root, "blank"))
        assertEquals("—", dev.nasawa.configlauncher.widgetdata.WidgetData.text(root, "missing"))
        assertEquals("idle", dev.nasawa.configlauncher.widgetdata.WidgetData.text(root, "state"))
        assertTrue(Bindings.scalar(root, "blank") is Bindings.Scalar.Empty)
        assertNull(Bindings.scalar(root, "missing"))
    }

    @Test fun nonFiniteRoundIsMissing() {
        val e = env("""{"nan":"NaN","inf":"Infinity","ninf":"-Infinity"}""")
        assertEquals(Bindings.MISSING, text("{data:nan|round}", e))
        assertEquals(Bindings.MISSING, text("{data:inf|round}", e))
        assertEquals(Bindings.MISSING, text("{data:ninf|round}", e))
        assertEquals(Bindings.MISSING, text("{data:nan|duration}", e))
    }

    @Test fun roundArgMustBeStrictDigits() {
        fun msg(tok: String) =
            "elements[0].text: the number after round in $tok isn't a whole number from 0 to 10, so the last working layout is shown. Write {…|round} or {…|round:1}."
        assertEquals(msg("{data:ctx|round:01}"), Bindings.check("{data:ctx|round:01}", "elements[0].text"))
        assertEquals(msg("{data:ctx|round:+1}"), Bindings.check("{data:ctx|round:+1}", "elements[0].text"))
        assertEquals(msg("{data:ctx|round:-1}"), Bindings.check("{data:ctx|round:-1}", "elements[0].text"))
        assertEquals(msg("{data:ctx|round:00}"), Bindings.check("{data:ctx|round:00}", "elements[0].text"))
        assertNull(Bindings.check("{data:ctx|round:0}", "elements[0].text"))
        assertNull(Bindings.check("{data:ctx|round:10}", "elements[0].text"))
        assertNull(Bindings.check("{data:ctx|round}", "elements[0].text"))
    }

    @Test fun defaultDateFollowsLocaleMedium() {
        // Title-bar grammar: DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
        assertEquals("Nov 28, 2026", text("{date}", env(locale = Locale.US)))
        assertEquals("28.11.2026", text("{date}", env(locale = Locale.GERMANY)))
    }
}

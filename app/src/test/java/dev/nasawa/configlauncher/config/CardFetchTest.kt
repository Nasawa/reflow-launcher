package dev.nasawa.configlauncher.config

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/**
 * #366 RW-7 schema step: `net.fetch`, `data.sources`, `auth` and `headers` at FL_FETCH (reflow-widgets.md §5, §6.1).
 * The skip rules are warnings and drop only that source; the rest are load errors. Tests that name a secret use a
 * placeholder name and never a value: the schema has no place for one.
 */
class CardFetchTest {
    private fun doc(card: String) =
        """{"schemaVersion":1,"grid":{"columns":4,"rows":12},"pages":[{"id":"home","items":[]}],"elements":[$card]}"""
    // Structure tests pass FL_FETCH explicitly (it is also the shipped FEATURE_LEVEL since #370).
    private fun ok(s: String, level: Int = Elements.FL_FETCH) =
        (ConfigCodec.decode(s, featureLevel = level) as? ParseResult.Ok)?.config
            ?: error("invalid: ${(ConfigCodec.decode(s, featureLevel = level) as ParseResult.Invalid).errors}")
    private fun errors(s: String, level: Int = Elements.FL_FETCH) =
        (ConfigCodec.decode(s, featureLevel = level) as ParseResult.Invalid).errors
    private fun card(sources: String, origins: String = """["https://ha.example.com"]""", secrets: String? = """["ha"]""", requires: Int = 7) =
        """{"id":"w-1","type":"card","requires":$requires,"page":"home","x":0,"y":0,"w":4,"h":3,"capabilities":[{"kind":"data.file"},{"kind":"net.fetch","origins":$origins${secrets?.let { ""","secrets":$it""" } ?: ""}}],"data":{"sources":$sources},"layouts":{"1x1":[{"type":"text","text":"hi"}]}}"""
    private fun src(extra: String = "", url: String = "https://ha.example.com/api/states/sensor.example_status") =
        """[{"name":"usage","url":"$url"$extra}]"""
    private fun warnings(c: String, level: Int = Elements.FL_FETCH) = Elements.warnings(ok(doc(c), level), featureLevel = level)
    private fun sourceWarnings(c: String) = Card.sourceWarnings(ok(doc(c)).elements!![0], "elements[0]")  // unused helper kept for readability

    @Test fun theHomeAssistantRecipeAndAQuerySecretAreValidWithNoWarnings() {
        val c = card("""[{"name":"usage","url":"https://ha.example.com/api/states/sensor.example_status","every":"PT5M","auth":[{"secret":"ha","as":"bearer"}]},
            {"name":"wx","url":"https://api.example.com/v1/current?units=metric","every":"PT15M","auth":[{"secret":"wx-key","as":"query","name":"appid"}]}]""",
            origins = """["https://ha.example.com","https://api.example.com"]""", secrets = """["ha","wx-key"]""")
        assertEquals(emptyList<String>(), warnings(c))
        assertEquals(2, Card.usableSources(ok(doc(c)).elements!![0]).size)
    }

    @Test fun headerFalseWithNetFetchIsValidTheHeaderIsShownAndItWarns() {
        // #368 RW-8: the card needs its header (name and origin) to show where its data comes from.
        val withHeader = card(src(), secrets = null).replace(""""layouts":""", """"header":false,"layouts":""")
        assertTrue(""""header":false""" in withHeader)
        assertEquals(listOf("elements[0].header: false is ignored because this card opens links or needs your OK, so the header is shown."), warnings(withHeader))
        assertFalse(Card.honorsHeaderFalse(ok(doc(withHeader)).elements!![0]))
        // Without net.fetch the same key is honoured and silent (the card keeps data.file only).
        val fileOnly = """{"id":"w-1","type":"card","requires":6,"page":"home","x":0,"y":0,"w":4,"h":3,"header":false,"capabilities":[{"kind":"data.file"}],"layouts":{"1x1":[{"type":"text","text":"hi"}]}}"""
        assertEquals(emptyList<String>(), warnings(fileOnly)); assertTrue(Card.honorsHeaderFalse(ok(doc(fileOnly)).elements!![0]))
    }

    @Test fun originsAreComparedAfterCanonicalization() {
        assertEquals(emptyList<String>(), warnings(card(src(url = "https://HA.EXAMPLE/api"), origins = """["https://ha.example:443/"]""", secrets = null)))
    }

    @Test fun anUrlOutsideTheListedOriginsIsAnError() {
        assertEquals(listOf("elements[0].data.sources[0].url: its origin isn't one of this card's net.fetch origins"),
            errors(doc(card(src(url = "https://other.example.com/x"), secrets = null))))
        // http and https of one host are different origins.
        assertEquals(listOf("elements[0].data.sources[0].url: its origin isn't one of this card's net.fetch origins"),
            errors(doc(card(src(url = "http://ha.example.com/x"), secrets = null))))
    }

    @Test fun originsHaveNoPathOrUserinfo() {
        val msg = "must be an http or https origin like https://ha.example.com, with no path or login"
        assertEquals(listOf("elements[0].capabilities[1].origins[0]: $msg"), errors(doc(card(src(), origins = """["https://ha.example.com/api"]""", secrets = null))))
        assertEquals(listOf("elements[0].capabilities[1].origins[0]: $msg"), errors(doc(card(src(), origins = """["https://u@ha.example.com"]""", secrets = null))))
        assertTrue(errors(doc(card(src(), origins = """["https://ha.example.com","https://HA.example.com:443/"]""", secrets = null)))
            .contains("elements[0].capabilities[1].origins[1]: \"https://HA.example.com:443/\" is listed twice"))
    }

    @Test fun fetchKeysNeedRequiresSeven() {
        assertEquals(listOf("elements[0].requires: a card that uses net.fetch or data.sources needs feature level 7 or higher"), errors(doc(card(src(), requires = 6))))
        assertEquals(listOf("elements[0].requires: a card that uses net.fetch or data.sources needs feature level 7 or higher"), errors(doc(card(src(), requires = 4))))
    }

    @Test fun aFetchCardIsRefusedAtTheAdvertisedLevelWithTheExistingCopy() {
        val raw = doc(card(src()))
        // An app that advertises 6 (the level before #370) skips the card and never fetches it. The shipped level is 7 now, so the old level is passed.
        val atSix = ConfigCodec.decode(raw, featureLevel = Elements.FL_CARDS_READOUT)
        assertTrue(atSix is ParseResult.Ok)
        val c = (atSix as ParseResult.Ok).config
        assertEquals(Elements.FL_FETCH, Elements.FEATURE_LEVEL)
        assertEquals(Elements.Skip.TooNew(7), Elements.skip(c.elements!![0], featureLevel = Elements.FL_CARDS_READOUT))
        assertEquals(listOf("elements[0] needs feature level 7, but this Reflow Launcher supports up to 6, so it was skipped. It stays in the file. Update the app to show it."),
            Elements.warnings(c, featureLevel = Elements.FL_CARDS_READOUT))
        assertTrue(Elements.shown(c, featureLevel = Elements.FL_CARDS_READOUT).isEmpty())
        assertEquals(12, Elements.reserved(c, "home").size)  // 4x3 cells kept
        // The same file parses fully at FL_FETCH: no skip, no errors, the source is usable.
        val atSeven = ok(raw)
        assertEquals(null, Elements.skip(atSeven.elements!![0], featureLevel = Elements.FL_FETCH))
        assertEquals(emptyList<String>(), Elements.warnings(atSeven, featureLevel = Elements.FL_FETCH))
        assertEquals(1, Card.usableSources(atSeven.elements!![0]).size)
    }

    @Test fun sourcesNeedANetFetchCapability() {
        val noCap = """{"id":"w-1","type":"card","requires":7,"page":"home","x":0,"y":0,"w":4,"h":3,"data":{"sources":${src()}},"layouts":{"1x1":[{"type":"text","text":"hi"}]}}"""
        assertTrue(errors(doc(noCap)).contains("elements[0].data.sources: needs a net.fetch capability that lists the origin of each url"))
    }

    @Test fun anAuthSecretMustBeListedInTheCapability() {
        val c = card(src(""","auth":[{"secret":"ha","as":"bearer"}]"""), secrets = """["other"]""")
        assertEquals(listOf("elements[0].data.sources[0].auth[0]: secret \"ha\" isn't listed in the net.fetch capability's secrets."), errors(doc(c)))
        assertEquals(listOf("elements[0].data.sources[0].auth[0]: secret \"ha\" isn't listed in the net.fetch capability's secrets."), errors(doc(card(src(""","auth":[{"secret":"ha","as":"bearer"}]"""), secrets = null))))
    }

    @Test fun aTemplateOrSecretInTheUrlIsAnErrorNamingTheField() {
        val msg = "elements[0].data.sources[0].url: the url must be a fixed address. Secrets go in auth, not in the url."
        for (u in listOf("https://ha.example.com/{data:path}", "https://ha.example.com/{fetch:x.y}", "https://ha.example.com/x?k=\${secret:ha}", "https://ha.example.com/x?k={secret:ha}"))
            assertEquals(u, listOf(msg), errors(doc(card(src(url = u)))))
    }

    @Test fun reservedHeaderNamesAreRefusedCaseInsensitivelyInAuthAndHeaders() {
        for (n in listOf("Host", "host", "Content-Length", "Cookie", "COOKIE", "Cookie2", "Origin", "Connection", "Keep-Alive", "Proxy-Authorization", "proxy-x", "TE", "Trailer", "Transfer-Encoding", "Upgrade", "Referer")) {
            assertEquals(n, listOf("elements[0].data.sources[0].auth[0]: header name \"$n\" isn't allowed."),
                errors(doc(card(src(""","auth":[{"secret":"ha","as":"header","name":"$n"}]""")))))
            assertEquals(n, listOf("elements[0].data.sources[0].headers[\"$n\"]: header name \"$n\" isn't allowed."),
                errors(doc(card(src(""","headers":{"$n":"x"}"""), secrets = null))))
        }
        // Authorization is not on the list: bearer sends it, and a raw one is only a duplicate when bearer is also used.
        assertEquals(emptyList<String>(), warnings(card(src(""","auth":[{"secret":"ha","as":"header","name":"Authorization"}]"""))))
    }

    @Test fun authShapeRules() {
        assertEquals(listOf("elements[0].data.sources[0].auth[0].name: isn't allowed with bearer"), errors(doc(card(src(""","auth":[{"secret":"ha","as":"bearer","name":"X"}]""")))))
        assertEquals(listOf("elements[0].data.sources[0].auth[0]: missing required \"name\""), errors(doc(card(src(""","auth":[{"secret":"ha","as":"header"}]""")))))
        assertEquals(listOf("elements[0].data.sources[0].auth[0]: missing required \"name\""), errors(doc(card(src(""","auth":[{"secret":"ha","as":"query"}]""")))))
        assertEquals(listOf("elements[0].data.sources[0].auth[0].as: must be bearer, header or query"), errors(doc(card(src(""","auth":[{"secret":"ha","as":"basic"}]""")))))
        assertTrue(errors(doc(card(src(""","auth":[{"secret":"HA","as":"bearer"}]""")))).any { it.startsWith("elements[0].data.sources[0].auth[0].secret:") })
        assertTrue(errors(doc(card(src(""","auth":[{"secret":"ha","as":"query","name":"a b"}]""")))).any { it.startsWith("elements[0].data.sources[0].auth[0].name: must be a query parameter name") })
        assertEquals(listOf("elements[0].data.sources[0].auth: has 5 entries, at most 4 allowed"),
            errors(doc(card(src(""","auth":[${(0..4).joinToString(",") { """{"secret":"ha","as":"header","name":"X-A$it"}""" }}]""")))))
    }

    @Test fun sourceCountAndNames() {
        val seven = (0..6).joinToString(",", "[", "]") { """{"name":"s$it","url":"https://ha.example.com/x"}""" }
        assertEquals(listOf("elements[0].data.sources: has 7 entries, at most 6 allowed"), errors(doc(card(seven, secrets = null))))
        val dup = """[{"name":"a","url":"https://ha.example.com/x"},{"name":"a","url":"https://ha.example.com/y"}]"""
        assertEquals(listOf("elements[0].data.sources[1].name: duplicate source name \"a\""), errors(doc(card(dup, secrets = null))))
        assertTrue(errors(doc(card("""[{"name":"Usage","url":"https://ha.example.com/x"}]""", secrets = null))).any { it.startsWith("elements[0].data.sources[0].name:") })
    }

    // ---- `warn_fetch_every_clamped` (#403): a used source whose `every` is under a minute; a warning, never an error. Same sentences and cases as test_validate.py. ----

    private fun under(i: Int) = "elements[0].data.sources[$i].every: is under 1 minute, so it's set to 1 minute. Use 1 minute or longer."
    private fun s(name: String, every: String? = null, extra: String = "") =
        """{"name":"$name","url":"https://ha.example.com/$name"${every?.let { ""","every":"$it"""" } ?: ""}$extra}"""

    @Test fun anEveryUnderOneMinuteIsAWarningWithPragmasSentenceAndTheFileStillLoads() {
        for (e in listOf("PT30S", "PT0S", "PT59S", "P0D")) assertEquals(e, listOf(under(0)), warnings(card("[${s("a", e)}]")))
        assertEquals(listOf(under(1)), warnings(card("[${s("a", "PT1M")},${s("b", "PT59S")},${s("c", "PT1H")}]")))
        for (e in listOf("PT1M", "PT60S", "PT5M", "PT1H", "P1D", "PT1M1S")) assertEquals(e, emptyList<String>(), warnings(card("[${s("a", e)}]")))
        assertEquals("no every: the default", emptyList<String>(), warnings(card("[${s("a")}]")))
        // The source is still used (it runs at one minute), so it stays in the plan.
        assertEquals(listOf("a"), Card.usableSources(ok(doc(card("[${s("a", "PT30S")}]"))).elements!![0]).map { (it["name"] as JsonPrimitive).content })
    }

    @Test fun aSkippedSourceGetsOnlyItsSkipSentenceNotTheEveryOne() {
        val c = card("""[${s("a", "PT30S", ""","auth":[{"secret":"ha","as":"bearer"}],"headers":{"authorization":"x"}""")}]""")
        assertEquals(listOf("elements[0].data.sources[0]: Authorization is set more than once (auth[0] and headers), so this source was skipped. Keep one."), warnings(c))
    }

    @Test fun theDurationParserMatchesThePythonOne() {
        assertEquals(30_000L, Card.durationMs("PT30S")); assertEquals(0L, Card.durationMs("PT0S")); assertEquals(0L, Card.durationMs("P0D"))
        assertEquals(86_400_000L + 3_600_000 + 61_000, Card.durationMs("P1DT1H1M1S")); assertEquals(61_000L, Card.durationMs("PT1M1S"))
        assertNull(Card.durationMs("P")); assertNull(Card.durationMs("PT")); assertNull(Card.durationMs("1M")); assertNull(Card.durationMs("PT1.5M"))
    }

    // ---- skip rules: a warning, and only that source is dropped ----

    @Test fun bearerPlusARawAuthorizationHeaderSkipsOnlyThatSource() {
        val c = card("""[{"name":"usage","url":"https://ha.example.com/x","auth":[{"secret":"ha","as":"bearer"}],"headers":{"authorization":"Basic x"}},
            {"name":"other","url":"https://ha.example.com/y"}]""")
        assertEquals(listOf("elements[0].data.sources[0]: Authorization is set more than once (auth[0] and headers), so this source was skipped. Keep one."), warnings(c))
        assertEquals(listOf("other"), Card.usableSources(ok(doc(c)).elements!![0]).map { (it["name"] as JsonPrimitive).content })
    }

    @Test fun twoAuthEntriesNamingTheSameHeaderOrQueryAreOneConflict() {
        assertEquals(listOf("elements[0].data.sources[0]: x-api-key is set more than once (auth[0] and auth[1]), so this source was skipped. Keep one."),
            warnings(card(src(""","auth":[{"secret":"ha","as":"header","name":"x-api-key"},{"secret":"ha","as":"header","name":"X-Api-Key"}]"""))))
        assertEquals(listOf("elements[0].data.sources[0]: appid is set more than once (auth[0] and auth[1]), so this source was skipped. Keep one."),
            warnings(card(src(""","auth":[{"secret":"ha","as":"query","name":"appid"},{"secret":"ha","as":"query","name":"AppId"}]"""))))
        // A header and a query parameter of one name are different things.
        assertEquals(emptyList<String>(), warnings(card(src(""","auth":[{"secret":"ha","as":"header","name":"appid"},{"secret":"ha","as":"query","name":"appid"}]"""))))
        // bearer twice is Authorization twice.
        assertEquals(listOf("elements[0].data.sources[0]: Authorization is set more than once (auth[0] and auth[1]), so this source was skipped. Keep one."),
            warnings(card(src(""","auth":[{"secret":"ha","as":"bearer"},{"secret":"ha","as":"bearer"}]"""))))
    }

    @Test fun aQueryNameAlreadyInTheUrlSkipsTheSource() {
        assertEquals(listOf("elements[0].data.sources[0].auth[0]: query name \"appid\" is already in the url, so the source wasn't used."),
            warnings(card(src(""","auth":[{"secret":"ha","as":"query","name":"appid"}]""", url = "https://ha.example.com/x?units=metric&appid=1"))))
        assertEquals(listOf("elements[0].data.sources[0].auth[0]: query name \"appid\" is already in the url, so the source wasn't used."),
            warnings(card(src(""","auth":[{"secret":"ha","as":"query","name":"appid"}]""", url = "https://ha.example.com/x?AppId=1"))))
        assertEquals(emptyList<String>(), warnings(card(src(""","auth":[{"secret":"ha","as":"query","name":"appid"}]""", url = "https://ha.example.com/x?units=metric"))))
        // Percent-encoded and plus-encoded names in the url are decoded before comparing; a bad % stays as written.
        assertEquals(1, warnings(card(src(""","auth":[{"secret":"ha","as":"query","name":"appid"}]""", url = "https://ha.example.com/x?app%69d=1"))).size)
        assertEquals(1, warnings(card(src(""","auth":[{"secret":"ha","as":"query","name":"app-id"}]""", url = "https://ha.example.com/x?APP%2did=1&b=2"))).size)
        assertEquals(emptyList<String>(), warnings(card(src(""","auth":[{"secret":"ha","as":"query","name":"appid"}]""", url = "https://ha.example.com/x?app%6=1&app+id=2"))))
    }

    @Test fun headerCapsEightHeadersAndKilobyteInUtf8Bytes() {
        fun headers(n: Int, value: String = "v") = (0 until n).joinToString(",", "{", "}") { "\"X-H$it\":\"$value\"" }
        assertEquals(emptyList<String>(), warnings(card(src(""","headers":${headers(8)}"""), secrets = null)))
        assertEquals(listOf("elements[0].data.sources[0].headers: a source can set at most 8 headers, so this source was skipped. Keep 8 or fewer."),
            warnings(card(src(""","headers":${headers(9)}"""), secrets = null)))
        assertEquals(emptyList<String>(), warnings(card(src(""","headers":{"X-Big":"${"a".repeat(1024)}"}"""), secrets = null)))
        assertEquals(listOf("elements[0].data.sources[0].headers[\"X-Big\"]: the value is longer than 1 KB, so this source was skipped. Shorten it to 1 KB or less."),
            warnings(card(src(""","headers":{"X-Big":"${"a".repeat(1025)}"}"""), secrets = null)))
        // The cap is UTF-8 bytes, not characters: 512 two-byte characters fit, 513 do not.
        assertEquals(emptyList<String>(), warnings(card(src(""","headers":{"X-Name":"${"é".repeat(512)}"}"""), secrets = null)))
        assertEquals(listOf("elements[0].data.sources[0].headers[\"X-Name\"]: the value is longer than 1 KB, so this source was skipped. Shorten it to 1 KB or less."),
            warnings(card(src(""","headers":{"X-Name":"${"é".repeat(513)}"}"""), secrets = null)))
    }

    @Test fun aTemplateOrSecretReferenceInAHeaderValueSkipsTheSource() {
        val msg = "elements[0].data.sources[0].headers[\"X-Example\"]: the value uses a template or secret, so this source was skipped. Use fixed text here, and put secrets in auth."
        for (v in listOf("{data:x}", "{fetch:x.y}", "a {b} c", "\${secret:ha}", "{secret:ha}", "\${secret:ha"))
            assertEquals(v, listOf(msg), warnings(card(src(""","headers":{"X-Example":"${v.replace("\\", "\\\\")}"}"""))))
        assertEquals(emptyList<String>(), warnings(card(src(""","headers":{"X-Example":"application/json"}"""), secrets = null)))
    }

    @Test fun aControlCharacterInAHeaderValueSkipsTheSource() {
        val msg = "elements[0].data.sources[0].headers[\"X-Example\"]: the value contains a line break or other control character, so this source was skipped. Remove it."
        // JSON text (escaped): U+0000–U+001F (tab included) and U+007F are skip class, like the other header-value faults.
        for (jsonVal in listOf("a\\r\\nX-Evil: 1", "a\\t1", "a\\u00011", "a\\u007F1")) {
            val c = card(src(""","headers":{"X-Example":"$jsonVal"}"""), secrets = null)
            val decoded = ConfigCodec.decode(doc(c), featureLevel = Elements.FL_FETCH)
            assertTrue(jsonVal, decoded is ParseResult.Ok)
            assertEquals(jsonVal, listOf(msg), warnings(c))
        }
        val crlf = "a\\r\\n"
        val both = """[{"name":"bad","url":"https://ha.example.com/x","headers":{"X-Example":"$crlf"}},{"name":"ok","url":"https://ha.example.com/y"}]"""
        val cfg = ok(doc(card(both, secrets = null)))
        assertEquals(listOf(msg), warnings(card(both, secrets = null)))
        assertEquals(listOf("ok"), Card.usableSources(cfg.elements!![0]).map { (it["name"] as JsonPrimitive).content })
    }

    @Test fun collectionCapsRejectAtOneOverAndAcceptAtTheLimit() {
        val eightOrigins = (0..7).joinToString(",", "[", "]") { "\"https://o$it.example.com\"" }
        val nineOrigins = (0..8).joinToString(",", "[", "]") { "\"https://o$it.example.com\"" }
        assertEquals(emptyList<String>(), warnings(card(src(url = "https://o0.example.com/x"), origins = eightOrigins, secrets = null)))
        assertEquals(listOf("elements[0].capabilities[1].origins: has 9 entries, at most 8 allowed"),
            errors(doc(card(src(url = "https://o0.example.com/x"), origins = nineOrigins, secrets = null))))
        val eightSecrets = (0..7).joinToString(",", "[", "]") { "\"s-$it\"" }
        val nineSecrets = (0..8).joinToString(",", "[", "]") { "\"s-$it\"" }
        assertEquals(emptyList<String>(), warnings(card(src(""","auth":[{"secret":"s-0","as":"bearer"}]"""), secrets = eightSecrets)))
        assertEquals(listOf("elements[0].capabilities[1].secrets: has 9 entries, at most 8 allowed"),
            errors(doc(card(src(""","auth":[{"secret":"s-0","as":"bearer"}]"""), secrets = nineSecrets))))
        val fourAuth = (0..3).joinToString(",", "[", "]") { """{"secret":"ha","as":"header","name":"X-A$it"}""" }
        assertEquals(emptyList<String>(), warnings(card(src(""","auth":$fourAuth"""))))
        val six = (0..5).joinToString(",", "[", "]") { """{"name":"s$it","url":"https://ha.example.com/x"}""" }
        assertEquals(emptyList<String>(), warnings(card(six, secrets = null)))
        assertEquals(listOf("elements[0].data.sources: needs at least 1 entries"), errors(doc(card("[]", secrets = null))))
    }

    @Test fun aRejectFaultBeatsASkipFault() {
        // Secret not listed (reject) plus nine headers and a template (skip): the file is rejected.
        val headers = (0..8).joinToString(",", "{", "}") { "\"X-H$it\":\"v\"" }
        val c = card(src(""","auth":[{"secret":"ha","as":"bearer"}],"headers":$headers"""), secrets = """["other"]""")
        val errs = errors(doc(c))
        assertTrue(errs.toString(), errs.any { "isn't listed in the net.fetch capability's secrets" in it })
        assertTrue(errs.toString(), errs.none { "skipped" in it })
    }

    @Test fun skippedSourcesAreNeverUsable() {
        val c = ok(doc(card("""[{"name":"a","url":"https://ha.example.com/x","headers":{"Host2":"v","X":"{data:x}"}},{"name":"b","url":"https://ha.example.com/y"}]""", secrets = null))).elements!![0]
        assertEquals(listOf("b"), Card.usableSources(c).map { (it["name"] as JsonPrimitive).content })
    }

    @Test fun aLinkTemplateCannotReferenceASecret() {
        val link = """{"id":"w-1","type":"card","requires":7,"page":"home","x":0,"y":0,"w":4,"h":3,"capabilities":[{"kind":"ui.openUrl"}],
            "layouts":{"1x1":[{"type":"button","label":"Go","tap":{"kind":"ui.openUrl","url":"https://ha.example.com/?k=${'$'}{secret:ha}"}}]}}"""
        assertEquals(listOf("elements[0].layouts.1x1[0].tap.url: a link can't use a secret."), errors(doc(link)))
    }

    // ---- security pins (#366): the file names secrets, it never holds one, and no message repeats header or url text ----

    @Test fun theFileHasNoPlaceForASecretValue() {
        val v = "tok-0123456789"
        // auth, the capability and the source take names only; a value key is an unknown key.
        for (c in listOf(
            card(src(""","auth":[{"secret":"ha","as":"bearer","value":"$v"}]""")),
            card(src(""","auth":[{"secret":"ha","as":"bearer","token":"$v"}]""")),
            card(src(""","value":"$v"""")),
            card(src(), origins = """["https://ha.example.com"]""", secrets = """["ha"]""").replace(""""secrets":["ha"]""", """"secrets":["ha"],"values":{"ha":"$v"}"""),
        )) {
            val errs = errors(doc(c))
            assertTrue(errs.toString(), errs.any { "unknown key" in it })
            assertTrue("a message repeats the value: $errs", errs.none { v in it })
        }
        // A secret name is a short lowercase name: a pasted token is not a legal name, so it can't ride in `secrets` or `auth`.
        val nameless = "must be a secret name: lowercase letters, digits and hyphens, starting with a letter, up to 32 characters"
        val token = "Ghp_AbCdEf0123456789"
        for (pasted in listOf("haEXTRA", "ha_PASTED_TOKEN", "eyJhbGciOiJIUzI1NiJ9", token)) {
            val inList = errors(doc(card(src(), secrets = """["$pasted"]""")))
            val inAuth = errors(doc(card(src(""","auth":[{"secret":"$pasted","as":"bearer"}]"""))))
            assertTrue(pasted, inList.single().endsWith(nameless))
            assertTrue(pasted, inAuth.single().endsWith(nameless))
            assertTrue("echoed $pasted in $inList $inAuth", inList.none { pasted in it } && inAuth.none { pasted in it })
        }
        val tooLong = errors(doc(card(src(""","auth":[{"secret":"${"a".repeat(33)}","as":"bearer"}]"""))))
        assertTrue(tooLong.toString(), tooLong.none { "a".repeat(33) in it })
    }

    @Test fun aPercentEncodedSecretRefIsRefusedInUrlHeadersAndTaps() {
        val enc = listOf("%24%7Bsecret:ha", "%24%7bsecret:ha", "\$%7Bsecret:ha", "%24{secret:ha")
        val urlMsg = "elements[0].data.sources[0].url: the url must be a fixed address. Secrets go in auth, not in the url."
        val hdrMsg = "elements[0].data.sources[0].headers[\"X-Example\"]: the value uses a template or secret, so this source was skipped. Use fixed text here, and put secrets in auth."
        val tapMsg = "elements[0].layouts.1x1[0].tap.url: a link can't use a secret."
        for (ref in enc) {
            assertEquals(ref, listOf(urlMsg), errors(doc(card(src(url = "https://ha.example.com/x?k=$ref")))))
            assertEquals(ref, listOf(hdrMsg), warnings(card(src(""","headers":{"X-Example":"$ref"}"""))))
            val link = """{"id":"w-1","type":"card","requires":7,"page":"home","x":0,"y":0,"w":4,"h":3,"capabilities":[{"kind":"ui.openUrl"}],
                "layouts":{"1x1":[{"type":"button","label":"Go","tap":{"kind":"ui.openUrl","url":"https://ha.example.com/?k=$ref"}}]}}"""
            assertEquals(ref, listOf(tapMsg), errors(doc(link)))
        }
    }

    @Test fun noMessageEchoesATokenInAnyFetchNameOrReferenceField() {
        // Must-fix: a token-looking value in every name or secret-reference field never appears in a warning, error or status line.
        val token = "eyJhbGciOiJIUzI1NiJ9"
        val cases = listOf(
            card(src(), secrets = """["$token"]"""),
            card(src(""","auth":[{"secret":"$token","as":"bearer"}]""")),
            card("""[{"name":"$token","url":"https://ha.example.com/x"}]"""),
            card(src(""","auth":[{"secret":"ha","as":"header","name":"$token"}]""")),
            card(src(""","auth":[{"secret":"ha","as":"query","name":"$token"}]""")),
            card(src(""","headers":{"$token":"x"}"""), secrets = null),
            card(src(url = "https://ha.example.com/x?k=\${'$'}{secret:$token}")),
            card(src(url = "https://ha.example.com/x?k=%24%7Bsecret:$token")),
            card(src(""","headers":{"X-Example":"\${'$'}{secret:$token}"}""")),
            card(src(""","headers":{"X-Example":"%24%7Bsecret:$token"}""")),
            """{"id":"w-1","type":"card","requires":7,"page":"home","x":0,"y":0,"w":4,"h":3,"capabilities":[{"kind":"ui.openUrl"}],
                "layouts":{"1x1":[{"type":"button","label":"Go","tap":{"kind":"ui.openUrl","url":"https://ha.example.com/?k=\${'$'}{secret:$token}"}}]}}""",
            """{"id":"w-1","type":"card","requires":7,"page":"home","x":0,"y":0,"w":4,"h":3,"capabilities":[{"kind":"ui.openUrl"}],
                "layouts":{"1x1":[{"type":"button","label":"Go","tap":{"kind":"ui.openUrl","url":"https://ha.example.com/?k=%24%7Bsecret:$token"}}]}}""",
        )
        val out = mutableListOf<String>()
        for ((i, c) in cases.withIndex()) {
            val raw = if (c.trimStart().startsWith("{")) doc(c) else doc(c)
            when (val r = ConfigCodec.decode(raw, featureLevel = Elements.FL_FETCH)) {
                is ParseResult.Invalid -> out += r.errors
                is ParseResult.Ok -> out += Elements.warnings(r.config, featureLevel = Elements.FL_FETCH)
            }
        }
        assertTrue("expected faults, got nothing", out.isNotEmpty())
        assertTrue("token leaked in: $out", out.none { token in it })
    }

    @Test fun noWarningOrErrorRepeatsAHeaderValueOrUrlText() {
        val marker = "zq9-marker-text"
        val all = buildList {
            addAll(warnings(card(src(""","headers":{"X-A":"{data:$marker}"}"""))))
            addAll(warnings(card(src(""","headers":{"X-A":"${'$'}{secret:$marker}"}"""))))
            addAll(warnings(card(src(""","headers":{"X-A":"${marker.repeat(100)}"}"""), secrets = null)))
            addAll(errors(doc(card(src(url = "https://ha.example.com/$marker/{data:x}")))))
            addAll(errors(doc(card(src(url = "https://ha.example.com/x?k=${'$'}{secret:$marker}")))))
            addAll(warnings(card(src(""","headers":{"X-A":"$marker\r\n"}"""), secrets = null)))
        }
        assertTrue(all.isNotEmpty())
        assertTrue(all.toString(), all.none { marker in it })
    }

    @Test fun anHttpLanOriginIsLegalHereAndIsADifferentOriginFromHttps() {
        // The spec allows plain http to a LAN address (reflow-widgets.md §6.5); the runtime (RW-8) guards the address and consent (RW-10)
        // asks. The schema step only keeps the scheme in the origin, so a secret stored for https is never offered to http.
        val c = card(src(url = "http://ha.lan:8123/api"), origins = """["http://ha.lan:8123"]""", secrets = null)
        assertEquals(emptyList<String>(), warnings(c))
        assertNotEquals(Origins.canonical("http://ha.lan"), Origins.canonical("https://ha.lan"))
    }

    @Test fun fetchCardsRoundTripInCanonicalOrder() {
        val c = ok(doc(card(src(""","auth":[{"as":"bearer","secret":"ha"}]"""), secrets = """["ha"]""")))
        val out = ConfigCodec.encode(c)
        assertTrue(out, out.indexOf("\"kind\": \"net.fetch\"") < out.indexOf("\"origins\"") && out.indexOf("\"origins\"") < out.indexOf("\"secrets\""))
        assertTrue(ok(out).elements!!.size == 1)
    }

    @Test fun fetchFixturesAndManifestAgreeAtLevel7() {
        val root = listOf(
            File(System.getProperty("repoRoot", "."), "test-fixtures/configs"),
            File("test-fixtures/configs"),
            File("../test-fixtures/configs"),
        ).firstOrNull { File(it, "manifest.json").isFile }
            ?: error("test-fixtures/configs/manifest.json not found")
        // Since the level-7 bump (#370) the net.fetch fixtures sit in valid/ and invalid/ with the rest; they are the `card-fetch-*` ones.
        val manifest = Json.parseToJsonElement(File(root, "manifest.json").readText()).jsonArray
            .map { it.jsonObject }.filter { it["file"]!!.jsonPrimitive.content.substringAfter('/').startsWith("card-fetch-") }
        assertTrue("the fetch fixtures are in the main manifest: ${manifest.size}", manifest.size >= 30)
        val problems = mutableListOf<String>()
        for (e in manifest) {
            val file = e["file"]!!.jsonPrimitive.content
            val wantValid = file.startsWith("valid/")
            val result = try {
                ConfigCodec.decode(File(root, file).readBytes(), featureLevel = Elements.FL_FETCH)
            } catch (t: Throwable) {
                problems += "$file: threw ${t::class.simpleName}"; continue
            }
            val ok = result is ParseResult.Ok
            if (ok != wantValid) {
                val got = if (ok) "valid" else "invalid ${(result as ParseResult.Invalid).errors.take(2)}"
                problems += "$file: expected ${if (wantValid) "valid" else "invalid"}, got $got"
            }
        }
        if (problems.isNotEmpty()) fail("${problems.size} of ${manifest.size} fetch fixtures disagree:\n" + problems.joinToString("\n"))
    }
}

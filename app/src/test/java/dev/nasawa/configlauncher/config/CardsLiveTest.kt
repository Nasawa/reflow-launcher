package dev.nasawa.configlauncher.config

import dev.nasawa.configlauncher.R
import dev.nasawa.configlauncher.consent.Consent
import dev.nasawa.configlauncher.consent.ConsentStore
import dev.nasawa.configlauncher.consent.ConsentUi
import dev.nasawa.configlauncher.consent.ConsentUi.Reason
import dev.nasawa.configlauncher.model.LauncherConfig
import dev.nasawa.configlauncher.ui.HomeAction
import dev.nasawa.configlauncher.ui.HomeMenu
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * #378 RW-13: cards are on in every build type. There is no `CARDS_LIVE` switch and no "Cards arrive in a later
 * version" stand-in. A shown card is the live tile (or the consent tile until it is approved), and a skipped card
 * still reads `tile_update`.
 */
class CardsLiveTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun doc(vararg els: String) =
        """{"schemaVersion":1,"grid":{"columns":4,"rows":6},"pages":[{"id":"home","items":[]},{"id":"two","items":[]}],"elements":[${els.joinToString(",")}]}"""
    private fun card(id: String = "w-1", caps: String = """{"kind":"data.file"}""", extra: String = "", y: Int = 0, page: String = "home", requires: Int = 4) =
        """{"id":"$id","type":"card","requires":$requires,"page":"$page","x":0,"y":$y,"w":2,"h":2,$extra"capabilities":[$caps],"layouts":{"2x2":[{"type":"text","text":"hi"}]}}"""
    private fun cfg(s: String): LauncherConfig = (ConfigCodec.decode(s) as? ParseResult.Ok)?.config ?: error("invalid: ${(ConfigCodec.decode(s) as ParseResult.Invalid).errors}")
    private val open = """{"kind":"ui.openUrl"}"""
    private val src = """"title":"Example Co","source":"status.example.com","""

    @Test fun thereIsNoCardsLiveSwitchAndNoLaterVersionStandIn() {
        val buildConfig = Class.forName("dev.nasawa.configlauncher.BuildConfig")
        assertTrue("BuildConfig.CARDS_LIVE is gone", buildConfig.declaredFields.none { it.name == "CARDS_LIVE" })
        val strings = R.string::class.java.fields.map { it.name }
        assertTrue("tile_later_version is not a resource", "tile_later_version" !in strings)
        assertTrue("tile_later_version_a11y is not a resource", "tile_later_version_a11y" !in strings)
        assertTrue("tile_update is still a resource", "tile_update" in strings)
    }

    @Test fun aShownCardIsTheConsentTileUntilApprovedThenTheLiveTile() {
        val s = ConsentStore(tmp.newFolder(), clock = { 42L })
        val c = cfg(doc(card(caps = "$open,{\"kind\":\"data.file\"}", extra = src), card(id = "w-live", y = 2)))
        s.settle(c)
        val report = s.report(c)
        assertEquals(listOf("w-1" to Reason.NeedsOk), ConsentUi.tiles(c, report, "home").map { it.id to it.reason })
        assertEquals(listOf("w-live"), ConsentUi.live(c, report, "home").map { it.id })
        assertEquals(1, ConsentUi.count(report))
        assertEquals("elements[0]: widget \"Example Co\" is waiting for approval on this phone. It isn't shown until then.", report[0].warning)
        assertNull(report[1].warning)
        // Approving the first card makes it live too.
        assertTrue(s.allow("w-1", report[0].lines, c))
        assertEquals(listOf("w-1", "w-live"), ConsentUi.live(c, s.report(c), "home").map { it.id })
        assertTrue(ConsentUi.tiles(c, s.report(c), "home").isEmpty())
    }

    @Test fun aSkippedCardIsStillTheUpdateTile() {
        val c = cfg(doc(card(id = "w-new", requires = 9, extra = """"title":"Future","future":1,"""), card(id = "w-live", y = 2)))
        assertEquals(6, Elements.FEATURE_LEVEL)
        assertTrue(Elements.skip(c.elements!![0]) is Elements.Skip.TooNew)
        val s = ConsentStore(tmp.newFolder(), clock = { 42L })
        s.settle(c)
        val report = s.report(c)
        assertEquals(listOf("w-new" to Reason.Update), ConsentUi.tiles(c, report, "home").filter { it.reason == Reason.Update }.map { it.id to it.reason })
        assertTrue("a skipped card is never live", ConsentUi.live(c, report, "home").none { it.id == "w-new" })
        assertTrue(Elements.warnings(c).any { "needs feature level 9" in it })
    }

    @Test fun storedApprovalsAreLeftAlone() {
        val s = ConsentStore(tmp.newFolder(), clock = { 42L })
        val c = cfg(doc(card(caps = "$open,{\"kind\":\"data.file\"}", extra = src)))
        s.settle(c)
        assertTrue(s.allow("w-1", s.report(c).single().lines, c))
        val ceiling = s.entry("w-1")!!.ceiling
        s.settle(c)
        assertEquals(Consent.State.Allowed, s.report(c).single().state)
        assertEquals(ceiling, s.entry("w-1")!!.ceiling)
        assertFalse(s.entry("w-1")!!.off)
    }

    @Test fun theHomeMenuOffersReviewWhenCardsWait() {
        assertEquals(
            listOf(HomeAction.EDIT_LAYOUT, HomeAction.PAGES, HomeAction.WIDGETS, HomeAction.WIDGETS_REVIEW, HomeAction.RELOAD, HomeAction.SETTINGS, HomeAction.WALLPAPER),
            HomeMenu.actions(2, 3),
        )
        assertFalse("nothing waiting: no review row", HomeAction.WIDGETS_REVIEW in HomeMenu.actions(2, 0))
    }
}

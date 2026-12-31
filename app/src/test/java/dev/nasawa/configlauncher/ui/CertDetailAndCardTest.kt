package dev.nasawa.configlauncher.ui

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.card.CardSpec
import dev.nasawa.configlauncher.config.Bindings
import dev.nasawa.configlauncher.config.ConfigCodec
import dev.nasawa.configlauncher.config.Elements
import dev.nasawa.configlauncher.config.ParseResult
import dev.nasawa.configlauncher.consent.ConsentStore
import dev.nasawa.configlauncher.consent.ConsentUi
import dev.nasawa.configlauncher.fetch.CertFingerprint
import dev.nasawa.configlauncher.fetch.CertPinActions
import dev.nasawa.configlauncher.fetch.CertPinPrompts
import dev.nasawa.configlauncher.fetch.CertPins
import dev.nasawa.configlauncher.fetch.CertWaits
import dev.nasawa.configlauncher.model.LauncherConfig
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale

@OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
/**
 * #371 TOFU M4 (docs/design/tofu-https.md §6, §8.3, §8.5, §8.6; ux.md §17.13):
 * Widget detail rows (reopening after Don't trust, Review certificate, pinned block + copy, Forget certificate dialog
 * & snackbar, Forget approval leaves pins alone) and live card status text + TalkBack.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w360dp-h740dp-xhdpi")
class CertDetailAndCardTest {
    @get:Rule val rule = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()

    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val origin = "https://ha.example.com:8123"
    private val fp1 = "A1B2C3D4E5F60718293A4B5C6D7E8F90A1B2C3D4E5F60718293A4B5C6D7E8F90"
    private val fp2 = "11223344556677889900AABBCCDDEEFF11223344556677889900AABBCCDDEEFF"

    private fun doc(origins: String = """["https://ha.example.com:8123"]""") =
        """{"schemaVersion":1,"grid":{"columns":4,"rows":12},"pages":[{"id":"home","items":[]}],"elements":[{"id":"w-1","type":"card","requires":7,"page":"home","x":0,"y":0,"w":4,"h":3,"title":"Example Co",
        "capabilities":[{"kind":"data.file"},{"kind":"net.fetch","origins":$origins}],"layouts":{"1x1":[{"type":"text","text":"hi"}]}}]}"""

    private fun cfg(s: String = doc()): LauncherConfig =
        (ConfigCodec.decode(s, featureLevel = Elements.FL_FETCH) as ParseResult.Ok).config

    private fun allowedConsent(c: LauncherConfig): ConsentStore =
        ConsentStore(tmp.newFolder(), clock = { 5L }, featureLevel = Elements.FL_FETCH).also {
            it.settle(c)
            it.allow("w-1", it.report(c).single().lines, c)
        }

    @Test fun detailRowShowsNeedsPinAndReopensFirstPinSheetAfterDontTrust() {
        var unblocks = 0
        val c = cfg()
        val consent = allowedConsent(c)
        val pins = CertPins(tmp.newFolder(), clock = { 10L })
        val waits = CertWaits()
        val actions = CertPinActions(pins, waits) { unblocks++ }
        val prompts = CertPinPrompts(pins, waits, actions)
        waits.record(origin, fp1, CertWaits.Why.NeedsPin)

        // User previously tapped Don't trust on the sheet: origin stays waiting.
        prompts.askFromWait(origin)
        prompts.dontTrust()
        assertNull(prompts.current.value)

        rule.setContent {
            MaterialTheme {
                val wv by waits.version.collectAsState()
                val pv by actions.version.collectAsState()
                val cur by prompts.current.collectAsState()
                val d = ConsentUi.detail(
                    c, consent.report(c).single(), consent.entry("w-1"),
                    featureLevel = Elements.FL_FETCH,
                    certWait = { o -> wv.let { waits.seen(o)?.why } },
                    certPin = { o -> pv.let { pins.pin(o) } },
                )!!
                DetailScreen(
                    d, { it }, onTurnOff = { null }, onAllow = {}, onForget = {}, onRemoveSite = { null }, onDismiss = {},
                    snack = null, onSnack = {}, onUndo = {},
                    onReviewCert = prompts::askFromWait,
                    onForgetCert = { o -> actions.forget(o) },
                )
                cur?.let { p -> CertPinSheet(p, onTrust = prompts::trust, onDontTrust = prompts::dontTrust) }
            }
        }
        rule.waitForIdle()

        // Exact §8.3 state line & button + TalkBack description.
        rule.onNodeWithText("Waiting for your OK to trust its certificate").assertIsDisplayed()
        rule.onNodeWithContentDescription("Trust certificate for https://ha.example.com:8123").assertExists()

        // Tapping Trust certificate… reopens the first-pin sheet, and trusting pins it and clears the wait.
        rule.onNodeWithContentDescription("Trust certificate for https://ha.example.com:8123").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Trust this certificate?").assertIsDisplayed()
        rule.onNodeWithText("Trust certificate").performClick()
        rule.waitForIdle()

        assertEquals(fp1, pins.pin(origin))
        assertNull(waits.seen(origin))
        assertEquals(1, unblocks)
    }

    @Test fun detailRowShowsCertChangedAndPinnedBlockAndForgetCertificateDialog() {
        var unblocks = 0
        val c = cfg()
        val consent = allowedConsent(c)
        val pins = CertPins(tmp.newFolder(), clock = { 10L })
        val waits = CertWaits()
        val actions = CertPinActions(pins, waits) { unblocks++ }
        val prompts = CertPinPrompts(pins, waits, actions)
        pins.trust(origin, fp1)
        waits.record(origin, fp2, CertWaits.Why.CertChanged)

        var lastSnack by mutableStateOf<ConsentSnack?>(null)
        val copied = mutableListOf<String>()
        val historyBefore = consent.entry("w-1")?.history?.size ?: 0

        rule.setContent {
            MaterialTheme {
                val wv by waits.version.collectAsState()
                val pv by actions.version.collectAsState()
                val d = ConsentUi.detail(
                    c, consent.report(c).single(), consent.entry("w-1"),
                    featureLevel = Elements.FL_FETCH,
                    certWait = { o -> wv.let { waits.seen(o)?.why } },
                    certPin = { o -> pv.let { pins.pin(o) } },
                )!!
                DetailScreen(
                    d, { it }, onTurnOff = { null }, onAllow = {}, onForget = { consent.forget("w-1") },
                    onRemoveSite = { null }, onDismiss = {},
                    snack = lastSnack, onSnack = { lastSnack = it }, onUndo = {},
                    onReviewCert = prompts::askFromWait,
                    onForgetCert = { o -> actions.forget(o) },
                    onCopyCert = { copied += it },
                )
            }
        }
        rule.waitForIdle()

        // §8.3 changed-certificate state line and Review certificate… button + TalkBack.
        rule.onNodeWithText("Paused: certificate changed").assertIsDisplayed()
        rule.onNodeWithContentDescription("Review new certificate for https://ha.example.com:8123").assertExists()

        // §8.5 pinned block: fingerprint with TalkBack in pairs, Copy button, and Forget certificate button + TalkBack.
        // Recheck 22 slice 8 (row 462): a still-pinned changed certificate labels the pinned block "Previously trusted SHA-256".
        rule.onNodeWithContentDescription("SHA-256: ${CertFingerprint.spoken(fp1)!!}").assertDoesNotExist()
        rule.onNodeWithContentDescription("Previously trusted SHA-256: ${CertFingerprint.spoken(fp1)!!}").assertExists()
        rule.onNodeWithText("Previously trusted SHA-256").assertExists()
        val waitTop = rule.onNodeWithText("Paused: certificate changed").fetchSemanticsNode().boundsInRoot.top
        val pinTop = rule.onNodeWithText("Previously trusted SHA-256").fetchSemanticsNode().boundsInRoot.top
        assertTrue("the waiting row comes before the pinned block", waitTop < pinTop)
        rule.onNodeWithText("Copy fingerprint").performClick()
        assertEquals(listOf(CertFingerprint.display(fp1)!!), copied)
        rule.onNodeWithContentDescription("Forget certificate for https://ha.example.com:8123. Can't be undone.").assertExists()

        // Open Forget certificate dialog: initial focus on Cancel, exact §8.5 copy.
        // Robolectric lays the dialog window out a little after it opens; the dialog retries its Cancel focus request until it lands.
        rule.onNodeWithContentDescription("Forget certificate for https://ha.example.com:8123. Can't be undone.").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Forget certificate for https://ha.example.com:8123?").assertIsDisplayed()
        rule.onNodeWithText("The trusted certificate is removed from this phone. Every widget that connects to https://ha.example.com:8123 stops updating until you trust its certificate again.").assertIsDisplayed()
        rule.onNodeWithText("Cancel").assertIsFocused()
        rule.onNodeWithText("Forget").assertIsNotFocused()
        // Enter activates whichever button holds focus: it must be Cancel, so the pin stays and nothing is unblocked.
        rule.runOnUiThread {
            val now = android.os.SystemClock.uptimeMillis()
            val root = rule.onNode(isFocused()).fetchSemanticsNode().root!!
            val view = root.javaClass.methods.first { it.name == "getView" && it.parameterCount == 0 }.invoke(root) as android.view.View
            view.dispatchKeyEvent(android.view.KeyEvent(now, now, android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_ENTER, 0))
            view.dispatchKeyEvent(android.view.KeyEvent(now, now, android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_ENTER, 0))
        }
        rule.waitForIdle()
        assertEquals("Enter on the initially focused button is Cancel", fp1, pins.pin(origin))
        assertEquals(0, unblocks)
        assertEquals("Enter closed the dialog through Cancel", 0, rule.onAllNodesWithText("Forget certificate for https://ha.example.com:8123?").fetchSemanticsNodes().size)

        // Cancel keeps the pin intact (Enter above already closed the dialog through Cancel).
        assertEquals(fp1, pins.pin(origin))
        assertEquals(0, unblocks)

        // Confirming Forget removes the pin, unblocks, shows 4 s snackbar with no Undo, and adds no History row.
        rule.onNodeWithContentDescription("Forget certificate for https://ha.example.com:8123. Can't be undone.").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Forget").performClick()
        rule.waitForIdle()
        assertNull(pins.pin(origin))
        assertEquals(1, unblocks)
        assertNotNull(lastSnack)
        assertEquals("Certificate forgotten.", lastSnack!!.text)
        assertNull("no Undo on Forget certificate", lastSnack!!.undo)
        assertEquals(SHORT_SNACK_MS, lastSnack!!.ms)
        assertEquals("no History row added", historyBefore, consent.entry("w-1")?.history?.size ?: 0)
    }

    @Test fun forgetApprovalLeavesPinnedCertificatesAlone() {
        val c = cfg()
        val consent = allowedConsent(c)
        val pins = CertPins(tmp.newFolder(), clock = { 10L })
        pins.trust(origin, fp1)

        consent.forget("w-1")
        assertEquals("pins are shared per origin across widgets and untouched by Forget approval", fp1, pins.pin(origin))
    }

    /** Recheck 21 slice 6: after `Forget approval` the pinned block (Copy, Forget certificate) stays under its origin. */
    @Test fun pinnedBlockStaysUnderItsOriginAfterForgetApproval() {
        val c = cfg()
        val consent = allowedConsent(c)
        val pins = CertPins(tmp.newFolder(), clock = { 10L })
        val waits = CertWaits()
        val actions = CertPinActions(pins, waits) {}
        pins.trust(origin, fp1)
        var version by mutableStateOf(0)
        val copied = mutableListOf<String>()
        rule.setContent {
            MaterialTheme {
                val pv by actions.version.collectAsState()
                val d = version.let { ConsentUi.detail(
                    c, consent.report(c).single(), consent.entry("w-1"),
                    featureLevel = Elements.FL_FETCH,
                    certWait = { o -> waits.seen(o)?.why },
                    certPin = { o -> pv.let { pins.pin(o) } },
                )!! }
                DetailScreen(
                    d, { it }, onTurnOff = { null }, onAllow = {}, onForget = { consent.forget("w-1"); version++ },
                    onRemoveSite = { null }, onDismiss = {},
                    snack = null, onSnack = {}, onUndo = {},
                    onForgetCert = { o -> actions.forget(o) },
                    onCopyCert = { copied += it },
                )
            }
        }
        rule.waitForIdle()
        val sha = "SHA-256: ${CertFingerprint.spoken(fp1)!!}"
        rule.onNodeWithContentDescription(sha).assertExists()
        rule.onNodeWithContentDescription("Forget approval for Example Co. Can't be undone.").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Forget").performClick()
        rule.waitForIdle()
        assertEquals(fp1, pins.pin(origin))
        assertTrue("the approval is forgotten", ConsentUi.detail(c, consent.report(c).single(), consent.entry("w-1"), featureLevel = Elements.FL_FETCH)!!.approved.isEmpty())
        rule.onNodeWithContentDescription(sha).assertExists()
        rule.onNodeWithText("Copy fingerprint").performClick()
        assertEquals(listOf(CertFingerprint.display(fp1)!!), copied)
        rule.onNodeWithContentDescription("Forget certificate for https://ha.example.com:8123. Can't be undone.").assertExists()
    }

    /** Grace #554 N2 (U2): an origin that is approved but no longer declared keeps its pinned block under "Approved on this phone". */
    @Test fun pinnedBlockStaysForAnApprovedOriginTheCardNoLongerDeclares() {
        val approvedCfg = cfg()
        val consent = allowedConsent(approvedCfg)
        val edited = cfg(doc("""["https://other.example.com"]"""))
        consent.settle(edited)
        val pins = CertPins(tmp.newFolder(), clock = { 10L })
        pins.trust(origin, fp1)
        val d = ConsentUi.detail(
            edited, consent.report(edited).single(), consent.entry("w-1"),
            featureLevel = Elements.FL_FETCH,
            certPin = { o -> pins.pin(o) },
        )!!
        assertTrue("still approved", d.approved.isNotEmpty())
        assertEquals(fp1, d.certPins[origin])
        rule.setContent {
            MaterialTheme {
                DetailScreen(
                    d, { it }, onTurnOff = { null }, onAllow = {}, onForget = {}, onRemoveSite = { null }, onDismiss = {},
                    snack = null, onSnack = {}, onUndo = {},
                )
            }
        }
        rule.waitForIdle()
        rule.onNodeWithContentDescription("SHA-256: ${CertFingerprint.spoken(fp1)!!}").assertExists()
        rule.onNodeWithContentDescription("Forget certificate for https://ha.example.com:8123. Can't be undone.").assertExists()
    }

    private fun cardSpec(w: Int, h: Int): CardSpec.Spec {
        val raw = """{"id":"w-1","type":"card","requires":7,"page":"home","x":0,"y":0,"w":$w,"h":$h,"title":"Example Co",
            "layouts":{"1x1":[{"type":"text","text":"42"}]}}"""
        val obj = Json.parseToJsonElement(raw).jsonObject
        return CardSpec.parse(obj)!!
    }

    @Test fun cardShowsCertificateNotTrustedAndTalkBackForNeedsPin() {
        val env = Bindings.Env(now = Instant.parse("2026-12-21T08:38:00Z"), zone = ZoneOffset.UTC, locale = Locale.US, is24Hour = true)
        val view = CardView(spec = cardSpec(4, 3), env = env, problem = false, certStatus = CardCertStatus.NeedsPin(origin))

        rule.setContent {
            MaterialTheme {
                Box(Modifier.size(320.dp, 220.dp)) {
                    CardTile(view, cellDp = 80f, onTap = { _, _ -> }, onLongPress = {})
                }
            }
        }
        rule.waitForIdle()

        rule.onNodeWithText("Certificate not trusted", useUnmergedTree = true).assertIsDisplayed()
        rule.onNode(hasContentDescription("stale, certificate not trusted")).assertExists()
    }

    @Test fun cardShowsOneRowCornerTalkBackForNeedsPinAndCertChanged() {
        val env = Bindings.Env(now = Instant.parse("2026-12-21T08:38:00Z"), zone = ZoneOffset.UTC, locale = Locale.US, is24Hour = true)
        var status by mutableStateOf<CardCertStatus>(CardCertStatus.NeedsPin(origin))

        rule.setContent {
            MaterialTheme {
                Box(Modifier.size(320.dp, 72.dp)) {
                    CardTile(CardView(spec = cardSpec(4, 1), env = env, problem = false, certStatus = status), cellDp = 80f, onTap = { _, _ -> }, onLongPress = {})
                }
            }
        }
        rule.waitForIdle()
        rule.onNode(hasContentDescription("stale, certificate not trusted")).assertExists()

        status = CardCertStatus.CertChanged(origin)
        rule.waitForIdle()
        rule.onNode(hasContentDescription("stale, paused because the certificate for https://ha.example.com:8123 changed")).assertExists()
    }

    @Test fun cardHeaderShowsPausedCertificateChangedForCertChanged() {
        val env = Bindings.Env(now = Instant.parse("2026-12-21T08:38:00Z"), zone = ZoneOffset.UTC, locale = Locale.US, is24Hour = true)
        val view = CardView(spec = cardSpec(4, 3), env = env, problem = false, certStatus = CardCertStatus.CertChanged(origin))

        rule.setContent {
            MaterialTheme {
                Box(Modifier.size(320.dp, 220.dp)) {
                    CardTile(view, cellDp = 80f, onTap = { _, _ -> }, onLongPress = {})
                }
            }
        }
        rule.waitForIdle()

        rule.onNodeWithText("Paused: certificate changed", useUnmergedTree = true).assertIsDisplayed()
        rule.onNode(hasContentDescription("stale, paused because the certificate for https://ha.example.com:8123 changed")).assertExists()
    }
}

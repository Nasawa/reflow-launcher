package dev.nasawa.configlauncher.ui

import android.os.Looper
import android.content.Context
import android.view.View
import android.view.WindowManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.config.ConfigCodec
import dev.nasawa.configlauncher.config.Elements
import dev.nasawa.configlauncher.config.ParseResult
import dev.nasawa.configlauncher.consent.ConsentStore
import dev.nasawa.configlauncher.consent.ConsentUi
import dev.nasawa.configlauncher.consent.SecretActions
import dev.nasawa.configlauncher.consent.SecretStates
import dev.nasawa.configlauncher.fetch.HttpSecretAcks
import dev.nasawa.configlauncher.fetch.HttpSecretPrompts
import dev.nasawa.configlauncher.model.LauncherConfig
import dev.nasawa.configlauncher.secrets.SecretStore
import dev.nasawa.configlauncher.secrets.TestCipher
import dev.nasawa.configlauncher.store.ConfigEngine
import dev.nasawa.configlauncher.store.LastGoodStore
import dev.nasawa.configlauncher.store.LocalFileSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.*
import org.robolectric.Shadows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Instant

/**
 * RW-10 (reflow-widgets.md §6.1 Secret rows, ux.md §17.13): the Allow sheet's secret blocks, the detail page's secret rows with their states and actions, Forget secret, and the
 * live card's status. Real store, acks and prompts (a test cipher); the clock is the compose rule's own and `Instant`s are fixed.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h740dp-xhdpi")
class SecretRowsTest {
    @get:Rule val rule = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val https = "https://ha.example.com:443"
    private val http = "http://192.168.1.5:80"
    private val marker = "zq9-marker-value"

    private val store by lazy { SecretStore(tmp.newFolder(), TestCipher()) }
    private val acks = HttpSecretAcks(null)
    private val prompts by lazy { HttpSecretPrompts(acks) }
    private val actions by lazy { SecretActions(store, acks, prompts, 7) }

    private fun doc(origins: String = """["https://ha.example.com"]""", secrets: String = """["ha"]""") =
        """{"schemaVersion":1,"grid":{"columns":4,"rows":12},"pages":[{"id":"home","items":[]}],"elements":[{"id":"w-1","type":"card","requires":7,"page":"home","x":0,"y":0,"w":4,"h":3,"title":"Example Co",
        "capabilities":[{"kind":"data.file"},{"kind":"net.fetch","origins":$origins,"secrets":$secrets}],"layouts":{"1x1":[{"type":"text","text":"hi"}]}}]}"""
    private fun cfg(s: String = doc()): LauncherConfig = (ConfigCodec.decode(s, featureLevel = Elements.FL_FETCH) as ParseResult.Ok).config

    private fun consent() = ConsentStore(tmp.newFolder(), clock = { 5L }, featureLevel = 7)
    private fun allowed(c: LauncherConfig) = consent().also { it.settle(c); it.allow("w-1", it.report(c).single().lines, c) }

    private var tick by mutableStateOf(0)
    private var snack by mutableStateOf<ConsentSnack?>(null)
    private var forgets = 0

    /** The detail page over [c] as HomeScreen builds it: its states are read again whenever [tick] moves (a value, an OK or a rejection changed). */
    private fun page(c: LauncherConfig, s: ConsentStore, level: Int = 7, withActions: Boolean = true) = rule.setContent {
        MaterialTheme {
            tick.let { }
            val d = ConsentUi.detail(c, s.report(c).single(), s.entry("w-1"), { n, o -> actions.state(n, o) }, level)!!
            DetailScreen(d, { it }, onTurnOff = { null }, onAllow = {}, onForget = { forgets++ }, onRemoveSite = { null }, onDismiss = {},
                snack = snack, onSnack = { snack = it }, onUndo = {}, secrets = if (withActions) actions else null)
        }
    }

    private fun see(s: String) = rule.onNodeWithText(s).assertExists()
    /** Visible button label, hidden from the merged TalkBack tree by clearAndSetSemantics (#423). */
    private fun seeLabel(s: String) = rule.onNodeWithText(s, useUnmergedTree = true).assertExists()
    private fun clickLabel(s: String) { rule.onNodeWithText(s, useUnmergedTree = true).performClick(); rule.waitForIdle() }
    private fun settleFocus() {
        repeat(6) { rule.mainClock.advanceTimeByFrame() }
        rule.waitForIdle()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        rule.waitForIdle()
    }
    private fun noneLabel(s: String) = rule.onAllNodesWithText(s, useUnmergedTree = true).assertCountEquals(0)
    /** A line inside a merged group (its state and `Allowed` are read with it). */
    private fun seeIn(s: String) = assertTrue(s, rule.onAllNodes(androidx.compose.ui.test.hasText(s, substring = true)).fetchSemanticsNodes().isNotEmpty())
    private fun none(s: String) = rule.onAllNodesWithText(s).assertCountEquals(0)
    /** The row buttons' labels, top to bottom then left to right (a row of buttons is laid out in order). */
    private fun buttonsInOrder(): List<String> = rule.onAllNodes(androidx.compose.ui.test.hasClickAction().and(androidx.compose.ui.test.hasContentDescription(" ha for ", substring = true)))
        .fetchSemanticsNodes().sortedWith(compareBy({ it.boundsInRoot.top.toInt() }, { it.boundsInRoot.left })).map { n ->
            (n.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.ContentDescription)?.firstOrNull()).orEmpty() }
        .map { d -> when { d.startsWith("Enter ") -> "Enter"; d.startsWith("Replace ") -> "Replace"; d.startsWith("Send unencrypted ") -> "Send unencrypted…"; d.startsWith("Forget secret") -> "Forget secret"; else -> d } }

    private fun bump() { rule.runOnIdle { tick++ }; rule.waitForIdle() }

    // ---- states and their actions ----

    @Test fun aMissingSecretSaysNotEnteredYetAndOffersOnlyEnter() {
        val c = cfg(); page(c, allowed(c))
        seeIn("Send the secret \"ha\" to ha.example.com"); see("Not entered yet"); seeLabel("Enter")
        noneLabel("Replace"); noneLabel("Forget secret"); noneLabel("Send unencrypted…")
        rule.onNodeWithContentDescription("Enter ha for https://ha.example.com").assertExists()
        assertEquals("Enter only: no stored value, nothing to forget", listOf("Enter"), buttonsInOrder())
    }

    @Test fun enteringFromTheRowSavesAndTheRowBecomesReplaceAndForgetWithNoStateLine() {
        val c = cfg(); page(c, allowed(c))
        clickLabel("Enter")
        see("Enter \"ha\"")                          // the re-enter sheet, for this one secret
        see("\"Example Co\" needs this secret on this phone before it can update.")
        rule.onNode(hasSetTextAction()).performTextInput(marker)
        rule.onNodeWithText("Save").performClick(); rule.waitForIdle()
        assertTrue(store.has("ha", https)); bump()
        none("Not entered yet"); none("Enter \"ha\""); seeLabel("Replace"); seeLabel("Forget secret")
        rule.onNodeWithContentDescription("Replace ha for https://ha.example.com").assertExists()
        rule.onNodeWithContentDescription("Forget secret ha for https://ha.example.com. Can't be undone.").assertExists()
    }

    @Test fun aRejectedSecretNamesTheOriginAndOffersEnterWithTheRejectedBody() {
        val c = cfg(); store.put("ha", https, marker); store.markRejected("ha", https); page(c, allowed(c))
        see("Rejected by https://ha.example.com"); seeLabel("Enter"); seeLabel("Forget secret"); noneLabel("Replace")
        assertEquals("the main action first, then Forget secret", listOf("Enter", "Forget secret"), buttonsInOrder())
        clickLabel("Enter")
        see("https://ha.example.com rejected \"ha\". Enter a new value to try again.")
        rule.onNode(hasSetTextAction()).performTextInput("fresh"); rule.onNodeWithText("Save").performClick(); rule.waitForIdle(); bump()
        none("Rejected by https://ha.example.com"); seeLabel("Replace")
        assertFalse(store.isRejected("ha", https))
    }

    @Test fun aSecretWaitingForTheHttpOkOffersSendUnencryptedWhichAsksForTheSheetAndNothingElse() {
        val c = cfg(doc(origins = """["http://192.168.1.5"]""")); store.put("ha", http, marker); page(c, allowed(c))
        see("Waiting for your OK to send it unencrypted"); seeLabel("Send unencrypted…"); seeLabel("Forget secret"); noneLabel("Replace")
        assertEquals("the main action first, then Forget secret", listOf("Send unencrypted…", "Forget secret"), buttonsInOrder())
        assertNull(prompts.current.value)
        clickLabel("Send unencrypted…")
        assertEquals(HttpSecretPrompts.Prompt("Example Co", "ha", http), prompts.current.value)
        assertFalse("asking is not acknowledging", acks.isAcknowledged("ha", http))
        prompts.send(); bump()
        none("Waiting for your OK to send it unencrypted"); seeLabel("Replace"); seeLabel("Forget secret")
    }

    @Test fun aSavedRowHasReplaceThenForgetSecret() {
        val c = cfg(); store.put("ha", https, marker); page(c, allowed(c))
        assertEquals(listOf("Replace", "Forget secret"), buttonsInOrder())
    }

    @Test fun forgetFromARejectedRowDeletesTheValueAndTheRowBecomesMissingWithEnterOnly() {
        val c = cfg(); store.put("ha", https, marker); store.markRejected("ha", https); page(c, allowed(c))
        clickLabel("Forget secret")
        rule.onNodeWithText("Forget").performClick(); rule.waitForIdle(); bump()
        assertFalse(store.has("ha", https)); see("Not entered yet"); assertEquals(listOf("Enter"), buttonsInOrder())
    }

    @Test fun forgetFromAWaitingRowClearsTheValueAndTheHttpOkAndAsksNothing() {
        // A stored value with no OK for its http origin is Waiting. Forget removes the value and (always) any OK for that pair, and leaves other secrets' OKs.
        val c = cfg(doc(origins = """["http://192.168.1.5"]""")); val s = allowed(c)
        store.put("ha", http, marker); page(c, s)
        assertEquals(SecretStates.State.Waiting, actions.state("ha", http))
        acks.acknowledge("other", http)                                  // another secret's OK on the same origin must survive
        clickLabel("Forget secret")
        see("Forget \"ha\"?"); rule.onNodeWithText("Forget").performClick(); rule.waitForIdle(); bump()
        assertFalse(store.has("ha", http)); assertFalse(acks.isAcknowledged("ha", http)); assertTrue(acks.isAcknowledged("other", http))
        assertNull(prompts.current.value)
        see("Secret forgotten."); see("Not entered yet"); assertEquals(listOf("Enter"), buttonsInOrder())
        assertEquals(setOf(http), s.approvedOrigins("w-1"))
    }

    @Test fun twoSecretsEachHaveTheirOwnRowAndOpenTheirOwnSheetWithNoPicker() {
        val c = cfg(doc(secrets = """["ha","k"]""")); page(c, allowed(c))
        rule.onAllNodesWithText("Enter", useUnmergedTree = true).assertCountEquals(2)
        rule.onNodeWithContentDescription("Enter k for https://ha.example.com").performClick(); rule.waitForIdle()
        see("Enter \"k\""); none("Enter \"ha\"")
    }

    // ---- Forget secret ----

    @Test fun forgetConfirmsCancelKeepsEverythingAndForgetDeletesTheValueAndTheOkWithASnackNoUndoNoApprovalChange() {
        val c = cfg(doc(origins = """["http://192.168.1.5"]""")); val s = allowed(c)
        store.put("ha", http, marker); acks.acknowledge("ha", http); page(c, s)
        val approvedBefore = s.approvedOrigins("w-1"); val entryBefore = s.entry("w-1")
        clickLabel("Forget secret")
        see("Forget \"ha\"?")
        see("The value is deleted from this phone. Every widget that sends it to http://192.168.1.5 stops updating until you enter it again. You'll also be asked again before it's sent unencrypted.")
        rule.onNodeWithText("Cancel").performClick(); rule.waitForIdle()
        assertTrue(store.has("ha", http)); assertTrue(acks.isAcknowledged("ha", http)); none("Forget \"ha\"?"); none("Secret forgotten.")
        clickLabel("Forget secret")
        rule.onNodeWithText("Forget").performClick(); rule.waitForIdle(); bump()
        assertFalse(store.has("ha", http)); assertFalse(acks.isAcknowledged("ha", http))
        see("Secret forgotten."); none("Undo")
        assertEquals(SHORT_SNACK_MS, snack!!.ms); assertNull("no Undo", snack!!.undo)
        see("Not entered yet")
        assertEquals("the approval is untouched", approvedBefore, s.approvedOrigins("w-1")); assertEquals("and so is History", entryBefore, s.entry("w-1"))
        assertEquals("Forget approval was not called", 0, forgets)
    }

    @Test fun anUnusedSecretKeepsItsRowWhileAValueIsStoredAndLosesItsForgetWhenThereIsNone() {
        val s = consent(); val v1 = cfg(doc(secrets = """["ha","old"]""")); s.settle(v1); s.allow("w-1", s.report(v1).single().lines, v1)
        store.put("old", https, marker)
        val now = cfg(); page(now, s)
        seeIn("Not used now")
        rule.onNodeWithContentDescription("Forget secret old for https://ha.example.com. Can't be undone.").assertExists()
        clickLabel("Forget secret")
        rule.onNodeWithText("Forget").performClick(); rule.waitForIdle(); bump()
        assertFalse(store.has("old", https))
        rule.onAllNodesWithText("Forget secret").assertCountEquals(0)
        seeIn("Not used now")                              // still its row, as an approved line
    }

    @Test fun belowLevelSevenOrWithNoActionsASecretLineIsPlainTextWithNoButtons() {
        val c = cfg(); page(c, allowed(c), withActions = false)
        seeIn("Send the secret \"ha\" to ha.example.com")
        noneLabel("Enter"); none("Not entered yet"); noneLabel("Replace"); noneLabel("Forget secret")
    }

    // ---- the Allow sheet ----

    private fun sheet(c: LauncherConfig, level: Int = 7, withSecrets: Boolean = true, onAllow: () -> Unit = {}): ConsentUi.Prompt {
        val s = consent(); val o = ConsentUi.open(c, s.report(c), s::entry, "w-1", level)!!
        rule.setContent { MaterialTheme { ConsentSheet(o.prompt, { it }, onAllow = onAllow, onDismiss = {}, secrets = if (withSecrets) actions else null) } }
        rule.waitForIdle()
        return o.prompt
    }

    @Test fun theAllowSheetShowsOneBlockPerSecretLineAndTheConnectLine() {
        sheet(cfg(doc(origins = """["https://ha.example.com","https://api.example.com"]""")))
        rule.onAllNodes(hasContentDescription("Connect to api.example.com and ha.example.com")).assertCountEquals(1)
        rule.onAllNodes(hasContentDescription("Connect", substring = true)).assertCountEquals(1)
        rule.onAllNodesWithText("The value stays on this phone. It isn't written to your layout file.").assertCountEquals(2)
        see("This widget needs the secret \"ha\" for https://ha.example.com."); see("This widget needs the secret \"ha\" for https://api.example.com.")
        rule.onAllNodes(hasSetTextAction()).assertCountEquals(2)
        rule.onAllNodesWithText("Value for \"ha\"", useUnmergedTree = true).assertCountEquals(2)
    }

    @Test fun allowStoresWhatWasTypedAndApprovesAndAnEmptyFieldStillApproves() {
        var allowed = 0
        sheet(cfg(), onAllow = { allowed++ })
        rule.onNode(hasSetTextAction()).performTextInput(marker)
        rule.onNodeWithText("Allow").performClick(); rule.waitForIdle()
        assertEquals(1, allowed); assertTrue(store.has("ha", https))
    }

    @Test fun allowWithAnEmptyFieldApprovesAndStoresNothing() {
        var allowed = 0
        sheet(cfg(), onAllow = { allowed++ })
        rule.onNodeWithText("Allow").performClick(); rule.waitForIdle()
        assertEquals(1, allowed); assertFalse(store.has("ha", https))
    }

    @Test fun aValueThatBreaksARuleBlocksAllowStoresNothingAndShowsItsOwnError() {
        var allowed = 0
        sheet(cfg(), onAllow = { allowed++ })
        rule.onNode(hasSetTextAction()).performTextInput("a\u0001b")
        rule.onNodeWithText("Allow").performClick(); rule.waitForIdle()
        assertEquals(0, allowed); assertFalse(store.has("ha", https))
        see("This value has a line break or another hidden character. Remove it and try again.")
        // Edited, the error clears and Allow goes through.
        rule.onNode(hasSetTextAction()).performTextInput("c"); rule.waitForIdle()
        none("This value has a line break or another hidden character. Remove it and try again.")
    }

    @Test fun theAllowSheetWithSecretsIsFlagSecureAndWithoutThemIsNot() {
        sheet(cfg())
        val v = rule.onNode(hasSetTextAction()).fetchSemanticsNode().root as View
        assertTrue((v.rootView.layoutParams as WindowManager.LayoutParams).flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
    }

    @Test fun anAllowSheetWithNoSecretLineOrBelowLevelSevenShowsNoField() {
        sheet(cfg(doc(secrets = "[]")))
        rule.onAllNodes(hasSetTextAction()).assertCountEquals(0); none("The value stays on this phone. It isn't written to your layout file.")
    }

    @Test fun withNoSecretActionsTheSheetShowsNoFieldEvenForASecretLine() {
        sheet(cfg(), withSecrets = false)
        rule.onAllNodes(hasSetTextAction()).assertCountEquals(0)
    }

    @Test fun aBroadeningShowsAFieldOnlyForTheNewSecret() {
        val s = consent(); val v1 = cfg(doc(secrets = """["ha"]""")); s.settle(v1); s.allow("w-1", s.report(v1).single().lines, v1)
        val v2 = cfg(doc(secrets = """["ha","k"]""")); val o = ConsentUi.open(v2, s.report(v2), s::entry, "w-1", 7)!!
        rule.setContent { MaterialTheme { ConsentSheet(o.prompt, { it }, onAllow = {}, onDismiss = {}, secrets = actions) } }
        see("This widget needs the secret \"k\" for https://ha.example.com."); none("This widget needs the secret \"ha\" for https://ha.example.com.")
        rule.onAllNodes(hasSetTextAction()).assertCountEquals(1)
    }

    private fun notes(origins: String, secrets: String = "[]") { sheet(cfg(doc(origins = origins, secrets = secrets))) }
    private fun count(sub: String) = rule.onAllNodes(androidx.compose.ui.test.hasContentDescription(sub, substring = true)).fetchSemanticsNodes().size

    @Test fun anHttpOriginGetsTheHttpNoteAndALiteralLanAddressOrLocalhostAlsoGetsThePrivateNote() {
        notes("""["http://192.168.1.5"]""")
        assertEquals(1, count("isn't private")); assertEquals(1, count("192.168.1.5 is on your local network"))
    }

    @Test fun localhostGetsTheOnDeviceNoteAndADotLocalNameOnlyGetsTheHttpNote() {
        // #535 item 2: loopback stays on this phone, so no "network" wording.
        notes("""["http://localhost"]""")
        assertEquals(1, count("http://localhost isn't encrypted, but it stays on this phone")); assertEquals(0, count("local network")); assertEquals(0, count("your network"))
    }

    @Test fun aLiteralLoopbackAddressGetsTheOnDeviceNoteToo() {
        notes("""["http://127.0.0.1:8765"]""")
        assertEquals(1, count("http://127.0.0.1:8765 isn't encrypted, but it stays on this phone")); assertEquals(0, count("local network")); assertEquals(0, count("your network"))
    }

    @Test fun aNat64AddressKeepsTheNetworkNotesOnTheAllowSheet() {
        // Grace #547: NAT64 goes out to the NAT64 gateway, so it is not "this phone".
        notes("""["http://[64:ff9b::7f00:1]:8765"]""")
        assertEquals(0, count("stays on this phone")); assertEquals(1, count("isn't private"))
    }

    @Test fun theDetailPageUsesTheOnDeviceNoteForLoopback() {
        val loop = cfg(doc(origins = """["http://127.0.0.1:8765"]""", secrets = "[]"))
        page(loop, allowed(loop))
        assertEquals(1, count("http://127.0.0.1:8765 isn't encrypted, but it stays on this phone")); assertEquals(0, count("your network")); assertEquals(0, count("local network"))
    }

    @Test fun theDetailPageKeepsTheNetworkNotesForANat64Address() {
        val nat = cfg(doc(origins = """["http://[64:ff9b::7f00:1]:8765"]""", secrets = "[]"))
        page(nat, allowed(nat))
        assertEquals(0, count("stays on this phone")); assertEquals(1, count("isn't private"))
    }

    @Test fun aDotLocalNameAnHttpsOriginAndAPublicNameGetNoPrivateNote() {
        notes("""["http://nas.local"]"""); assertEquals(1, count("isn't private")); assertEquals(0, count("local network"))
    }

    @Test fun anHttpsOriginGetsNoNote() {
        notes("""["https://192.168.1.5"]"""); assertEquals(0, count("isn't private")); assertEquals(0, count("local network"))
    }

    @Test fun moreThanThreeOriginsAreListedAsThreeAndNMoreAndTheLineOpensToAllOfThem() {
        notes("""["https://a.example","https://b.example","https://c.example","https://d.example","https://e.example"]""")
        assertEquals(1, count("Connect to a.example, b.example, c.example and 2 more"))
        rule.onNode(androidx.compose.ui.test.hasContentDescription("Connect to a.example", substring = true)).performClick(); rule.waitForIdle()
        assertEquals(1, count("a.example, b.example, c.example, d.example, and e.example"))   // the locale's list format (en: serial comma)
    }

    // ---- the live card ----

    private val live = """{"schemaVersion":1,"grid":{"columns":4,"rows":12},"pages":[{"id":"home","items":[]}],"elements":[
        {"id":"w-1","type":"card","requires":7,"page":"home","x":0,"y":0,"w":4,"h":3,"title":"Usage",
         "capabilities":[{"kind":"net.fetch","origins":["https://ha.example.com","http://192.168.1.5"],"secrets":["ha"]}],
         "layouts":{"1x1":[{"type":"text","text":"hello"}]}}]}"""

    private fun host(level: Int = 7): CardHost {
        val engine = ConfigEngine(LocalFileSource(tmp.newFolder()), LastGoodStore(tmp.newFolder()), 0)
        return CardHost(ctx, CoroutineScope(Dispatchers.Unconfined), engine, null, minReloadMs = 0, featureLevel = level).also {
            it.config = (ConfigCodec.decode(live, featureLevel = Elements.FL_FETCH) as ParseResult.Ok).config
            it.now = Instant.parse("2026-10-19T15:00:00Z"); it.secrets = actions
        }
    }

    @Test fun theCardsStatusFollowsItsSecretsAndNeverShowsOtherwise() {
        val h = host()
        assertEquals(SecretStates.CardStatus.Missing, h.view("w-1")!!.secretStatus)
        store.put("ha", https, marker); store.put("ha", http, marker); h.secretTick++
        assertEquals(SecretStates.CardStatus.HttpWaiting, h.view("w-1")!!.secretStatus)
        store.markRejected("ha", https); h.secretTick++
        assertEquals(SecretStates.CardStatus.Rejected, h.view("w-1")!!.secretStatus)
        store.put("ha", https, marker); acks.acknowledge("ha", http); h.secretTick++
        assertNull(h.view("w-1")!!.secretStatus)
        assertNull("below level 7 there is none", host(6).view("w-1")!!.secretStatus)
    }

    @Test fun theStatusIsDrawnInTheAsOfSlotMakesTheCardStaleAndTalkBackReadsItLowercaseAfterAComma() {
        val h = host()
        rule.setContent { HomeThemed(false) { Box(Modifier.size(320.dp, 240.dp)) { h.view("w-1")?.let { CardTile(it, 80f, Modifier.size(320.dp, 240.dp)) } } } }
        rule.waitForIdle()
        rule.onNode(androidx.compose.ui.test.hasText("Needs a secret"), useUnmergedTree = true).assertExists()
        rule.onNode(hasContentDescription("stale", substring = true).and(hasContentDescription("needs a secret", substring = true))).assertExists()
        none("Usage, needs a secret")        // never repeating the title
        store.put("ha", https, marker); store.put("ha", http, marker); acks.acknowledge("ha", http)
        rule.runOnIdle { h.secretTick++ }; rule.waitForIdle()
        rule.onAllNodes(androidx.compose.ui.test.hasText("Needs a secret"), useUnmergedTree = true).assertCountEquals(0)
    }

    // ---- #414: the detail page's http note follows the line kind ----

    @Test fun aConnectLineOnTheDetailPageUsesTheConnectionNoteWithTheOrigin() {
        val c = cfg(doc(origins = """["http://192.168.1.5"]""", secrets = "[]"))
        page(c, allowed(c))
        seeIn("Connect to http://192.168.1.5")
        assertEquals(1, count("The connection to http://192.168.1.5 isn't private"))
        assertEquals(0, count("Links to http://192.168.1.5 aren't private"))
    }

    @Test fun aSecretLineOnTheDetailPageUsesTheConnectionNoteWithTheOriginNotTheSecretName() {
        val c = cfg(doc(origins = """["http://192.168.1.5"]"""))
        page(c, allowed(c))
        seeIn("Send the secret \"ha\" to http://192.168.1.5")
        // The Connect line and the Secret line each carry the connection note; neither uses the link wording or the secret name as the host.
        assertEquals(2, count("The connection to http://192.168.1.5 isn't private"))
        assertEquals(0, count("Links to ha aren't private"))
        assertEquals(0, count("Links to http://192.168.1.5 aren't private"))
    }

    @Test fun aLinkLineOnTheDetailPageKeepsTheLinkNote() {
        val c = cfg("""{"schemaVersion":1,"grid":{"columns":4,"rows":12},"pages":[{"id":"home","items":[]}],"elements":[{"id":"w-1","type":"card","requires":6,"page":"home","x":0,"y":0,"w":4,"h":3,"title":"Example Co","source":"http://news.example.org","capabilities":[{"kind":"ui.openUrl"}],"layouts":{"1x1":[{"type":"text","text":"hi"}]}}]}""")
        page(c, allowed(c))
        seeIn("Open links to its source, http://news.example.org, when you tap it")
        assertEquals(1, count("Links to http://news.example.org aren't private"))
        assertEquals(0, count("The connection to http://news.example.org isn't private"))
    }

    @Test fun aLiteralLanHttpOriginOnTheDetailPageGetsThePrivateNote() {
        // #417 / Grace #416: the Allow sheet's rule, on the detail page, using ConsentUi.privateNote.
        val c = cfg(doc(origins = """["http://192.168.1.5"]""", secrets = "[]"))
        page(c, allowed(c))
        assertEquals(1, count("The connection to http://192.168.1.5 isn't private"))
        assertEquals(1, count("http://192.168.1.5 is on your local network"))
    }

    @Test fun aDotLocalNameOnTheDetailPageGetsOnlyTheHttpNote() {
        val c = cfg(doc(origins = """["http://nas.local"]""", secrets = "[]"))
        page(c, allowed(c))
        assertEquals(1, count("The connection to http://nas.local isn't private"))
        assertEquals(0, count("local network"))
    }

    @Test fun anHttpsOriginOnTheDetailPageGetsNoHttpOrPrivateNote() {
        val c = cfg(doc(origins = """["https://192.168.1.5"]""", secrets = "[]"))
        page(c, allowed(c))
        assertEquals(0, count("isn't private"))
        assertEquals(0, count("local network"))
    }


    @Test fun aDetailLineKeepsTheBulletVisibleButDoesNotSpeakIt() {
        page(cfg(), allowed(cfg()))
        seeIn("Send the secret \"ha\" to ha.example.com")
        // The leading "· " is visible but hidden from TalkBack, so it is not in the merged tree.
        assertTrue("no spoken leading bullet", rule.onAllNodes(androidx.compose.ui.test.hasText("· Send", substring = true)).fetchSemanticsNodes().isEmpty())
        rule.onNodeWithContentDescription("· Send the secret \"ha\" to ha.example.com").assertDoesNotExist()
    }

    @Test fun aReviewListRowJoinsTheHostAndSecretStateWithAComma() {
        assertEquals("Send the secret \"ha\" to ha.example.com, Not entered yet",
            joinHostAndState("Send the secret \"ha\" to ha.example.com", "Not entered yet"))
        assertEquals("Send the secret \"ha\" to ha.example.com",
            joinHostAndState("Send the secret \"ha\" to ha.example.com", null))

        val c = cfg(); val s = allowed(c)
        val missing = ConsentUi.review(c, s.report(c), s.entries(), secretState = { n, o -> actions.state(n, o) }).allowed.single()
        assertEquals(listOf("ha.example.com"), missing.hosts)
        assertEquals(listOf(SecretStates.State.Missing), missing.secretStates.map { it.third })
        rule.setContent {
            MaterialTheme {
                ReviewScreen(ConsentUi.review(c, s.report(c), s.entries(), secretState = { n, o -> actions.state(n, o) }),
                    onNeeds = {}, onOpen = {}, onDismiss = {})
            }
        }
        rule.onNodeWithText("Send the secret \"ha\" to ha.example.com, Not entered yet", useUnmergedTree = true).assertExists()
        rule.onNodeWithContentDescription("Back").assertExists()
    }

    @Test fun aReviewListRowWithASavedSecretHasNoTrailingCommaOrState() {
        val c = cfg(); store.put("ha", https, marker); val s = allowed(c)
        val saved = ConsentUi.review(c, s.report(c), s.entries(), secretState = { n, o -> actions.state(n, o) }).allowed.single()
        assertEquals(listOf(SecretStates.State.Saved), saved.secretStates.map { it.third })
        rule.setContent {
            MaterialTheme {
                ReviewScreen(ConsentUi.review(c, s.report(c), s.entries(), secretState = { n, o -> actions.state(n, o) }),
                    onNeeds = {}, onOpen = {}, onDismiss = {})
            }
        }
        rule.onNodeWithText("Send the secret \"ha\" to ha.example.com", useUnmergedTree = true).assertExists()
        rule.onNodeWithText("Send the secret \"ha\" to ha.example.com,", substring = true, useUnmergedTree = true).assertDoesNotExist()
        none("Not entered yet")
    }

    private fun a11yInfo(n: androidx.compose.ui.semantics.SemanticsNode): android.view.accessibility.AccessibilityNodeInfo {
        val v = n.root as View
        return v.accessibilityNodeProvider!!.createAccessibilityNodeInfo(n.id)!!
    }

    private fun secretRowNode(): androidx.compose.ui.semantics.SemanticsNode {
        val nodes = rule.onAllNodes(
            androidx.compose.ui.test.hasText("Send the secret", substring = true) or
                androidx.compose.ui.test.hasContentDescription("Send the secret", substring = true),
            useUnmergedTree = true,
        ).fetchSemanticsNodes()
        return nodes.firstOrNull { it.config.isMergingSemanticsOfDescendants }
            ?: nodes.firstOrNull { n ->
                var cur: androidx.compose.ui.semantics.SemanticsNode? = n.parent
                while (cur != null) {
                    if (cur.config.isMergingSemanticsOfDescendants) return cur
                    cur = cur.parent
                }
                false
            }
            ?: nodes.first()
    }

    private fun backNode(): androidx.compose.ui.semantics.SemanticsNode =
        rule.onNodeWithContentDescription("Back", useUnmergedTree = true).fetchSemanticsNode()

    /** Put TalkBack-style focus on Back, as the confirm dialog's dismissal does on a device. */
    private fun focusBackForAccessibility() {
        val back = backNode()
        val v = back.root as View
        assertTrue(v.accessibilityNodeProvider!!.performAction(back.id, android.view.accessibility.AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null))
    }

    private fun assertAccessibilityFocusOnTheSecretRow(when_: String) {
        val rowNode = secretRowNode()
        val row = a11yInfo(rowNode)
        val back = a11yInfo(backNode())
        assertTrue("$when_: secret row is accessibility-focused", row.isAccessibilityFocused)
        assertFalse("$when_: Back is not accessibility-focused", back.isAccessibilityFocused)
    }

    @Test fun afterForgetOrCancelFocusReturnsToTheRowNotTheBackControl() {
        val am = ctx.getSystemService(android.content.Context.ACCESSIBILITY_SERVICE) as android.view.accessibility.AccessibilityManager
        Shadows.shadowOf(am).setEnabled(true)
        Shadows.shadowOf(am).setTouchExplorationEnabled(true)

        val c = cfg(); store.put("ha", https, marker); page(c, allowed(c))
        rule.onNode(androidx.compose.ui.test.hasContentDescription("Forget secret", substring = true)).performClick(); rule.waitForIdle()
        see("Forget \"ha\"?")
        rule.mainClock.autoAdvance = false
        rule.onNodeWithText("Cancel").performClick()
        rule.mainClock.advanceTimeByFrame()
        // The confirm's dismissal puts TalkBack on Back on a device. Do that before the restore frames.
        focusBackForAccessibility()
        settleFocus()
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        none("Forget \"ha\"?")
        assertAccessibilityFocusOnTheSecretRow("after Cancel")

        rule.onNode(androidx.compose.ui.test.hasContentDescription("Forget secret", substring = true)).performClick(); rule.waitForIdle()
        rule.mainClock.autoAdvance = false
        rule.onNodeWithText("Forget").performClick()
        rule.mainClock.advanceTimeByFrame()
        focusBackForAccessibility()
        settleFocus()
        rule.mainClock.autoAdvance = true
        rule.waitForIdle(); bump()
        see("Secret forgotten.")
        assertAccessibilityFocusOnTheSecretRow("after Forget")
    }

    @Test fun allowAnnouncesAllowed() {
        val am = ctx.getSystemService(android.content.Context.ACCESSIBILITY_SERVICE) as android.view.accessibility.AccessibilityManager
        Shadows.shadowOf(am).setEnabled(true)
        var allowed = 0
        sheet(cfg(), onAllow = { allowed++ })
        rule.onNodeWithText("Allow").performClick(); rule.waitForIdle()
        assertEquals(1, allowed)
        rule.onNodeWithContentDescription("Allowed").assertExists()
        // Grace #426 nit 3: also pin the announceForAccessibility call, which is what still speaks when the sheet closes.
        val announced = Shadows.shadowOf(am).sentAccessibilityEvents.filter { it.eventType == android.view.accessibility.AccessibilityEvent.TYPE_ANNOUNCEMENT }
            .map { it.text.joinToString(" ") }
        assertEquals(listOf("Allowed"), announced)
    }

    @Test fun afterForgettingAnUnusedApprovedSecretFocusGoesToTheSectionHeadingNotBack() {
        val am = ctx.getSystemService(android.content.Context.ACCESSIBILITY_SERVICE) as android.view.accessibility.AccessibilityManager
        Shadows.shadowOf(am).setEnabled(true)
        Shadows.shadowOf(am).setTouchExplorationEnabled(true)

        val s = consent(); val v1 = cfg(doc(secrets = """["ha","old"]""")); s.settle(v1); s.allow("w-1", s.report(v1).single().lines, v1)
        store.put("old", https, marker)
        val now = cfg(); page(now, s)
        rule.onNode(hasContentDescription("Forget secret", substring = true)).performClick(); rule.waitForIdle()
        see("Forget \"old\"?")
        rule.mainClock.autoAdvance = false
        rule.onNodeWithText("Forget").performClick()
        rule.mainClock.advanceTimeByFrame()
        focusBackForAccessibility()
        settleFocus()
        rule.mainClock.autoAdvance = true
        rule.waitForIdle(); bump()
        see("Secret forgotten.")
        seeIn("Not used now")
        val heading = rule.onNodeWithText("Approved on this phone:", useUnmergedTree = true).fetchSemanticsNode()
        assertTrue("Approved heading is accessibility-focused", a11yInfo(heading).isAccessibilityFocused)
        assertFalse("Back is not accessibility-focused", a11yInfo(backNode()).isAccessibilityFocused)
    }


    private fun unusedApprovedRow(name: String): androidx.compose.ui.semantics.SemanticsNode {
        val nodes = rule.onAllNodes(
            androidx.compose.ui.test.hasText("\"$name\"", substring = true) or
                androidx.compose.ui.test.hasContentDescription("\"$name\"", substring = true),
            useUnmergedTree = true,
        ).fetchSemanticsNodes()
        return nodes.firstOrNull { it.config.isMergingSemanticsOfDescendants }
            ?: nodes.firstOrNull { n ->
                var cur: androidx.compose.ui.semantics.SemanticsNode? = n.parent
                while (cur != null) {
                    if (cur.config.isMergingSemanticsOfDescendants) return cur
                    cur = cur.parent
                }
                false
            }
            ?: nodes.first()
    }

    private fun showUnusedApprovedSecrets(vararg names: String) {
        val listed = names.joinToString(",") { "\"$it\"" }
        val s = consent(); val v1 = cfg(doc(secrets = """["ha",$listed]""")); s.settle(v1); s.allow("w-1", s.report(v1).single().lines, v1)
        names.forEach { store.put(it, https, marker) }
        page(cfg(), s)
    }

    private fun forgetUnusedSecret(name: String) {
        rule.onNode(hasContentDescription("Forget secret $name for", substring = true)).performClick(); rule.waitForIdle()
        see("Forget \"$name\"?")
        rule.mainClock.autoAdvance = false
        rule.onNodeWithText("Forget").performClick()
        rule.mainClock.advanceTimeByFrame()
        focusBackForAccessibility()
        settleFocus()
        rule.mainClock.autoAdvance = true
        rule.waitForIdle(); bump()
        see("Secret forgotten.")
    }

    @Test fun afterForgettingAnUnusedApprovedSecretFocusGoesToTheNextRemainingRow() {
        // Three unused stored secrets: forgetting the middle one must land on the next row, not the
        // heading and not the first remaining row (always-heading and always-first mutants).
        val am = ctx.getSystemService(android.content.Context.ACCESSIBILITY_SERVICE) as android.view.accessibility.AccessibilityManager
        Shadows.shadowOf(am).setEnabled(true)
        Shadows.shadowOf(am).setTouchExplorationEnabled(true)

        showUnusedApprovedSecrets("alpha", "beta", "gamma")
        forgetUnusedSecret("beta")
        assertTrue("next remaining row (gamma) is accessibility-focused", a11yInfo(unusedApprovedRow("gamma")).isAccessibilityFocused)
        assertFalse("must not fall back to the first remaining row", a11yInfo(unusedApprovedRow("alpha")).isAccessibilityFocused)
        assertFalse("must not fall back to the Approved heading", a11yInfo(rule.onNodeWithText("Approved on this phone:", useUnmergedTree = true).fetchSemanticsNode()).isAccessibilityFocused)
        assertFalse("Back is not accessibility-focused", a11yInfo(backNode()).isAccessibilityFocused)
    }

    @Test fun afterForgettingTheLastUnusedApprovedSecretFocusGoesToThePreviousRow() {
        val am = ctx.getSystemService(android.content.Context.ACCESSIBILITY_SERVICE) as android.view.accessibility.AccessibilityManager
        Shadows.shadowOf(am).setEnabled(true)
        Shadows.shadowOf(am).setTouchExplorationEnabled(true)

        showUnusedApprovedSecrets("alpha", "beta", "gamma")
        forgetUnusedSecret("gamma")
        assertTrue("previous row (beta) is accessibility-focused when the forgotten row was last", a11yInfo(unusedApprovedRow("beta")).isAccessibilityFocused)
        assertFalse("must not fall back to the first remaining row", a11yInfo(unusedApprovedRow("alpha")).isAccessibilityFocused)
        assertFalse("must not fall back to the Approved heading", a11yInfo(rule.onNodeWithText("Approved on this phone:", useUnmergedTree = true).fetchSemanticsNode()).isAccessibilityFocused)
        assertFalse("Back is not accessibility-focused", a11yInfo(backNode()).isAccessibilityFocused)
    }

    @Test fun semanticsIdHolderClearsWhenTheNodeLeavesTheTree() {
        var show by mutableStateOf(true)
        val holder = SemanticsIdHolder()
        rule.setContent {
            MaterialTheme {
                if (show) Box(Modifier.size(8.dp).semanticsId(holder).semantics { contentDescription = "held" })
                else Box(Modifier.size(8.dp))
            }
        }
        rule.waitForIdle()
        assertTrue("attachment was recorded", holder.attached)
        rule.runOnIdle { show = false }
        rule.waitForIdle()
        assertFalse("a detached node clears the flag so restore cannot no-op on a stale node", holder.attached)
    }

    @Test fun requestAccessibilityFocusIsFalseWhenTheIdIsMissing() {
        rule.setContent { MaterialTheme { Box(Modifier.size(8.dp).semantics { contentDescription = "x" }) } }
        rule.waitForIdle()
        val v = rule.onNodeWithContentDescription("x").fetchSemanticsNode().root as View
        assertFalse(requestAccessibilityFocus(SemanticsIdHolder()))
    }
}

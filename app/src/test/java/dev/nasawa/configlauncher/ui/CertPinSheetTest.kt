package dev.nasawa.configlauncher.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.fetch.CertFingerprint
import dev.nasawa.configlauncher.fetch.CertPinActions
import dev.nasawa.configlauncher.fetch.CertPinPrompts
import dev.nasawa.configlauncher.fetch.CertPins
import dev.nasawa.configlauncher.fetch.CertWaits
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * #371 TOFU M4 (docs/design/tofu-https.md §6, §8.1, §8.6, §8.7; ux.md §17.13):
 * First-pin sheet, re-pin sheet, FIFO queue, copy, focus, TalkBack spoken pairs, and 200% font scale.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w360dp-h740dp-xhdpi")
class CertPinSheetTest {
    @get:Rule val rule = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()

    private val fp1 = "A1B2C3D4E5F60718293A4B5C6D7E8F90A1B2C3D4E5F60718293A4B5C6D7E8F90"
    private val fp2 = "11223344556677889900AABBCCDDEEFF11223344556677889900AABBCCDDEEFF"
    private val origin8123 = "https://ha.example.com:8123"
    private val origin443 = "https://status.example.com:443"

    private var trusted = 0
    private var dontTrusted = 0
    private val copied = mutableListOf<String>()

    private fun show(prompt: CertPinPrompts.Prompt, fontScale: Float = 1f) {
        rule.setContent {
            val d = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(d.density, fontScale)) {
                MaterialTheme {
                    CertPinSheet(
                        prompt = prompt,
                        onTrust = { trusted++ },
                        onDontTrust = { dontTrusted++ },
                        onCopy = { copied += it },
                    )
                }
            }
        }
        rule.waitForIdle()
    }

    @Test fun firstPinSheetUsesExactSpecCopyHeadingTalkBackAndFocus() {
        val p = CertPinPrompts.Prompt(origin8123, fp1, CertPinPrompts.Mode.FirstPin)
        show(p)

        rule.onNodeWithText("Trust this certificate?").assertIsDisplayed()
        assertNotNull(rule.onNodeWithText("Trust this certificate?").fetchSemanticsNode().config.getOrNull(SemanticsProperties.Heading))
        rule.onNodeWithText("https://ha.example.com:8123 uses a certificate Android doesn't trust. Check that this fingerprint matches your server before you trust it.").assertIsDisplayed()
        rule.onNodeWithText("SHA-256").assertIsDisplayed()
        rule.onNodeWithText("Copy fingerprint").assertIsDisplayed()
        rule.onNodeWithText("Trust certificate").assertIsDisplayed()
        rule.onNodeWithText("Don't trust").assertIsDisplayed()

        // Don't trust has initial focus; Trust certificate does not.
        rule.onNodeWithText("Don't trust").assertIsFocused()
        rule.onNodeWithText("Trust certificate").assertIsNotFocused()

        // TalkBack speaks the fingerprint in pairs ("A 1, B 2, …") inside the fingerprint block and paneTitle.
        val spoken = CertFingerprint.spoken(fp1)!!
        rule.onNodeWithContentDescription("SHA-256: $spoken").assertExists()

        // Copy button copies colon-separated uppercase hex pairs.
        rule.onNodeWithText("Copy fingerprint").performClick()
        assertEquals(listOf(CertFingerprint.display(fp1)!!), copied)

        // Callbacks fire only their own action.
        rule.onNodeWithText("Don't trust").performClick()
        assertEquals(listOf(0, 1), listOf(trusted, dontTrusted))
        rule.onNodeWithText("Trust certificate").performClick()
        assertEquals(listOf(1, 1), listOf(trusted, dontTrusted))
    }

    @Test fun firstPinSheetDropsDefaultHttpsPortInCopy() {
        show(CertPinPrompts.Prompt(origin443, fp1, CertPinPrompts.Mode.FirstPin))
        rule.onNode(hasText("https://status.example.com uses a certificate Android doesn't trust.", substring = true)).assertExists()
    }

    @Test fun rePinSheetShowsNewAndPreviouslyTrustedFingerprintsAndFocusesDontTrust() {
        val p = CertPinPrompts.Prompt(origin8123, fp2, CertPinPrompts.Mode.RePin, previousFingerprint = fp1)
        show(p)

        rule.onNodeWithText("Certificate changed for https://ha.example.com:8123").assertIsDisplayed()
        assertNotNull(rule.onNodeWithText("Certificate changed for https://ha.example.com:8123").fetchSemanticsNode().config.getOrNull(SemanticsProperties.Heading))
        rule.onNodeWithText("The certificate no longer matches the one you trusted. This can be normal, like a renewed certificate, or someone could be intercepting the connection. Check that this new fingerprint matches your server before you trust it.").assertIsDisplayed()
        rule.onNodeWithText("New SHA-256").assertIsDisplayed()
        rule.onNodeWithText("Previously trusted SHA-256").assertIsDisplayed()
        rule.onNodeWithText("Copy fingerprint").assertIsDisplayed()
        rule.onNodeWithText("Trust new certificate").assertIsDisplayed()
        rule.onNodeWithText("Don't trust").assertIsDisplayed()

        // New SHA-256 appears above Previously trusted SHA-256.
        val newTop = rule.onNodeWithText("New SHA-256").getUnclippedBoundsInRoot().top
        val prevTop = rule.onNodeWithText("Previously trusted SHA-256").getUnclippedBoundsInRoot().top
        assertTrue("New SHA-256 must appear above Previously trusted SHA-256", newTop < prevTop)

        // Both fingerprints have TalkBack in pairs.
        rule.onNodeWithContentDescription("New SHA-256: ${CertFingerprint.spoken(fp2)!!}").assertExists()
        rule.onNodeWithContentDescription("Previously trusted SHA-256: ${CertFingerprint.spoken(fp1)!!}").assertExists()

        // Copy copies the new fingerprint.
        rule.onNodeWithText("Copy fingerprint").performClick()
        assertEquals(listOf(CertFingerprint.display(fp2)!!), copied)

        // Don't trust has initial focus.
        rule.onNodeWithText("Don't trust").assertIsFocused()
        rule.onNodeWithText("Trust new certificate").assertIsNotFocused()

        rule.onNodeWithText("Trust new certificate").performClick()
        assertEquals(1, trusted)
    }

    @Test fun at200PercentFontScaleButtonsStayAccessibleAndTalkBackPairsRemainIntact() {
        show(CertPinPrompts.Prompt(origin8123, fp1, CertPinPrompts.Mode.FirstPin), fontScale = 2f)
        rule.onNode(hasContentDescription("SHA-256: ${CertFingerprint.spoken(fp1)!!}")).assertExists()
        rule.onNodeWithText("Don't trust").assertExists()
        rule.onNodeWithText("Trust certificate").assertExists()
        rule.onNodeWithText("Don't trust").performClick()
        assertEquals(1, dontTrusted)
    }

    @Test fun fifoQueueShowsOneSheetAtATimeAndAdvancesCleanlyInCompose() {
        var unblocks = 0
        val pins = CertPins(tmp.newFolder(), clock = { 100L })
        val waits = CertWaits()
        val actions = CertPinActions(pins, waits) { unblocks++ }
        val prompts = CertPinPrompts(pins, waits, actions)

        waits.record(origin8123, fp1, CertWaits.Why.NeedsPin)
        waits.record(origin443, fp2, CertWaits.Why.NeedsPin)
        prompts.askFromWait(origin8123)
        prompts.askFromWait(origin443)

        rule.setContent {
            MaterialTheme {
                val cur by prompts.current.collectAsState()
                cur?.let { p -> CertPinSheet(p, onTrust = prompts::trust, onDontTrust = prompts::dontTrust) }
            }
        }
        rule.waitForIdle()

        // First origin is showing.
        rule.onNode(hasText("https://ha.example.com:8123 uses a certificate", substring = true)).assertExists()
        // Don't trust advances to second origin and keeps first waiting.
        rule.onNodeWithText("Don't trust").performClick()
        rule.waitForIdle()
        assertNotNull(waits.seen(origin8123))
        assertNull(pins.pin(origin8123))
        rule.onNode(hasText("https://status.example.com uses a certificate", substring = true)).assertExists()

        // Trust certificate pins second origin, unblocks, and closes the sheet.
        rule.onNodeWithText("Trust certificate").performClick()
        rule.waitForIdle()
        assertEquals(fp2, pins.pin(origin443))
        assertNull(waits.seen(origin443))
        assertEquals(1, unblocks)
        assertNull(prompts.current.value)
    }
    /** The sheet window's scrim ("Close sheet"), tapped above the sheet: swipe-away / scrim / Back all go through onDismissRequest. */
    private fun dismissSheet() {
        val scrim = rule.onAllNodes(
            hasContentDescription("Close sheet", substring = true) or hasContentDescription("Dismiss", substring = true),
        )
        if (scrim.fetchSemanticsNodes().isNotEmpty()) {
            scrim.onFirst().performClick()
        } else {
            rule.onRoot().performTouchInput { click(androidx.compose.ui.geometry.Offset(width / 2f, 4f)) }
        }
        rule.waitForIdle()
    }

    @Test fun dismissingTheFirstPinSheetCountsAsDontTrustAndNeverTrusts() {
        show(CertPinPrompts.Prompt(origin8123, fp1, CertPinPrompts.Mode.FirstPin))
        dismissSheet()
        assertEquals("dismiss is Don't trust", 1, dontTrusted)
        assertEquals("dismiss never trusts", 0, trusted)
    }

    @Test fun dismissingTheRePinSheetCountsAsDontTrustAndNeverTrusts() {
        show(CertPinPrompts.Prompt(origin8123, fp2, CertPinPrompts.Mode.RePin, previousFingerprint = fp1))
        dismissSheet()
        assertEquals(1, dontTrusted)
        assertEquals(0, trusted)
    }

    @Test fun dismissingTheSheetThroughTheQueueKeepsTheOriginWaitingAndAdvances() {
        val pins = CertPins(tmp.newFolder(), clock = { 100L })
        val waits = CertWaits()
        val actions = CertPinActions(pins, waits) { }
        val prompts = CertPinPrompts(pins, waits, actions)
        waits.record(origin8123, fp1, CertWaits.Why.NeedsPin)
        waits.record(origin443, fp2, CertWaits.Why.NeedsPin)
        prompts.askFromWait(origin8123)
        prompts.askFromWait(origin443)
        rule.setContent {
            MaterialTheme {
                val cur by prompts.current.collectAsState()
                cur?.let { p -> CertPinSheet(p, onTrust = prompts::trust, onDontTrust = prompts::dontTrust) }
            }
        }
        rule.waitForIdle()
        dismissSheet()
        assertNull("nothing pinned by a dismiss", pins.pin(origin8123))
        assertNotNull("the dismissed origin stays waiting for detail reopen", waits.seen(origin8123))
        rule.onNode(hasText("https://status.example.com uses a certificate", substring = true)).assertExists()
    }
}

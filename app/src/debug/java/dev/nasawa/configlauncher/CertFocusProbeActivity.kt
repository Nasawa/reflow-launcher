package dev.nasawa.configlauncher

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import dev.nasawa.configlauncher.fetch.CertPinPrompts
import dev.nasawa.configlauncher.ui.CertPinSheet
import dev.nasawa.configlauncher.ui.ForgetCertDialog

/**
 * Debug-only (src/debug, never in release or r8debug): shows one TOFU prompt for the emulator smoke check of recheck 21
 * slice 1 (scripts/emulator-smoke.sh), so the check needs no self-signed HTTPS server.
 * `adb shell am start -n <pkg>/dev.nasawa.configlauncher.CertFocusProbeActivity --es screen first|changed|forget`.
 * Placeholder origin and fingerprints only. Tapping a button just records it in [lastAction].
 */
class CertFocusProbeActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val screen = intent.getStringExtra("screen") ?: "first"
        val origin = "https://ha.example.com:8123"
        val fp = "A1B2C3D4".repeat(8)
        val prev = "11223344".repeat(8)
        setContent {
            MaterialTheme {
                when (screen) {
                    "forget" -> ForgetCertDialog(origin, onForget = { acted("forget") }, onCancel = { acted("cancel") })
                    "changed" -> CertPinSheet(
                        CertPinPrompts.Prompt(origin, fp, CertPinPrompts.Mode.RePin, previousFingerprint = prev),
                        onTrust = { acted("trust") }, onDontTrust = { acted("dont") },
                    )
                    else -> CertPinSheet(
                        CertPinPrompts.Prompt(origin, fp, CertPinPrompts.Mode.FirstPin),
                        onTrust = { acted("trust") }, onDontTrust = { acted("dont") },
                    )
                }
            }
        }
    }

    private fun acted(what: String) {
        lastAction = what
        android.util.Log.i("CertFocusProbe", "action=$what")
    }

    companion object {
        @Volatile var lastAction: String? = null
    }
}

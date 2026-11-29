package dev.nasawa.configlauncher.ui

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.PowerManager
import androidx.core.content.ContextCompat
import dev.nasawa.configlauncher.fetch.RefreshGates

/**
 * The real phone. Dynamic receivers and a default-network callback, registered only while [RefreshGates] listens.
 *
 * The network reads need `ACCESS_NETWORK_STATE`, which is not in the manifest at level 6: it moves with `INTERNET` in the #370 level-7 bump
 * (`rw8-manifest-for-bump.patch`). Nothing here runs below level 7 ([RefreshGates.start] registers nothing), and every read is inside a
 * `runCatching`, so a phone without the permission reads as offline and fetches nothing. That is why lint's MissingPermission is suppressed.
 */
// ACCESS_NETWORK_STATE is parked for the #370 bump (rw8-manifest-for-bump.patch), so lint's MissingPermission is suppressed until then.
@android.annotation.SuppressLint("MissingPermission")
class AndroidRefreshPlatform(private val context: Context) : RefreshGates.Platform {
    private val power get() = context.getSystemService(PowerManager::class.java)
    private val keyguard get() = context.getSystemService(KeyguardManager::class.java)
    private val connectivity get() = context.getSystemService(ConnectivityManager::class.java)

    override fun screenOn() = runCatching { power?.isInteractive == true }.getOrDefault(false)
    override fun keyguardUp() = runCatching { keyguard?.isKeyguardLocked != false }.getOrDefault(true)
    override fun online() = runCatching {
        val cm = connectivity ?: return@runCatching false
        cm.getNetworkCapabilities(cm.activeNetwork ?: return@runCatching false)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
    }.getOrDefault(false)
    override fun dataSaver() = runCatching {
        val cm = connectivity ?: return@runCatching false
        cm.restrictBackgroundStatus == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED && cm.isActiveNetworkMetered
    }.getOrDefault(false)

    override fun listen(changed: () -> Unit): () -> Unit {
        val receiver = object : BroadcastReceiver() { override fun onReceive(c: Context?, intent: Intent?) { changed() } }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_USER_PRESENT)
            addAction(ConnectivityManager.ACTION_RESTRICT_BACKGROUND_CHANGED)
        }
        // All four are protected system broadcasts; RECEIVER_EXPORTED is needed below API 33 for them to arrive (as AmbientSources does).
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = changed()
            override fun onLost(network: Network) = changed()
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = changed()
        }
        // A phone that refuses the callback (no permission, a restricted profile) is read as offline, never as online.
        val registered = runCatching { connectivity?.registerDefaultNetworkCallback(callback) }.isSuccess
        return {
            runCatching { context.unregisterReceiver(receiver) }
            if (registered) runCatching { connectivity?.unregisterNetworkCallback(callback) }
        }
    }
}

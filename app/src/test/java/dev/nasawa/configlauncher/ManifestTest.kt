package dev.nasawa.configlauncher

import android.content.Intent
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** ARCHITECTURE.md §1, §8: HOME activity, and no risky permissions. INTERNET and ACCESS_NETWORK_STATE are the network permissions, for net.fetch (#368, #369). */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class ManifestTest {
    private fun src(p: String) = java.io.File(p).takeIf { it.isFile } ?: java.io.File("app/$p")
    private val ctx = ApplicationProvider.getApplicationContext<android.app.Application>()

    @Test fun homeIntentResolvesToMainActivity() {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).setPackage(ctx.packageName)
        val hits = ctx.packageManager.queryIntentActivities(home, 0)
        assertEquals(listOf(MainActivity::class.java.name), hits.map { it.activityInfo.name })
    }

    @Test fun requestsNoRiskyPermissions() {
        val requested = ctx.packageManager
            .getPackageInfo(ctx.packageName, PackageManager.GET_PERMISSIONS)
            .requestedPermissions.orEmpty().toSet()
        val forbidden = setOf(
            "android.permission.QUERY_ALL_PACKAGES",
            "android.permission.READ_EXTERNAL_STORAGE",
            "android.permission.WRITE_EXTERNAL_STORAGE",
            "android.permission.MANAGE_EXTERNAL_STORAGE",
            "android.permission.BIND_ACCESSIBILITY_SERVICE",
            "android.permission.BIND_DEVICE_ADMIN",
            "android.permission.PACKAGE_USAGE_STATS",
        )
        assertTrue("forbidden permissions requested: ${requested intersect forbidden}", (requested intersect forbidden).isEmpty())
    }

    @Test fun internetAndTheNetworkStateOfTheRefreshSchedulerAreTheOnlyNetworkPermissions() {
        val requested = ctx.packageManager
            .getPackageInfo(ctx.packageName, PackageManager.GET_PERMISSIONS)
            .requestedPermissions.orEmpty().toSet()
        assertTrue("android.permission.INTERNET" in requested)
        // RW-9 reads whether the default network is validated (ACCESS_NETWORK_STATE, a normal permission); nothing else that touches the network is requested.
        assertTrue("android.permission.ACCESS_NETWORK_STATE" in requested)
        val network = setOf("ACCESS_WIFI_STATE", "CHANGE_NETWORK_STATE", "CHANGE_WIFI_STATE", "NEARBY_WIFI_DEVICES", "ACCESS_FINE_LOCATION", "ACCESS_COARSE_LOCATION")
        assertEquals(emptySet<String>(), requested.filter { it.substringAfterLast('.') in network }.toSet())
    }

    @Test fun theNetworkSecurityConfigPermitsCleartextAndTrustsOnlyTheSystemStore() {
        val xml = src("src/main/res/xml/network_security_config.xml").readText()
        val body = xml.replace(Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL), "")
        assertTrue(body.contains("""cleartextTrafficPermitted="true""""))
        assertTrue(body.contains("""<certificates src="system" />"""))
        assertFalse(body.contains("""src="user""""))
        assertFalse(body.contains("<domain-config"))     // the app-level allowlist is the guard, not per-domain rules
        val manifest = src("src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("""android:networkSecurityConfig="@xml/network_security_config""""))
    }

    @Test fun mainActivityIsSingleTaskAndExcludedFromRecents() {
        val info = ctx.packageManager.getActivityInfo(
            android.content.ComponentName(ctx, MainActivity::class.java), 0,
        )
        assertEquals(android.content.pm.ActivityInfo.LAUNCH_SINGLE_TASK, info.launchMode)
        assertTrue(info.flags and android.content.pm.ActivityInfo.FLAG_EXCLUDE_FROM_RECENTS != 0)
    }
}

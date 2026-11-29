package dev.nasawa.configlauncher.ui

import android.app.AlarmManager
import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.os.BatteryManager
import android.os.Build
import android.os.Looper
import androidx.core.content.ContextCompat
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.config.Bindings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Instant
import java.util.Locale

/**
 * #364 RW-5: the battery and next-alarm sources (reflow-widgets.md §9). Fakes stand in for the phone: no real clock, no
 * real receiver, except in the last tests, which register against Robolectric's own registry.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class AmbientSourcesTest {
    @get:Rule val rule = createComposeRule()

    private class Fake : AmbientPlatform {
        val live = linkedMapOf<String, (Intent) -> Unit>()
        var registrations = 0
        var alarm: Instant? = null
        override fun register(action: String, onIntent: (Intent) -> Unit): () -> Unit { registrations++; live[action] = onIntent; return { live.remove(action) } }
        override fun nextAlarm() = alarm
        var sticky: Intent? = null
        override fun batteryNow() = sticky
        fun battery(level: Int, scale: Int = 100, status: Int = BatteryManager.BATTERY_STATUS_DISCHARGING, voltage: Int = 4000, plugged: Int = 0) =
            live.getValue(Intent.ACTION_BATTERY_CHANGED)(Intent(Intent.ACTION_BATTERY_CHANGED).putExtra(BatteryManager.EXTRA_LEVEL, level)
                .putExtra(BatteryManager.EXTRA_SCALE, scale).putExtra(BatteryManager.EXTRA_STATUS, status).putExtra(BatteryManager.EXTRA_VOLTAGE, voltage)
                .putExtra(BatteryManager.EXTRA_PLUGGED, plugged))
        fun alarmChanged() = live.getValue(AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED)(Intent(AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED))
    }

    private val at = Instant.parse("2026-10-20T13:30:00Z")

    @Test fun noReceiverUntilStartedAndNoneAfterStop() {
        val p = Fake(); val s = AmbientSources(p)
        assertTrue("nothing registered before home starts", p.live.isEmpty() && !s.registered)
        s.start()
        assertEquals(setOf(Intent.ACTION_BATTERY_CHANGED, AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED), p.live.keys)
        s.start()
        assertEquals("a second start doesn't register twice", 2, p.registrations)
        s.stop()
        assertTrue("onStop unregisters both", p.live.isEmpty() && !s.registered)
        s.stop() // harmless twice
        s.start()
        assertEquals("a restart registers again", 4, p.registrations)
        s.stop()
        assertTrue(p.live.isEmpty())
    }

    @Test fun onlyVoltageChangingEmitsNothing() {
        val p = Fake(); val s = AmbientSources(p); s.start()
        p.battery(80, voltage = 4000)
        val seen = mutableListOf<AmbientValues>()
        val scope = CoroutineScope(Dispatchers.Unconfined)
        scope.launch { s.values.collect { seen += it } }
        assertEquals(1, seen.size)
        p.battery(80, voltage = 4012)
        p.battery(80, voltage = 3990)
        assertEquals("a voltage-only sticky intent is an equal value: no emission", 1, seen.size)
        p.battery(79, voltage = 3990)
        assertEquals("a level change does", 2, seen.size)
        p.battery(79, status = BatteryManager.BATTERY_STATUS_CHARGING)
        assertEquals("so does charging", 3, seen.size)
        assertEquals(AmbientValues(79, charging = true, full = false), seen.last())
        scope.cancel()
    }

    @Test fun batteryMathUsesScaleAndTreatsFullAsCharging() {
        val scaled = AmbientValues.battery(50, 200, BatteryManager.BATTERY_STATUS_DISCHARGING)
        assertEquals(25, scaled.percent)
        assertFalse(scaled.charging)
        assertFalse(scaled.full)
        assertFalse(scaled.plugged)
        assertNull(AmbientValues.battery(50, 0, BatteryManager.BATTERY_STATUS_DISCHARGING).percent)
        assertNull(AmbientValues.battery(-1, 100, BatteryManager.BATTERY_STATUS_DISCHARGING).percent)
        val full = AmbientValues.battery(100, 100, BatteryManager.BATTERY_STATUS_FULL)
        assertEquals(100, full.percent)
        assertTrue("FULL counts as charging", full.charging)
        assertTrue(full.full)
        val notCharging = AmbientValues.battery(82, 100, BatteryManager.BATTERY_STATUS_NOT_CHARGING)
        assertTrue(notCharging.plugged)
        assertFalse(notCharging.charging)
        val pluggedIdle = AmbientValues.battery(82, 100, BatteryManager.BATTERY_STATUS_DISCHARGING, plugged = BatteryManager.BATTERY_PLUGGED_USB)
        assertTrue(pluggedIdle.plugged)
        assertFalse(pluggedIdle.charging)
        val unplugged = AmbientValues.battery(82, 100, BatteryManager.BATTERY_STATUS_DISCHARGING, plugged = 0)
        assertFalse(unplugged.plugged)
    }

    @Test fun batteryValuesFeedTheTokens() {
        val p = Fake(); val s = AmbientSources(p); s.start()
        fun env(): Bindings.Env = s.values.value.let { v ->
            Bindings.Env(now = at, zone = java.time.ZoneId.of("America/Denver"), locale = Locale.US, is24Hour = true,
                batteryPercent = v.batteryPercent, charging = v.charging, full = v.full, plugged = v.plugged, nextAlarm = v.nextAlarm)
        }
        p.battery(14)
        assertEquals("14", Bindings.expand("{battery}", env()).text)
        assertEquals("low", Bindings.batteryState(env()))
        p.battery(15)
        assertEquals("15 percent is still low (15 or less)", "low", Bindings.batteryState(env()))
        p.battery(16)
        assertEquals("16 percent is not", "", Bindings.batteryState(env()))
        p.battery(14)
        p.battery(14, status = BatteryManager.BATTERY_STATUS_CHARGING)
        assertEquals("charging", Bindings.batteryState(env()))
        p.battery(100, status = BatteryManager.BATTERY_STATUS_FULL)
        assertEquals("full", Bindings.batteryState(env()))
        p.battery(-1, scale = -1)
        assertNull("no level, no reading", s.values.value.batteryPercent)
        p.battery(50, scale = 200)
        assertEquals("50/200 is 25 percent", "25", Bindings.expand("{battery}", env()).text)
        p.battery(50, scale = 0)
        assertNull(s.values.value.batteryPercent)
        assertEquals(Bindings.MISSING, Bindings.expand("{battery}", env()).text)
        p.battery(-1, scale = 100)
        assertNull(s.values.value.batteryPercent)
        assertEquals(Bindings.MISSING, Bindings.expand("{battery}", env()).text)
        p.battery(80, status = BatteryManager.BATTERY_STATUS_FULL)
        assertTrue(s.values.value.charging)
        assertTrue(s.values.value.full)
        assertEquals("full", Bindings.batteryState(env()))
        p.battery(82, status = BatteryManager.BATTERY_STATUS_DISCHARGING, plugged = 0)
        assertEquals("unplugged is empty, not 'not charging'", "", Bindings.batteryState(env()))
        p.battery(82, status = BatteryManager.BATTERY_STATUS_NOT_CHARGING)
        assertEquals("not charging", Bindings.batteryState(env()))
        p.battery(82, status = BatteryManager.BATTERY_STATUS_DISCHARGING, plugged = BatteryManager.BATTERY_PLUGGED_AC)
        assertEquals("not charging", Bindings.batteryState(env()))
        p.battery(15, status = BatteryManager.BATTERY_STATUS_NOT_CHARGING)
        assertEquals("low wins over not charging", "low", Bindings.batteryState(env()))
    }

    @Test fun anIntentWithNoPluggedExtraReadsAsUnplugged() {
        val p = Fake(); val s = AmbientSources(p); s.start()
        // A real battery intent always carries EXTRA_PLUGGED, but a missing one must default to 0: not plugged.
        fun send(status: Int) = p.live.getValue(Intent.ACTION_BATTERY_CHANGED)(Intent(Intent.ACTION_BATTERY_CHANGED)
            .putExtra(BatteryManager.EXTRA_LEVEL, 82).putExtra(BatteryManager.EXTRA_SCALE, 100).putExtra(BatteryManager.EXTRA_STATUS, status))
        fun env(): Bindings.Env = s.values.value.let { v ->
            Bindings.Env(now = at, zone = java.time.ZoneId.of("America/Denver"), locale = Locale.US, is24Hour = true,
                batteryPercent = v.batteryPercent, charging = v.charging, full = v.full, plugged = v.plugged, nextAlarm = v.nextAlarm)
        }
        send(BatteryManager.BATTERY_STATUS_DISCHARGING)
        assertEquals(82, s.values.value.batteryPercent)
        assertFalse("no EXTRA_PLUGGED is unplugged", s.values.value.plugged)
        assertEquals("", Bindings.batteryState(env()))
        send(BatteryManager.BATTERY_STATUS_CHARGING)
        assertFalse("charging status alone does not set plugged", s.values.value.plugged)
        assertTrue(s.values.value.charging)
        assertEquals("charging", Bindings.batteryState(env()))
        s.stop()
    }

    @Test fun startReadsTheStickyBatteryAtOnceBeforeAnyDelivery() {
        val p = Fake()
        p.sticky = Intent(Intent.ACTION_BATTERY_CHANGED).putExtra(BatteryManager.EXTRA_LEVEL, 63).putExtra(BatteryManager.EXTRA_SCALE, 100)
            .putExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_CHARGING)
        val s = AmbientSources(p)
        // Before start(), and so before first composition: the constructor already applied the sticky intent.
        assertEquals(63, s.values.value.batteryPercent)
        assertTrue(s.values.value.charging)
        s.start()
        // No receiver has delivered anything yet: the value is already there.
        assertEquals(63, s.values.value.batteryPercent)
        assertTrue(s.values.value.charging)
        // A later delivery of the same reading changes nothing.
        p.battery(63, status = BatteryManager.BATTERY_STATUS_CHARGING)
        assertEquals(63, s.values.value.batteryPercent)
        s.stop()
    }

    @Test fun startWithNoStickyLeavesTheBatteryUnknownUntilADelivery() {
        val p = Fake(); val s = AmbientSources(p); s.start()
        assertNull(s.values.value.batteryPercent)
        p.battery(40)
        assertEquals(40, s.values.value.batteryPercent)
    }

    @Test fun nextAlarmIsReadOnStartAndOnTheChangedBroadcast() {
        val p = Fake(); p.alarm = at
        val s = AmbientSources(p)
        assertNull("not read before start", s.values.value.nextAlarm)
        s.start()
        assertEquals(at, s.values.value.nextAlarm)
        p.alarm = null; p.alarmChanged()
        assertNull("an alarm that was cleared is gone", s.values.value.nextAlarm)
        p.alarm = at.plusSeconds(3600); p.alarmChanged()
        assertEquals(at.plusSeconds(3600), s.values.value.nextAlarm)
        s.stop()
        p.alarm = at; s.start()
        assertEquals("a restart reads again, since broadcasts were missed while stopped", at, s.values.value.nextAlarm)
    }

    // ---- Compose: the lifecycle wiring and the recomposition rule

    private class Owner : LifecycleOwner {
        val registry = LifecycleRegistry.createUnsafe(this)
        override val lifecycle: Lifecycle get() = registry
    }

    @Test fun firstCompositionAlreadyHasTheStickyBatteryBeforeStart() {
        val p = Fake()
        p.sticky = Intent(Intent.ACTION_BATTERY_CHANGED).putExtra(BatteryManager.EXTRA_LEVEL, 47).putExtra(BatteryManager.EXTRA_SCALE, 100)
            .putExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_DISCHARGING)
        val s = AmbientSources(p); val owner = Owner()
        owner.registry.currentState = Lifecycle.State.CREATED
        var first: Int? = Int.MIN_VALUE
        rule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                val v by rememberAmbientValues(s)
                SideEffect { if (first == Int.MIN_VALUE) first = v.batteryPercent }
            }
        }
        assertEquals("the first composition must not flash —%", 47, first)
        assertTrue("created but not started: no receiver", p.live.isEmpty())
    }

    @Test fun composeStartsAndStopsWithTheLifecycleAndOnlyRedrawsOnAChange() {
        val p = Fake(); val s = AmbientSources(p); val owner = Owner()
        owner.registry.currentState = Lifecycle.State.CREATED
        var compositions = 0; val seen = mutableListOf<AmbientValues>()
        rule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                val v by rememberAmbientValues(s)
                val shown = v // read while composing, so a change of value recomposes this
                SideEffect { compositions++; seen.add(shown) }
            }
        }
        assertTrue("created but not started: no receiver", p.live.isEmpty())
        rule.runOnUiThread { owner.registry.currentState = Lifecycle.State.STARTED }
        rule.waitForIdle()
        assertEquals("started: both registered", 2, p.live.size)
        rule.runOnUiThread { p.battery(50, voltage = 4000) }
        rule.waitForIdle()
        val after = compositions
        rule.runOnUiThread { p.battery(50, voltage = 4100); p.battery(50, voltage = 3900) }
        rule.waitForIdle()
        assertEquals("only voltage moved: nothing recomposed", after, compositions)
        rule.runOnUiThread { p.battery(49) }
        rule.waitForIdle()
        assertEquals("a level change recomposed once", after + 1, compositions)
        rule.runOnUiThread { owner.registry.currentState = Lifecycle.State.CREATED }
        rule.waitForIdle()
        assertTrue("stopped: no receiver while home is stopped", p.live.isEmpty())
        rule.runOnUiThread { owner.registry.currentState = Lifecycle.State.STARTED }
        rule.waitForIdle()
        assertEquals(2, p.live.size)
        rule.runOnUiThread { owner.registry.currentState = Lifecycle.State.DESTROYED }
        rule.waitForIdle()
        assertTrue("destroyed while started still unregisters", p.live.isEmpty())
    }

    // ---- the real platform, against Robolectric's registry

    @Test fun theRealPlatformRegistersTwoReceiversAndRemovesThem() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val shadow = shadowOf(app)
        val before = shadow.registeredReceivers.size
        val s = AmbientSources(AndroidAmbientPlatform(app))
        s.start()
        val actions = shadow.registeredReceivers.drop(before).flatMap { r -> (0 until r.intentFilter.countActions()).map { r.intentFilter.getAction(it) } }
        assertEquals(setOf(Intent.ACTION_BATTERY_CHANGED, AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED), actions.toSet())
        app.sendBroadcast(Intent(Intent.ACTION_BATTERY_CHANGED).putExtra(BatteryManager.EXTRA_LEVEL, 14).putExtra(BatteryManager.EXTRA_SCALE, 100)
            .putExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_DISCHARGING))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(14, s.values.value.batteryPercent)
        s.stop()
        assertEquals("every receiver is gone after stop", before, shadow.registeredReceivers.size)
    }

    /** Pins RECEIVER_EXPORTED so the sticky BATTERY_CHANGED is accepted below API 33 (Grace #383). */
    @Test @Config(sdk = [29, 35])
    fun theRealPlatformRegistersExportedReceivers() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val shadow = shadowOf(app)
        val before = shadow.registeredReceivers.size
        val s = AmbientSources(AndroidAmbientPlatform(app))
        s.start()
        val added = shadow.registeredReceivers.drop(before)
        val actions = added.flatMap { r -> (0 until r.intentFilter.countActions()).map { r.intentFilter.getAction(it) } }
        assertEquals(setOf(Intent.ACTION_BATTERY_CHANGED, AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED), actions.toSet())
        assertTrue("no DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION on either receiver", added.all { it.broadcastPermission == null })
        if (Build.VERSION.SDK_INT >= 33) {
            assertTrue(added.all { it.flags and ContextCompat.RECEIVER_EXPORTED != 0 })
            assertTrue(added.all { it.flags and ContextCompat.RECEIVER_NOT_EXPORTED == 0 })
        }
        s.stop()
    }

    @Test fun theRealPlatformReadsTheStickyBatteryOnStartWithoutAnyLooperTurn() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        @Suppress("DEPRECATION")
        app.sendStickyBroadcast(Intent(Intent.ACTION_BATTERY_CHANGED).putExtra(BatteryManager.EXTRA_LEVEL, 63).putExtra(BatteryManager.EXTRA_SCALE, 100)
            .putExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_DISCHARGING))
        shadowOf(Looper.getMainLooper()).idle()
        val before = shadowOf(app).registeredReceivers.size
        val platform = AndroidAmbientPlatform(app)
        // batteryNow registers nothing (null receiver) and returns the sticky intent.
        assertEquals(63, platform.batteryNow()?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1))
        assertEquals(before, shadowOf(app).registeredReceivers.size)
        val s = AmbientSources(platform)
        s.start()
        assertEquals("already read when start() returns, with the looper not run", 63, s.values.value.batteryPercent)
        s.stop()
    }

    @Test fun theRealPlatformReadsTheNextAlarmWithNoPermission() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val am = app.getSystemService(AlarmManager::class.java)
        val pi = PendingIntent.getBroadcast(app, 0, Intent("test.alarm"), PendingIntent.FLAG_IMMUTABLE)
        assertNull(AndroidAmbientPlatform(app).nextAlarm())
        am.setAlarmClock(AlarmManager.AlarmClockInfo(at.toEpochMilli(), pi), pi)
        assertEquals(at, AndroidAmbientPlatform(app).nextAlarm())
    }
}

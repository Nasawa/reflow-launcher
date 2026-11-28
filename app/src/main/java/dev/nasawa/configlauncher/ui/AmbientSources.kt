package dev.nasawa.configlauncher.ui

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.time.Instant

/**
 * #364 RW-5 (reflow-widgets.md §4.3, §9): what `{battery}`, `{batteryFraction}`, `{batteryState}` and `{nextAlarm}` read.
 * Only these five values: the battery's voltage, temperature and the like are not here, so a sticky intent that changes
 * only those is an equal value and the cards don't redraw.
 */
data class AmbientValues(
    val batteryPercent: Int? = null,
    val charging: Boolean = false,
    val full: Boolean = false,
    /** The charger is attached, or the status is `NOT_CHARGING` (plugged in but not taking charge). */
    val plugged: Boolean = false,
    val nextAlarm: Instant? = null,
) {
    data class Battery(val percent: Int?, val charging: Boolean, val full: Boolean, val plugged: Boolean)

    companion object {
        /** `ACTION_BATTERY_CHANGED` extras to values; no level or scale means no battery reading. */
        fun battery(level: Int, scale: Int, status: Int, plugged: Int = 0): Battery = Battery(
            if (level >= 0 && scale > 0) level * 100 / scale else null,
            status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL,
            status == BatteryManager.BATTERY_STATUS_FULL,
            status == BatteryManager.BATTERY_STATUS_NOT_CHARGING || plugged != 0,
        )
    }
}

/** The phone side of [AmbientSources], so tests bring fakes: registering a receiver, and the next alarm. */
interface AmbientPlatform {
    /** Registers for [action]; the sticky intent, when there is one, comes to [onIntent] first. The result unregisters. */
    fun register(action: String, onIntent: (Intent) -> Unit): () -> Unit
    fun nextAlarm(): Instant?
    /** The current sticky `ACTION_BATTERY_CHANGED`, read once and at once (no receiver), or null when there is none. */
    fun batteryNow(): Intent? = null
}

/**
 * Battery and next alarm for the cards. [start] registers the two receivers (home's `onStart`), [stop] unregisters them
 * (`onStop`): no receiver exists while home is stopped. [values] is a StateFlow, so an update that leaves the five values
 * equal emits nothing. No permission: both sources are open to any app.
 */
class AmbientSources(private val platform: AmbientPlatform) {
    private val state = MutableStateFlow(AmbientValues())
    val values: StateFlow<AmbientValues> get() = state
    private var undo: List<() -> Unit> = emptyList()

    val registered: Boolean get() = undo.isNotEmpty()

    init {
        // First composition can run before start()'s effect; read the sticky now so the card doesn't flash "—%".
        platform.batteryNow()?.let(::onBattery)
    }

    fun start() {
        if (registered) return
        state.update { it.copy(nextAlarm = platform.nextAlarm()) }
        // Re-read on start too: after a stop, broadcasts were missed and the first composition already happened.
        platform.batteryNow()?.let(::onBattery)
        undo = listOf(
            platform.register(Intent.ACTION_BATTERY_CHANGED, ::onBattery),
            platform.register(AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED) { state.update { v -> v.copy(nextAlarm = platform.nextAlarm()) } },
        )
    }

    fun stop() {
        undo.forEach { it() }
        undo = emptyList()
    }

    internal fun onBattery(i: Intent) {
        val reading = AmbientValues.battery(
            i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1), i.getIntExtra(BatteryManager.EXTRA_SCALE, -1),
            i.getIntExtra(BatteryManager.EXTRA_STATUS, -1), i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0))
        state.update { it.copy(batteryPercent = reading.percent, charging = reading.charging, full = reading.full, plugged = reading.plugged) }
    }
}

/** The real thing: dynamic receivers (a manifest receiver can't get these broadcasts) and `AlarmManager.getNextAlarmClock`. */
class AndroidAmbientPlatform(private val context: Context) : AmbientPlatform {
    override fun register(action: String, onIntent: (Intent) -> Unit): () -> Unit {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) { if (intent != null) onIntent(intent) }
        }
        // Both actions are protected system broadcasts, so only the system can send them. RECEIVER_EXPORTED is
        // required below API 33: ContextCompat.RECEIVER_NOT_EXPORTED would add
        // <pkg>.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION, and the sticky BATTERY_CHANGED (no sender uid) is then
        // denied, so a cold start shows no level until the next real change.
        ContextCompat.registerReceiver(context, receiver, IntentFilter(action), ContextCompat.RECEIVER_EXPORTED)
        return { runCatching { context.unregisterReceiver(receiver) } }
    }

    // A null receiver registers nothing and returns the sticky intent, so it needs no export flag.
    override fun batteryNow(): Intent? = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))

    override fun nextAlarm(): Instant? =
        context.getSystemService(AlarmManager::class.java)?.nextAlarmClock?.triggerTime?.let { Instant.ofEpochMilli(it) }
}

/** Starts [sources] when the screen starts and stops them when it stops; the values it holds, as State. */
@Composable
fun rememberAmbientValues(sources: AmbientSources): State<AmbientValues> {
    LifecycleStartEffect(sources) {
        sources.start()
        onStopOrDispose { sources.stop() }
    }
    return sources.values.collectAsStateWithLifecycle()
}

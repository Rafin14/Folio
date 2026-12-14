package dev.folio.scanner.ocr

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock

/** Only the UI process knows about interaction. It sends a count, never battery data, to workers. */
internal object OcrActivity {
    @Volatile private var lastInput = -5000L
    @Volatile var scanning = false

    fun interacted() { lastInput = SystemClock.elapsedRealtime() }
    fun recentlyActive() = SystemClock.elapsedRealtime() - lastInput < 5000L
}

/** Resource tiers, not marketing categories. Android reports class 0 when undeclared. */
internal enum class OcrTier(val ceiling: Int) {
    ENTRY(2), STANDARD(4), HIGH(6);

    companion object {
        fun estimate(cores: Int, lowRam: Boolean, memoryMiB: Long, performanceClass: Int): OcrTier = when {
            lowRam || cores < 4 || memoryMiB < 3584 -> ENTRY
            cores >= 8 && memoryMiB >= 6144 &&
                (performanceClass >= 33 || (performanceClass == 0 && memoryMiB >= 9216)) -> HIGH
            else -> STANDARD
        }
    }
}

internal data class OcrConditions(
    val cores: Int,
    val tier: OcrTier,
    val battery: Int?,
    val charging: Boolean,
    val saver: Boolean,
    val thermal: Int?,
    val scanning: Boolean,
    val interacting: Boolean
) {
    fun limit(): Int {
        val cpu = when {
            cores >= 8 -> 6
            cores >= 6 -> 4
            cores >= 4 -> 3
            else -> cores.coerceAtLeast(1)
        }
        val energy = when {
            battery == null || battery !in 0..100 -> 2
            battery <= 10 -> if (charging) 2 else 1
            battery <= 20 -> if (charging) 3 else 2
            battery <= 35 && !charging -> 3
            else -> 6
        }
        val heat = when {
            thermal == null -> 3 // Android 8 and 9 lack the thermal status API.
            thermal >= PowerManager.THERMAL_STATUS_SEVERE -> 1
            thermal >= PowerManager.THERMAL_STATUS_MODERATE -> 2
            thermal >= PowerManager.THERMAL_STATUS_LIGHT -> 3
            else -> 6
        }
        val load = when {
            saver || scanning -> 2
            interacting -> minOf(3, (cores - 1).coerceAtLeast(1))
            else -> 6
        }
        return minOf(cpu, tier.ceiling, energy, heat, load)
    }
}

private fun conditions(context: Context): OcrConditions {
    val power = context.getSystemService(PowerManager::class.java)
    // Read the sticky broadcast only at page boundaries. No polling or long-lived receiver.
    val battery = runCatching {
        context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    }.getOrNull()
    val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
    val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
    val percent = if (scale > 0 && level in 0..scale) (100L * level / scale).toInt() else null
    val status = battery?.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
    val plugged = (battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
    val cores = Runtime.getRuntime().availableProcessors()
    val manager = context.getSystemService(ActivityManager::class.java)
    val memory = ActivityManager.MemoryInfo()
    manager?.getMemoryInfo(memory)
    val tier = OcrTier.estimate(
        cores, manager?.isLowRamDevice != false, memory.totalMem / (1024 * 1024),
        if (Build.VERSION.SDK_INT >= 31) Build.VERSION.MEDIA_PERFORMANCE_CLASS else 0
    )
    return OcrConditions(
        cores = cores,
        tier = tier,
        battery = percent,
        charging = plugged && (status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL),
        saver = power?.isPowerSaveMode != false || memory.lowMemory,
        thermal = if (Build.VERSION.SDK_INT >= 29) runCatching { power?.currentThermalStatus }.getOrNull() else null,
        scanning = OcrActivity.scanning,
        interacting = OcrActivity.recentlyActive()
    )
}

/** One budget per sequential queue. Lower immediately, require sustained headroom before raising. */
internal class OcrThreadBudget {
    private var current = 0
    private var higherSince: Long? = null
    private var candidate = 0
    private var previousPage: Long? = null

    fun nextPage(context: Context): Int = select(conditions(context).limit(), SystemClock.elapsedRealtime())

    fun select(limit: Int, now: Long): Int {
        require(limit in 1..6)
        val since = higherSince
        val previous = previousPage
        previousPage = now
        when {
            previous == null || now - previous >= 60_000L || limit <= current -> {
                current = limit
                higherSince = null
            }
            since == null -> {
                higherSince = now
                candidate = limit
            }
            else -> {
                candidate = minOf(candidate, limit)
                if (now - since >= 5000L) {
                    current = candidate
                    higherSince = null
                }
            }
        }
        return current
    }
}

package com.droiddeck.launcher.session

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat

/**
 * Future Magic Deck: watches Android's thermal status (API 29+) and, when Smart thermal is on, polls the
 * battery temperature and thermal headroom every [SMART_PERIOD_MS]. [onChange] runs when the frame cap
 * should be recomputed; [onNotice] when the first throttle step should be announced.
 */
class ThermalMonitor(
    private val context: Context,
    private val onChange: () -> Unit,
    private val onNotice: () -> Unit,
) {
    private val power: PowerManager? = context.getSystemService(PowerManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    val smart = SmartThermalController()
    private var smartOn = false
    private var listening = false

    @Volatile
    var status = ThermalPolicy.STATUS_NONE
        private set

    private val listener: Any? = if (Build.VERSION.SDK_INT >= 29) {
        PowerManager.OnThermalStatusChangedListener { next ->
            if (next != status) {
                Log.i(TAG, "thermal status $status → $next")
                status = next
                onChange()
            }
        }
    } else null

    private val tick = object : Runnable {
        override fun run() {
            if (!smartOn) return
            val before = smart.cap
            val notice = smart.update(SystemClock.elapsedRealtime(), batteryC(), headroom(), status)
            if (smart.cap != before) {
                Log.i(TAG, "smart thermal: cap ${label(before)} → ${label(smart.cap)} (level ${smart.level})")
                onChange()
            }
            if (notice == SmartThermalController.Notice.THROTTLED) onNotice()
            main.postDelayed(this, SMART_PERIOD_MS)
        }
    }

    fun start() {
        val pm = power
        if (!listening && Build.VERSION.SDK_INT >= 29 && pm != null) {
            runCatching {
                status = pm.currentThermalStatus
                pm.addThermalStatusListener(ContextCompat.getMainExecutor(context),
                    listener as PowerManager.OnThermalStatusChangedListener)
                listening = true
            }.onFailure { Log.w(TAG, "no thermal status listener", it) }
        }
        refreshSmart()
    }

    fun stop() {
        main.removeCallbacks(tick)
        smartOn = false
        if (!listening || Build.VERSION.SDK_INT < 29) return
        runCatching { power?.removeThermalStatusListener(listener as PowerManager.OnThermalStatusChangedListener) }
        listening = false
    }

    /** Re-reads the Smart thermal setting; call after the toggle changes. */
    fun refreshSmart() {
        val on = SessionPrefs.smartThermal(context)
        if (on == smartOn) return
        smartOn = on
        main.removeCallbacks(tick)
        if (on) main.post(tick) else smart.reset()
    }

    fun smartCap(): Int = if (smartOn) smart.cap else 0
    fun smartLevel(): Int = if (smartOn) smart.level else 0

    fun batteryC(): Float? = runCatching {
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        SmartThermalController.batteryCelsius(battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE) ?: Int.MIN_VALUE)
    }.getOrNull()

    fun headroom(): Float? {
        val pm = power
        if (Build.VERSION.SDK_INT < 30 || pm == null) return null
        return runCatching { SmartThermalController.headroomOrNull(pm.getThermalHeadroom(HEADROOM_FORECAST_S)) }.getOrNull()
    }

    private fun label(cap: Int) = if (cap > 0) "$cap fps" else "none"

    companion object {
        private const val TAG = "ThermalMonitor"
        private const val HEADROOM_FORECAST_S = 10
        const val SMART_PERIOD_MS = 10_000L
    }
}

package com.dedanche.acapella

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.PowerManager
import java.util.Locale

data class ThermalProfile(
    val statusCode: Int,
    val label: String,
    val moderatePauseMs: Int,
    val severePauseMs: Int,
    val tempC: Float? = null
) {
    val tempLabel: String?
        get() = tempC?.let { String.format(Locale.US, "%.1f°C", it) }
}

object ThermalMonitor {
    private fun readBatteryTempC(context: Context): Float? = runCatching {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val raw = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
            ?: Int.MIN_VALUE
        if (raw != Int.MIN_VALUE && raw > 0) raw / 10f else null
    }.getOrNull()

    fun snapshot(context: Context): ThermalProfile {
        val tempC = readBatteryTempC(context)
        val status = runCatching {
            val pm = context.getSystemService(PowerManager::class.java)
            pm?.currentThermalStatus ?: PowerManager.THERMAL_STATUS_NONE
        }.getOrDefault(PowerManager.THERMAL_STATUS_NONE)

        return when (status) {
            PowerManager.THERMAL_STATUS_NONE -> ThermalProfile(
                statusCode = status,
                label = "NOMINAL",
                moderatePauseMs = 0,
                severePauseMs = 350,
                tempC = tempC
            )
            PowerManager.THERMAL_STATUS_LIGHT -> ThermalProfile(
                statusCode = status,
                label = "LIGHT",
                moderatePauseMs = 0,
                severePauseMs = 350,
                tempC = tempC
            )
            PowerManager.THERMAL_STATUS_MODERATE -> ThermalProfile(
                statusCode = status,
                label = "MODERATE",
                moderatePauseMs = 50,
                severePauseMs = 350,
                tempC = tempC
            )
            PowerManager.THERMAL_STATUS_SEVERE -> ThermalProfile(
                statusCode = status,
                label = "SEVERE",
                moderatePauseMs = 150,
                severePauseMs = 350,
                tempC = tempC
            )
            PowerManager.THERMAL_STATUS_CRITICAL,
            PowerManager.THERMAL_STATUS_EMERGENCY,
            PowerManager.THERMAL_STATUS_SHUTDOWN -> ThermalProfile(
                statusCode = status,
                label = "CRITICAL",
                moderatePauseMs = 400,
                severePauseMs = 800,
                tempC = tempC
            )
            else -> ThermalProfile(
                statusCode = status,
                label = "UNKNOWN",
                moderatePauseMs = 0,
                severePauseMs = 350,
                tempC = tempC
            )
        }
    }
}

package com.dedanche.acapella

import android.content.Context
import android.os.PowerManager

data class ThermalProfile(
    val statusCode: Int,
    val label: String,
    val moderatePauseMs: Int,
    val severePauseMs: Int
)

object ThermalMonitor {
    fun snapshot(context: Context): ThermalProfile {
        val status = runCatching {
            val pm = context.getSystemService(PowerManager::class.java)
            pm?.currentThermalStatus ?: PowerManager.THERMAL_STATUS_NONE
        }.getOrDefault(PowerManager.THERMAL_STATUS_NONE)

        return when (status) {
            PowerManager.THERMAL_STATUS_NONE -> ThermalProfile(
                statusCode = status,
                label = "NOMINAL",
                moderatePauseMs = 0,
                severePauseMs = 350
            )
            PowerManager.THERMAL_STATUS_LIGHT -> ThermalProfile(
                statusCode = status,
                label = "LIGHT",
                moderatePauseMs = 0,
                severePauseMs = 350
            )
            PowerManager.THERMAL_STATUS_MODERATE -> ThermalProfile(
                statusCode = status,
                label = "MODERATE",
                moderatePauseMs = 50,
                severePauseMs = 350
            )
            PowerManager.THERMAL_STATUS_SEVERE -> ThermalProfile(
                statusCode = status,
                label = "SEVERE",
                moderatePauseMs = 150,
                severePauseMs = 350
            )
            PowerManager.THERMAL_STATUS_CRITICAL,
            PowerManager.THERMAL_STATUS_EMERGENCY,
            PowerManager.THERMAL_STATUS_SHUTDOWN -> ThermalProfile(
                statusCode = status,
                label = "CRITICAL",
                moderatePauseMs = 400,
                severePauseMs = 800
            )
            else -> ThermalProfile(
                statusCode = status,
                label = "UNKNOWN",
                moderatePauseMs = 0,
                severePauseMs = 350
            )
        }
    }
}

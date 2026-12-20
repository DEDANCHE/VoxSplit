package com.dedanche.acapella

import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

data class ServiceRunState(
    val isRunning: Boolean = false,
    val isCancelling: Boolean = false,
    val isError: Boolean = false,
    val isCancelled: Boolean = false,
    val progressPct: Int = 0,
    val statusText: String = "PRET (4 THREADS / FP16)",
    val lastOutputName: String? = null,
    val lastOutputPath: String? = null,
    val lastMaster24Path: String? = null,
    val lastUri16: Uri? = null,
    val lastUri24: Uri? = null,
    val detectedBpm: Float? = null,
    val detectedKey: String? = null
)

object ServiceStatusBus {
    private val _state = MutableStateFlow(ServiceRunState())
    val state: StateFlow<ServiceRunState> = _state.asStateFlow()

    fun setStarting(status: String = "DÉMARRAGE…") {
        _state.value = ServiceRunState(
            isRunning = true,
            isCancelling = false,
            isError = false,
            isCancelled = false,
            progressPct = 0,
            statusText = status
        )
    }

    fun setCancelling() {
        val cur = _state.value
        if (!cur.isRunning) return
        _state.value = cur.copy(isCancelling = true, statusText = "ANNULATION…")
    }

    fun setProgress(pct: Int, status: String) {
        val cur = _state.value
        _state.value = cur.copy(
            isRunning = true,
            isError = false,
            isCancelled = false,
            progressPct = pct.coerceIn(0, 100),
            statusText = status
        )
    }

    fun setCompleted(
        outputFile: File,
        uri16: Uri?,
        master24File: File? = null,
        uri24: Uri? = null,
        bpm: Float? = null,
        key: String? = null
    ) {
        val analysisSuffix = buildString {
            if (bpm != null && bpm > 0f) {
                append(" | ")
                append(bpm.toInt())
                append(" BPM")
            }
            if (!key.isNullOrBlank() && key != "N/A") {
                append(" · ")
                append(key)
            }
        }
        _state.value = ServiceRunState(
            isRunning = false,
            isCancelling = false,
            isError = false,
            isCancelled = false,
            progressPct = 100,
            statusText = if (master24File != null) {
                "TERMINÉ : ${outputFile.name} (+24-BIT)$analysisSuffix"
            } else {
                "TERMINÉ : ${outputFile.name}$analysisSuffix"
            },
            lastOutputName = outputFile.name,
            lastOutputPath = outputFile.absolutePath,
            lastMaster24Path = master24File?.absolutePath,
            lastUri16 = uri16,
            lastUri24 = uri24,
            detectedBpm = bpm,
            detectedKey = key
        )
    }

    fun setCancelled(preservedOut16: File? = null, preservedUri16: Uri? = null) {
        val valid = preservedOut16?.takeIf { it.exists() && it.length() > 44L }
        _state.value = ServiceRunState(
            isRunning = false,
            isCancelling = false,
            isError = false,
            isCancelled = true,
            progressPct = if (valid != null) 100 else 0,
            statusText = if (valid != null) "ANNULÉ (16B CONSERVÉ)" else "ANNULÉ",
            lastOutputName = valid?.name,
            lastOutputPath = valid?.absolutePath,
            lastUri16 = if (valid != null) preservedUri16 else null
        )
    }

    fun setError(reason: String) {
        _state.value = ServiceRunState(
            isRunning = false,
            isCancelling = false,
            isError = true,
            isCancelled = false,
            progressPct = 0,
            statusText = "ERREUR : $reason"
        )
    }
}

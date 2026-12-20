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
    val statusText: String = "PRET (5 THREADS / XNNPACK)",
    val activeAudioName: String? = null,
    val liveThermalLabel: String? = null,
    val lastOutputName: String? = null,
    val lastOutputPath: String? = null,
    val lastMaster24Path: String? = null,
    val lastUri16: Uri? = null,
    val lastUri24: Uri? = null,
    val detectedBpm: Float? = null,
    val detectedKey: String? = null,
    val sourceFormatLabel: String? = null
)

object ServiceStatusBus {
    private val _state = MutableStateFlow(ServiceRunState())
    val state: StateFlow<ServiceRunState> = _state.asStateFlow()

    fun setStarting(
        status: String = "DÉMARRAGE…",
        audioName: String? = null,
        thermalLabel: String? = null
    ) {
        _state.value = ServiceRunState(
            isRunning = true,
            isCancelling = false,
            isError = false,
            isCancelled = false,
            progressPct = 0,
            statusText = status,
            activeAudioName = audioName,
            liveThermalLabel = thermalLabel
        )
    }

    fun setAnalysis(bpm: Float, key: String, sourceFormatLabel: String? = null) {
        val cur = _state.value
        _state.value = cur.copy(
            detectedBpm = bpm.takeIf { it > 0f },
            detectedKey = key.takeIf { it.isNotBlank() && it != "N/A" },
            sourceFormatLabel = sourceFormatLabel ?: cur.sourceFormatLabel
        )
    }

    fun setCancelling() {
        val cur = _state.value
        if (!cur.isRunning) return
        _state.value = cur.copy(isCancelling = true, statusText = "ANNULATION…")
    }

    fun setProgress(pct: Int, status: String, thermalLabel: String? = null) {
        val cur = _state.value
        _state.value = cur.copy(
            isRunning = true,
            isError = false,
            isCancelled = false,
            progressPct = pct.coerceIn(0, 100),
            statusText = status,
            liveThermalLabel = thermalLabel ?: cur.liveThermalLabel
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
        val cur = _state.value
        val finalBpm = bpm?.takeIf { it > 0f } ?: cur.detectedBpm
        val finalKey = key?.takeIf { it.isNotBlank() && it != "N/A" } ?: cur.detectedKey
        val analysisSuffix = buildString {
            if (finalBpm != null && finalBpm > 0f) {
                append(" | ")
                append(kotlin.math.round(finalBpm).toInt())
                append(" BPM")
            }
            if (!finalKey.isNullOrBlank() && finalKey != "N/A") {
                append(" · ")
                append(finalKey)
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
            activeAudioName = cur.activeAudioName,
            liveThermalLabel = cur.liveThermalLabel,
            lastOutputName = outputFile.name,
            lastOutputPath = outputFile.absolutePath,
            lastMaster24Path = master24File?.absolutePath,
            lastUri16 = uri16,
            lastUri24 = uri24,
            detectedBpm = finalBpm,
            detectedKey = finalKey,
            sourceFormatLabel = cur.sourceFormatLabel
        )
    }

    fun setCancelled(preservedOut16: File? = null, preservedUri16: Uri? = null) {
        val cur = _state.value
        val valid = preservedOut16?.takeIf { it.exists() && it.length() > 44L }
        _state.value = ServiceRunState(
            isRunning = false,
            isCancelling = false,
            isError = false,
            isCancelled = true,
            progressPct = if (valid != null) 100 else 0,
            statusText = if (valid != null) "ANNULÉ (16B CONSERVÉ)" else "ANNULÉ",
            activeAudioName = cur.activeAudioName,
            liveThermalLabel = cur.liveThermalLabel,
            lastOutputName = valid?.name,
            lastOutputPath = valid?.absolutePath,
            lastUri16 = if (valid != null) preservedUri16 else null,
            detectedBpm = cur.detectedBpm,
            detectedKey = cur.detectedKey,
            sourceFormatLabel = cur.sourceFormatLabel
        )
    }

    fun setError(reason: String) {
        val cur = _state.value
        _state.value = ServiceRunState(
            isRunning = false,
            isCancelling = false,
            isError = true,
            isCancelled = false,
            progressPct = 0,
            statusText = "ERREUR : $reason",
            activeAudioName = cur.activeAudioName,
            liveThermalLabel = cur.liveThermalLabel
        )
    }
}

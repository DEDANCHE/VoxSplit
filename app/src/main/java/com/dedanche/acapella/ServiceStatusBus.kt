package com.dedanche.acapella

import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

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
    val lastOutputUri: Uri? = null,
    val savedLocationLabel: String? = null,
    val detectedBpm: Float? = null,
    val detectedKey: String? = null,
    val sourceFormatLabel: String? = null
)

object ServiceStatusBus {
    private val _state = MutableStateFlow(ServiceRunState())
    val state: StateFlow<ServiceRunState> = _state.asStateFlow()

    fun resetIdle() {
        val cur = _state.value
        if (cur.isRunning || cur.isCancelling) return
        _state.value = ServiceRunState(liveThermalLabel = cur.liveThermalLabel)
    }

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
        outputName: String,
        outputUri: Uri?,
        savedLocationLabel: String? = null,
        bpm: Float? = null,
        key: String? = null
    ) {
        val cur = _state.value
        val finalBpm = bpm?.takeIf { it > 0f } ?: cur.detectedBpm
        val finalKey = key?.takeIf { it.isNotBlank() && it != "N/A" } ?: cur.detectedKey
        val locSuffix = if (!savedLocationLabel.isNullOrBlank()) " → $savedLocationLabel" else ""
        _state.value = ServiceRunState(
            isRunning = false,
            isCancelling = false,
            isError = false,
            isCancelled = false,
            progressPct = 100,
            statusText = "ENREGISTRÉ : $outputName$locSuffix",
            activeAudioName = cur.activeAudioName,
            liveThermalLabel = cur.liveThermalLabel,
            lastOutputName = outputName,
            lastOutputUri = outputUri,
            savedLocationLabel = savedLocationLabel,
            detectedBpm = finalBpm,
            detectedKey = finalKey,
            sourceFormatLabel = cur.sourceFormatLabel
        )
    }

    fun setCancelled() {
        val cur = _state.value
        _state.value = ServiceRunState(
            isRunning = false,
            isCancelling = false,
            isError = false,
            isCancelled = true,
            progressPct = 0,
            statusText = "ANNULÉ",
            activeAudioName = cur.activeAudioName,
            liveThermalLabel = cur.liveThermalLabel,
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
            liveThermalLabel = cur.liveThermalLabel,
            lastOutputName = cur.lastOutputName,
            lastOutputUri = cur.lastOutputUri,
            savedLocationLabel = cur.savedLocationLabel,
            detectedBpm = cur.detectedBpm,
            detectedKey = cur.detectedKey,
            sourceFormatLabel = cur.sourceFormatLabel
        )
    }
}

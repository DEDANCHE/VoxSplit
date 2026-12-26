package com.dedanche.acapella

import android.net.Uri
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class ServiceRunState(
    val isRunning: Boolean = false,
    val isCancelling: Boolean = false,
    val isError: Boolean = false,
    val isCancelled: Boolean = false,
    val progressPct: Int = 0,
    val statusText: String = "PRET (6T / BAL / XNNPACK)",
    val activeAudioName: String? = null,
    val liveThermalLabel: String? = null,
    val jobStartElapsedMs: Long? = null,
    val remainingUpdatedAtMs: Long? = null,
    val elapsedSec: Int? = null,
    val remainingSec: Int? = null,
    val lastOutputName: String? = null,
    val lastOutputUri: Uri? = null,
    val lastInstName: String? = null,
    val lastInstUri: Uri? = null,
    val savedLocationLabel: String? = null,
    val detectedBpm: Float? = null,
    val detectedKey: String? = null,
    val sourceFormatLabel: String? = null,
    val sourceDurationSec: Int? = null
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
        thermalLabel: String? = null,
        sourceDurationSec: Int? = null
    ) {
        _state.value = ServiceRunState(
            isRunning = true,
            isCancelling = false,
            isError = false,
            isCancelled = false,
            progressPct = 0,
            statusText = status,
            activeAudioName = audioName,
            liveThermalLabel = thermalLabel,
            jobStartElapsedMs = SystemClock.elapsedRealtime(),
            remainingUpdatedAtMs = null,
            elapsedSec = 0,
            remainingSec = null,
            sourceDurationSec = sourceDurationSec?.takeIf { it > 0 }
        )
    }

    fun setAnalysis(
        bpm: Float,
        key: String,
        sourceFormatLabel: String? = null,
        sourceDurationSec: Int? = null
    ) {
        val cur = _state.value
        _state.value = cur.copy(
            detectedBpm = bpm.takeIf { it > 0f },
            detectedKey = key.takeIf { it.isNotBlank() && it != "N/A" },
            sourceFormatLabel = sourceFormatLabel ?: cur.sourceFormatLabel,
            sourceDurationSec = sourceDurationSec?.takeIf { it > 0 } ?: cur.sourceDurationSec
        )
    }

    fun setCancelling() {
        val cur = _state.value
        if (!cur.isRunning) return
        _state.value = cur.copy(isCancelling = true, statusText = "ANNULATION…")
    }

    fun setProgress(
        pct: Int,
        status: String,
        thermalLabel: String? = null,
        elapsedSec: Int? = null,
        remainingSec: Int? = null
    ) {
        val cur = _state.value
        _state.value = cur.copy(
            isRunning = true,
            isError = false,
            isCancelled = false,
            progressPct = pct.coerceIn(0, 100),
            statusText = status,
            liveThermalLabel = thermalLabel ?: cur.liveThermalLabel,
            jobStartElapsedMs = cur.jobStartElapsedMs ?: SystemClock.elapsedRealtime(),
            remainingUpdatedAtMs = if (remainingSec != null) SystemClock.elapsedRealtime() else cur.remainingUpdatedAtMs,
            elapsedSec = elapsedSec ?: cur.elapsedSec,
            remainingSec = remainingSec ?: cur.remainingSec
        )
    }

    fun setCompleted(
        outputName: String,
        outputUri: Uri?,
        instName: String? = null,
        instUri: Uri? = null,
        savedLocationLabel: String? = null,
        elapsedSec: Int? = null,
        bpm: Float? = null,
        key: String? = null
    ) {
        val cur = _state.value
        val finalBpm = bpm?.takeIf { it > 0f } ?: cur.detectedBpm
        val finalKey = key?.takeIf { it.isNotBlank() && it != "N/A" } ?: cur.detectedKey
        val locSuffix = if (!savedLocationLabel.isNullOrBlank()) " → $savedLocationLabel" else ""
        val instSuffix = if (!instName.isNullOrBlank()) " (+INST)" else ""
        _state.value = ServiceRunState(
            isRunning = false,
            isCancelling = false,
            isError = false,
            isCancelled = false,
            progressPct = 100,
            statusText = "ENREGISTRÉ : $outputName$instSuffix$locSuffix",
            activeAudioName = cur.activeAudioName,
            liveThermalLabel = cur.liveThermalLabel,
            elapsedSec = elapsedSec ?: cur.elapsedSec,
            remainingSec = 0,
            lastOutputName = outputName,
            lastOutputUri = outputUri,
            lastInstName = instName,
            lastInstUri = instUri,
            savedLocationLabel = savedLocationLabel,
            detectedBpm = finalBpm,
            detectedKey = finalKey,
            sourceFormatLabel = cur.sourceFormatLabel,
            sourceDurationSec = cur.sourceDurationSec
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
            elapsedSec = cur.elapsedSec,
            remainingSec = null,
            detectedBpm = cur.detectedBpm,
            detectedKey = cur.detectedKey,
            sourceFormatLabel = cur.sourceFormatLabel,
            sourceDurationSec = cur.sourceDurationSec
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
            elapsedSec = cur.elapsedSec,
            remainingSec = null,
            lastOutputName = cur.lastOutputName,
            lastOutputUri = cur.lastOutputUri,
            lastInstName = cur.lastInstName,
            lastInstUri = cur.lastInstUri,
            savedLocationLabel = cur.savedLocationLabel,
            detectedBpm = cur.detectedBpm,
            detectedKey = cur.detectedKey,
            sourceFormatLabel = cur.sourceFormatLabel,
            sourceDurationSec = cur.sourceDurationSec
        )
    }
}

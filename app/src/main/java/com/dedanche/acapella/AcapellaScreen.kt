package com.dedanche.acapella

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

enum class ActivePreview { NONE, VOCALS, INSTRUMENTAL }

data class AcapellaUiState(
    val hp80Hz: Boolean = true,
    val intraThreads: Int = 8,
    val overlapMode: Int = 1,
    val turbo2x: Boolean = true,
    val useNnapi: Boolean = false,
    val softLimit: Boolean = true,
    val vocalGate: Boolean = false,
    val normalizePeak: Boolean = false,
    val includeTagsInName: Boolean = true,
    val isRunning: Boolean = false,
    val isCancelling: Boolean = false,
    val isError: Boolean = false,
    val progressPct: Int = 0,
    val statusText: String = "PRET (8T / BAL / XNNPACK)",
    val cpuSummary: String = "",
    val thermalLabel: String = "NOMINAL",
    val tempC: Float? = null,
    val speedRt: Float? = null,
    val batchIndex: Int = 0,
    val batchTotal: Int = 1,
    val jobStartElapsedMs: Long? = null,
    val remainingUpdatedAtMs: Long? = null,
    val elapsedSec: Int? = null,
    val remainingSec: Int? = null,
    val selectedAudioName: String? = null,
    val selectedAudioCount: Int = 0,
    val isQuickAnalyzing: Boolean = false,
    val selectedOutputLabel: String? = null,
    val hasOutputFolder: Boolean = false,
    val selectedModelName: String? = null,
    val detectedBpm: Float? = null,
    val detectedKey: String? = null,
    val sourceFormatLabel: String? = null,
    val sourceDurationSec: Int? = null,
    val lastOutputName: String? = null,
    val lastInstName: String? = null,
    val activePreview: ActivePreview = ActivePreview.NONE,
    val isPreviewPreparing: Boolean = false
)

@Composable
fun AcapellaScreen(
    state: AcapellaUiState,
    onOpenAbout: () -> Unit = {},
    onPickAudio: () -> Unit = {},
    onQuickAnalyze: () -> Unit = {},
    onPickOutputFolder: () -> Unit = {},
    onOpenOutputFolder: () -> Unit = {},
    onPickModel: () -> Unit = {},
    onSelectThreads: (Int) -> Unit = {},
    onSelectOverlap: (Int) -> Unit = {},
    onToggleHp80Hz: () -> Unit = {},
    onToggleTurbo2x: () -> Unit = {},
    onToggleNnapi: () -> Unit = {},
    onToggleSoftLimit: () -> Unit = {},
    onToggleVocalGate: () -> Unit = {},
    onToggleNormalizePeak: () -> Unit = {},
    onToggleIncludeTags: () -> Unit = {},
    onTogglePreviewVox: () -> Unit = {},
    onTogglePreviewInst: () -> Unit = {},
    onSeekPreview: (Int) -> Unit = {},
    getPreviewProgress: () -> Pair<Int, Int> = { 0 to 0 },
    onShareVox: () -> Unit = {},
    onShareInst: () -> Unit = {},
    onStopSplit: () -> Unit = {},
    onStartSplit: () -> Unit = {}
) {
    val bg = Color.Black
    val fg = Color.White
    val errorColor = Color(0xFFFF5252)
    val thermalColor = when (state.thermalLabel) {
        "SEVERE", "CRITICAL" -> errorColor
        "MODERATE" -> Color(0xFFFFB74D)
        else -> fg.copy(alpha = 0.75f)
    }

    var nowElapsedMs by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(state.isRunning, state.jobStartElapsedMs) {
        if (state.isRunning) {
            while (true) {
                nowElapsedMs = SystemClock.elapsedRealtime()
                delay(1000L)
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(bg)
            .systemBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "VOXSPLIT P8P // v1.0.12",
                color = fg,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 14.sp
            )
            Box(
                modifier = Modifier
                    .border(1.dp, fg, RoundedCornerShape(2.dp))
                    .clickable(onClick = onOpenAbout)
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            ) {
                Text(
                    text = "ABOUT",
                    color = fg,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 10.sp
                )
            }
        }
        Text(
            text = buildString {
                if (state.cpuSummary.isNotBlank()) {
                    append(state.cpuSummary)
                    append(" | ")
                }
                state.tempC?.let {
                    append(String.format(java.util.Locale.US, "%.1f°C", it))
                    append(" | ")
                }
                append("THERM: ")
                append(state.thermalLabel)
                if (state.batchTotal > 1 && state.isRunning) {
                    append(" | LOT ${state.batchIndex + 1}/${state.batchTotal}")
                }
            },
            color = thermalColor,
            fontFamily = FontFamily.Monospace,
            fontSize = 10.sp
        )

        val statusBorder = if (state.isError) errorColor else fg
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, statusBorder, RoundedCornerShape(2.dp))
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = state.statusText,
                color = if (state.isError) errorColor else fg,
                fontFamily = FontFamily.Monospace,
                fontSize = 12.sp
            )
            if (state.isRunning) {
                LinearProgressIndicator(
                    progress = { (state.progressPct.coerceIn(0, 100)) / 100f },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(5.dp),
                    color = fg,
                    trackColor = Color.DarkGray
                )
                val liveElapsedSec = state.jobStartElapsedMs?.let { startMs ->
                    ((nowElapsedMs - startMs) / 1000L).toInt().coerceAtLeast(state.elapsedSec ?: 0)
                } ?: state.elapsedSec ?: 0
                val liveRemainingSec = state.remainingSec?.let { baseRem ->
                    val sinceUpdate = state.remainingUpdatedAtMs?.let { updMs ->
                        ((nowElapsedMs - updMs) / 1000L).toInt().coerceAtLeast(0)
                    } ?: 0
                    (baseRem - sinceUpdate).coerceAtLeast(0)
                }
                val elapsedText = formatDuration(liveElapsedSec)
                val remText = liveRemainingSec?.let { formatDuration(it) } ?: "--:--"
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "ÉCOULÉ : $elapsedText",
                        color = fg.copy(alpha = 0.85f),
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 11.sp
                    )
                    state.speedRt?.takeIf { it > 0f }?.let { rt ->
                        Text(
                            text = String.format(java.util.Locale.US, "%.1f× RT", rt),
                            color = fg.copy(alpha = 0.9f),
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 11.sp
                        )
                    }
                    Text(
                        text = "RESTANT : $remText",
                        color = fg.copy(alpha = 0.85f),
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 11.sp
                    )
                }
            } else if (state.elapsedSec != null && state.lastOutputName != null) {
                Text(
                    text = "DURÉE TOTALE : ${formatDuration(state.elapsedSec)}",
                    color = fg.copy(alpha = 0.8f),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp
                )
            }
            if ((state.detectedBpm != null && state.detectedBpm > 0f) ||
                (!state.detectedKey.isNullOrBlank() && state.detectedKey != "N/A") ||
                !state.sourceFormatLabel.isNullOrBlank() ||
                (state.sourceDurationSec != null && state.sourceDurationSec > 0)
            ) {
                val badge = buildList {
                    if (!state.sourceFormatLabel.isNullOrBlank()) add("SRC: ${state.sourceFormatLabel}")
                    state.sourceDurationSec?.takeIf { it > 0 }?.let { add("DUR: ${formatDuration(it)}") }
                    state.detectedBpm?.takeIf { it > 0f }?.let { add("${it.roundToInt()} BPM") }
                    state.detectedKey?.takeIf { it.isNotBlank() && it != "N/A" }?.let { k ->
                        val formatted = CamelotWheel.formatBadge(k) ?: k
                        add("KEY: $formatted")
                    }
                }.joinToString("  |  ")
                Text(
                    text = badge,
                    color = fg,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp
                )
            }
        }

        SectionLabel("SOURCE & SORTIE (VOIX + INST / FORMAT ORIGINAL)", fg)
        PickerRow(
            prefix = "AUDIO",
            value = state.selectedAudioName ?: "CHOISIR 1 OU + FICHIERS AUDIO",
            selected = state.selectedAudioName != null,
            enabled = !state.isRunning,
            fg = fg,
            trailingTag = when {
                state.selectedAudioCount > 1 -> "${state.selectedAudioCount} FICH."
                else -> state.sourceDurationSec?.takeIf { it > 0 }?.let { formatDuration(it) }
            },
            onClick = onPickAudio
        )
        if (state.selectedAudioCount >= 1 && !state.isRunning) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, if (state.isQuickAnalyzing) Color.DarkGray else fg, RoundedCornerShape(2.dp))
                    .clickable(enabled = !state.isQuickAnalyzing, onClick = onQuickAnalyze)
                    .padding(vertical = 8.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (state.isQuickAnalyzing) "ANALYSE BPM / KEY…" else "ANALYSER BPM / KEY",
                    color = if (state.isQuickAnalyzing) Color.DarkGray else fg,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp
                )
            }
        }
        PickerRow(
            prefix = "DOSSIER",
            value = state.selectedOutputLabel ?: "CHOISIR DOSSIER DE SORTIE",
            selected = state.selectedOutputLabel != null,
            enabled = !state.isRunning,
            fg = fg,
            onClick = onPickOutputFolder
        )
        PickerRow(
            prefix = "MODEL",
            value = state.selectedModelName ?: "CHOISIR MODÈLE .ORT/.ONNX",
            selected = state.selectedModelName != null,
            enabled = !state.isRunning,
            fg = fg,
            onClick = onPickModel
        )

        SectionLabel("THREADS", fg)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf(4, 6, 8, 9).forEach { threads ->
                ChipButton(
                    label = "${threads}T",
                    selected = state.intraThreads == threads,
                    enabled = !state.isRunning,
                    fg = fg,
                    onClick = { onSelectThreads(threads) },
                    modifier = Modifier.weight(1f)
                )
            }
        }

        SectionLabel("OVERLAP / QUALITÉ", fg)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf(0 to "FAST", 1 to "BAL", 2 to "HIGH").forEach { (mode, label) ->
                ChipButton(
                    label = label,
                    selected = state.overlapMode == mode,
                    enabled = !state.isRunning,
                    fg = fg,
                    onClick = { onSelectOverlap(mode) },
                    modifier = Modifier.weight(1f)
                )
            }
        }

        SectionLabel("OPTIONS", fg)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ChipButton(
                label = if (state.hp80Hz) "HP 80HZ" else "HP OFF",
                selected = state.hp80Hz,
                enabled = !state.isRunning,
                fg = fg,
                onClick = onToggleHp80Hz,
                modifier = Modifier.weight(1f)
            )
            ChipButton(
                label = if (state.turbo2x) "TURBO 2×" else "1×",
                selected = state.turbo2x,
                enabled = !state.isRunning,
                fg = fg,
                onClick = onToggleTurbo2x,
                modifier = Modifier.weight(1f)
            )
            ChipButton(
                label = if (state.useNnapi) "NNAPI : ON" else "NNAPI",
                selected = state.useNnapi,
                enabled = !state.isRunning,
                fg = fg,
                onClick = onToggleNnapi,
                modifier = Modifier.weight(1f)
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ChipButton(
                label = if (state.softLimit) "LIMITER" else "LIM OFF",
                selected = state.softLimit,
                enabled = !state.isRunning,
                fg = fg,
                onClick = onToggleSoftLimit,
                modifier = Modifier.weight(1f)
            )
            ChipButton(
                label = if (state.vocalGate) "GATE -45dB" else "GATE OFF",
                selected = state.vocalGate,
                enabled = !state.isRunning,
                fg = fg,
                onClick = onToggleVocalGate,
                modifier = Modifier.weight(1f)
            )
            ChipButton(
                label = if (state.normalizePeak) "NORM -1dB" else "NORM OFF",
                selected = state.normalizePeak,
                enabled = !state.isRunning,
                fg = fg,
                onClick = onToggleNormalizePeak,
                modifier = Modifier.weight(1f)
            )
        }
        ChipButton(
            label = if (state.includeTagsInName) "TAGS NOM (BPM/KEY/CAMELOT) : ON" else "TAGS NOM : OFF",
            selected = state.includeTagsInName,
            enabled = !state.isRunning,
            fg = fg,
            onClick = onToggleIncludeTags,
            modifier = Modifier.fillMaxWidth()
        )

        // Primary large action button
        if (state.isRunning) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 64.dp)
                    .border(2.dp, if (state.isCancelling) Color.DarkGray else fg, RoundedCornerShape(3.dp))
                    .background(Color.Transparent)
                    .clickable(enabled = !state.isCancelling, onClick = onStopSplit)
                    .padding(vertical = 20.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (state.isCancelling) "STOPPING…" else "STOP  (${state.progressPct}%)",
                    color = if (state.isCancelling) Color.DarkGray else fg,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp
                )
            }
        } else {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 64.dp)
                    .border(2.dp, fg, RoundedCornerShape(3.dp))
                    .background(fg)
                    .clickable(onClick = onStartSplit)
                    .padding(vertical = 20.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "EXTRACT ACAPELLA",
                    color = bg,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp
                )
            }
        }

        if (state.hasOutputFolder) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, fg, RoundedCornerShape(2.dp))
                    .clickable(onClick = onOpenOutputFolder)
                    .padding(vertical = 11.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "OUVRIR DOSSIER DE DESTINATION",
                    color = fg,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp
                )
            }
        }

        if (state.lastOutputName != null && !state.isRunning) {
            val voxPlaying = state.activePreview == ActivePreview.VOCALS
            val instPlaying = state.activePreview == ActivePreview.INSTRUMENTAL
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ChipButton(
                    label = when {
                        state.isPreviewPreparing && voxPlaying -> "LOADING…"
                        voxPlaying -> "STOP VOX"
                        else -> "PREVIEW VOX"
                    },
                    selected = voxPlaying && !state.isPreviewPreparing,
                    enabled = !state.isPreviewPreparing,
                    fg = fg,
                    onClick = onTogglePreviewVox,
                    modifier = Modifier.weight(1f)
                )
                ChipButton(
                    label = when {
                        state.isPreviewPreparing && instPlaying -> "LOADING…"
                        instPlaying -> "STOP INST"
                        else -> "PREVIEW INST"
                    },
                    selected = instPlaying && !state.isPreviewPreparing,
                    enabled = !state.isPreviewPreparing && state.lastInstName != null,
                    fg = fg,
                    onClick = onTogglePreviewInst,
                    modifier = Modifier.weight(1f)
                )
            }
            if (state.activePreview != ActivePreview.NONE && !state.isPreviewPreparing) {
                var posMs by remember { mutableIntStateOf(0) }
                var durMs by remember { mutableIntStateOf(0) }
                LaunchedEffect(state.activePreview) {
                    while (true) {
                        val (p, d) = getPreviewProgress()
                        posMs = p.coerceAtLeast(0)
                        durMs = d.coerceAtLeast(0)
                        delay(250L)
                    }
                }
                val safeDur = durMs.coerceAtLeast(1)
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Slider(
                        value = (posMs.toFloat() / safeDur.toFloat()).coerceIn(0f, 1f),
                        onValueChange = { frac ->
                            val target = (frac * safeDur).toInt()
                            posMs = target
                            onSeekPreview(target)
                        },
                        colors = SliderDefaults.colors(
                            thumbColor = fg,
                            activeTrackColor = fg,
                            inactiveTrackColor = Color.DarkGray
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = formatDuration(posMs / 1000),
                            color = fg.copy(alpha = 0.8f),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp
                        )
                        Text(
                            text = if (state.activePreview == ActivePreview.VOCALS) "A/B : VOIX" else "A/B : INST",
                            color = fg.copy(alpha = 0.7f),
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 10.sp
                        )
                        Text(
                            text = formatDuration(durMs / 1000),
                            color = fg.copy(alpha = 0.8f),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp
                        )
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ChipButton(
                    label = "SHARE VOX",
                    selected = false,
                    enabled = true,
                    fg = fg,
                    onClick = onShareVox,
                    modifier = Modifier.weight(1f)
                )
                ChipButton(
                    label = "SHARE INST",
                    selected = false,
                    enabled = state.lastInstName != null,
                    fg = fg,
                    onClick = onShareInst,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

private fun formatDuration(totalSeconds: Int): String {
    val s = totalSeconds.coerceAtLeast(0)
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = s % 60
    return if (h > 0) {
        "${h}:${m.toString().padStart(2, '0')}:${sec.toString().padStart(2, '0')}"
    } else {
        "${m.toString().padStart(2, '0')}:${sec.toString().padStart(2, '0')}"
    }
}

@Composable
private fun SectionLabel(text: String, fg: Color) {
    Text(
        text = text,
        color = fg.copy(alpha = 0.7f),
        fontFamily = FontFamily.Monospace,
        fontSize = 10.sp
    )
}

@Composable
private fun PickerRow(
    prefix: String,
    value: String,
    selected: Boolean,
    enabled: Boolean,
    fg: Color,
    trailingTag: String? = null,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, if (enabled) fg else Color.DarkGray, RoundedCornerShape(2.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 9.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "$prefix:",
            color = fg.copy(alpha = 0.7f),
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            fontSize = 11.sp
        )
        Text(
            text = value,
            color = when {
                !enabled -> Color.DarkGray
                selected -> fg
                else -> fg.copy(alpha = 0.6f)
            },
            fontFamily = FontFamily.Monospace,
            fontSize = 11.sp,
            textAlign = TextAlign.End,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .padding(start = 8.dp)
        )
        if (!trailingTag.isNullOrBlank()) {
            Text(
                text = trailingTag,
                color = if (enabled) fg.copy(alpha = 0.85f) else Color.DarkGray,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 11.sp,
                modifier = Modifier.padding(start = 8.dp)
            )
        }
    }
}

@Composable
private fun ChipButton(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    fg: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .border(
                1.dp,
                when {
                    selected -> fg
                    enabled -> fg
                    else -> Color.DarkGray
                },
                RoundedCornerShape(2.dp)
            )
            .background(if (selected) fg else Color.Transparent)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 9.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = when {
                selected -> Color.Black
                enabled -> fg
                else -> Color.DarkGray
            },
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            fontSize = 11.sp
        )
    }
}

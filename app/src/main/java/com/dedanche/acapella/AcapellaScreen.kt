package com.dedanche.acapella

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

data class AcapellaUiState(
    val prismMode: Boolean = false,
    val hp80Hz: Boolean = true,
    val intraThreads: Int = 5,
    val overlapMode: Int = 1,
    val isRunning: Boolean = false,
    val isCancelling: Boolean = false,
    val isError: Boolean = false,
    val progressPct: Int = 0,
    val statusText: String = "PRET (5 THREADS / XNNPACK)",
    val cpuSummary: String = "",
    val thermalLabel: String = "NOMINAL",
    val selectedAudioName: String? = null,
    val selectedOutputLabel: String? = null,
    val selectedModelName: String? = null,
    val detectedBpm: Float? = null,
    val detectedKey: String? = null,
    val sourceFormatLabel: String? = null,
    val lastOutputName: String? = null,
    val isPreviewPlaying: Boolean = false,
    val isPreviewPreparing: Boolean = false
)

@Composable
fun AcapellaScreen(
    state: AcapellaUiState,
    onOpenAbout: () -> Unit = {},
    onPickAudio: () -> Unit = {},
    onPickOutputFolder: () -> Unit = {},
    onPickModel: () -> Unit = {},
    onSelectThreads: (Int) -> Unit = {},
    onSelectOverlap: (Int) -> Unit = {},
    onToggleHp80Hz: () -> Unit = {},
    onTogglePrismMode: () -> Unit = {},
    onTogglePreview: () -> Unit = {},
    onShare: () -> Unit = {},
    onStopSplit: () -> Unit = {},
    onStartSplit: () -> Unit = {}
) {
    val bg = Color.Black
    val fg = Color.White
    val borderColor = if (state.prismMode) Color(0xFF00E5FF) else Color.White
    val accent = if (state.prismMode) Color(0xFFFF00E5) else Color.White
    val errorColor = Color(0xFFFF5252)
    val thermalColor = when (state.thermalLabel) {
        "SEVERE", "CRITICAL" -> errorColor
        "MODERATE" -> Color(0xFFFFB74D)
        else -> fg.copy(alpha = 0.75f)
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
                text = "VOXSPLIT P8P // v1.0.9",
                color = fg,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 14.sp
            )
            Box(
                modifier = Modifier
                    .border(1.dp, borderColor, RoundedCornerShape(2.dp))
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
                append("THERM: ")
                append(state.thermalLabel)
            },
            color = thermalColor,
            fontFamily = FontFamily.Monospace,
            fontSize = 10.sp
        )

        val statusBorder = if (state.isError) errorColor else borderColor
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
                        .height(4.dp),
                    color = accent,
                    trackColor = Color.DarkGray
                )
            }
            if ((state.detectedBpm != null && state.detectedBpm > 0f) ||
                (!state.detectedKey.isNullOrBlank() && state.detectedKey != "N/A") ||
                !state.sourceFormatLabel.isNullOrBlank()
            ) {
                val badge = buildList {
                    if (!state.sourceFormatLabel.isNullOrBlank()) add("SRC: ${state.sourceFormatLabel}")
                    state.detectedBpm?.takeIf { it > 0f }?.let { add("${it.roundToInt()} BPM") }
                    state.detectedKey?.takeIf { it.isNotBlank() && it != "N/A" }?.let { add("KEY: $it") }
                }.joinToString("  |  ")
                Text(
                    text = badge,
                    color = accent,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp
                )
            }
        }

        SectionLabel("SOURCE & SORTIE (FORMAT ORIGINAL)", fg)
        PickerRow(
            prefix = "AUDIO",
            value = state.selectedAudioName ?: "CHOISIR FICHIER AUDIO",
            selected = state.selectedAudioName != null,
            enabled = !state.isRunning,
            border = borderColor,
            fg = fg,
            onClick = onPickAudio
        )
        PickerRow(
            prefix = "DOSSIER",
            value = state.selectedOutputLabel ?: "CHOISIR DOSSIER DE SORTIE",
            selected = state.selectedOutputLabel != null,
            enabled = !state.isRunning,
            border = borderColor,
            fg = fg,
            onClick = onPickOutputFolder
        )
        PickerRow(
            prefix = "MODEL",
            value = state.selectedModelName ?: "CHOISIR MODÈLE .ORT/.ONNX",
            selected = state.selectedModelName != null,
            enabled = !state.isRunning,
            border = borderColor,
            fg = fg,
            onClick = onPickModel
        )

        SectionLabel("THREADS", fg)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf(2, 4, 5, 6).forEach { threads ->
                ChipButton(
                    label = "${threads}T",
                    selected = state.intraThreads == threads,
                    enabled = !state.isRunning,
                    border = borderColor,
                    accent = accent,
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
                    border = borderColor,
                    accent = accent,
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
                label = "HP 80HZ",
                selected = state.hp80Hz,
                enabled = !state.isRunning,
                border = borderColor,
                accent = accent,
                fg = fg,
                onClick = onToggleHp80Hz,
                modifier = Modifier.weight(1f)
            )
            ChipButton(
                label = "PRISM",
                selected = state.prismMode,
                enabled = true,
                border = borderColor,
                accent = accent,
                fg = fg,
                onClick = onTogglePrismMode,
                modifier = Modifier.weight(1f)
            )
        }

        if (state.isRunning) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, if (state.isCancelling) Color.DarkGray else accent, RoundedCornerShape(2.dp))
                    .clickable(enabled = !state.isCancelling, onClick = onStopSplit)
                    .padding(vertical = 12.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (state.isCancelling) "STOPPING…" else "STOP (${state.progressPct}%)",
                    color = if (state.isCancelling) Color.DarkGray else fg,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 12.sp
                )
            }
        } else {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, borderColor, RoundedCornerShape(2.dp))
                    .clickable(onClick = onStartSplit)
                    .padding(vertical = 12.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "EXTRACT ACAPELLA",
                    color = fg,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 12.sp
                )
            }
        }

        if (state.lastOutputName != null && !state.isRunning) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val previewLabel = when {
                    state.isPreviewPreparing -> "LOADING…"
                    state.isPreviewPlaying -> "STOP PREVIEW"
                    else -> "PREVIEW"
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .border(1.dp, if (state.isPreviewPlaying) accent else borderColor, RoundedCornerShape(2.dp))
                        .background(if (state.isPreviewPlaying) accent else Color.Transparent)
                        .clickable(enabled = !state.isPreviewPreparing, onClick = onTogglePreview)
                        .padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = previewLabel,
                        color = if (state.isPreviewPlaying) Color.Black else fg,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 11.sp
                    )
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .border(1.dp, borderColor, RoundedCornerShape(2.dp))
                        .clickable(onClick = onShare)
                        .padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "SHARE WAV",
                        color = fg,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 11.sp
                    )
                }
            }
        }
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
    border: Color,
    fg: Color,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, if (enabled) border else Color.DarkGray, RoundedCornerShape(2.dp))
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
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 8.dp)
        )
    }
}

@Composable
private fun ChipButton(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    border: Color,
    accent: Color,
    fg: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .border(
                1.dp,
                when {
                    selected -> accent
                    enabled -> border
                    else -> Color.DarkGray
                },
                RoundedCornerShape(2.dp)
            )
            .background(if (selected) accent else Color.Transparent)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 8.dp),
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

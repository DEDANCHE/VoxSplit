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

data class AcapellaUiState(
    val prismMode: Boolean = false,
    val hp80Hz: Boolean = true,
    val export24b: Boolean = false,
    val intraThreads: Int = 4,
    val chunkSec: Int = 8,
    val isRunning: Boolean = false,
    val isCancelling: Boolean = false,
    val isError: Boolean = false,
    val progressPct: Int = 0,
    val statusText: String = "PRET (4 THREADS / FP16)",
    val cpuSummary: String = "",
    val thermalLabel: String = "NOMINAL",
    val selectedAudioName: String? = null,
    val selectedModelName: String? = null,
    val detectedBpm: Float? = null,
    val detectedKey: String? = null,
    val sourceFormatLabel: String? = null,
    val lastOutputPath: String? = null,
    val lastMaster24Path: String? = null,
    val activePreviewSlot: PreviewSlot = PreviewSlot.NONE,
    val isPreviewPreparing: Boolean = false
)

@Composable
fun AcapellaScreen(
    state: AcapellaUiState,
    onOpenAbout: () -> Unit = {},
    onPickAudio: () -> Unit = {},
    onPickModel: () -> Unit = {},
    onSelectThreads: (Int) -> Unit = {},
    onSelectChunkSec: (Int) -> Unit = {},
    onToggleHp80Hz: () -> Unit = {},
    onToggleExport24b: () -> Unit = {},
    onTogglePrismMode: () -> Unit = {},
    onTogglePreview16b: () -> Unit = {},
    onTogglePreview24b: () -> Unit = {},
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
                text = "VOXSPLIT P8P // v1.0.3",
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
                    state.detectedBpm?.takeIf { it > 0f }?.let { add("${kotlin.math.round(it).toInt()} BPM") }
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

        SectionLabel("SOURCES (SAF)", fg)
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
            prefix = "MODEL",
            value = state.selectedModelName ?: "CHOISIR MODÈLE .ORT",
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

        SectionLabel("CHUNK", fg)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf(6, 8, 10).forEach { sec ->
                ChipButton(
                    label = "${sec}S",
                    selected = state.chunkSec == sec,
                    enabled = !state.isRunning,
                    border = borderColor,
                    accent = accent,
                    fg = fg,
                    onClick = { onSelectChunkSec(sec) },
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
                label = "24-BIT",
                selected = state.export24b,
                enabled = !state.isRunning,
                border = borderColor,
                accent = accent,
                fg = fg,
                onClick = onToggleExport24b,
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

        if (state.lastOutputPath != null || state.lastMaster24Path != null) {
            SectionLabel("PREVIEW A/B", fg)
            val playing16 = state.activePreviewSlot == PreviewSlot.STEM_16B
            val playing24 = state.activePreviewSlot == PreviewSlot.MASTER_24B
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val primaryLabel = state.sourceFormatLabel?.replace(" ", "") ?: "STEM"
                PreviewSlotButton(
                    label = if (playing16) "STOP A" else "A: $primaryLabel",
                    enabled = !state.isRunning && !state.isPreviewPreparing && state.lastOutputPath != null,
                    active = playing16,
                    border = borderColor,
                    accent = accent,
                    fg = fg,
                    onClick = onTogglePreview16b,
                    modifier = Modifier.weight(1f)
                )
                PreviewSlotButton(
                    label = if (playing24) "STOP 24B" else "B: 24B/48K",
                    enabled = !state.isRunning && !state.isPreviewPreparing && state.lastMaster24Path != null,
                    active = playing24,
                    border = borderColor,
                    accent = accent,
                    fg = fg,
                    onClick = onTogglePreview24b,
                    modifier = Modifier.weight(1f)
                )
            }
            val shareLabel = if (state.activePreviewSlot == PreviewSlot.MASTER_24B && state.lastMaster24Path != null) {
                "SHARE 24B WAV"
            } else {
                "SHARE 16B WAV"
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, borderColor, RoundedCornerShape(2.dp))
                    .clickable(enabled = !state.isRunning, onClick = onShare)
                    .padding(vertical = 10.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = shareLabel,
                    color = if (!state.isRunning) fg else Color.DarkGray,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp
                )
            }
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

@Composable
private fun PreviewSlotButton(
    label: String,
    enabled: Boolean,
    active: Boolean,
    border: Color,
    accent: Color,
    fg: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .border(1.dp, if (active) accent else if (enabled) border else Color.DarkGray, RoundedCornerShape(2.dp))
            .background(if (active) accent else Color.Transparent)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = when {
                active -> Color.Black
                enabled -> fg
                else -> Color.DarkGray
            },
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            fontSize = 11.sp
        )
    }
}

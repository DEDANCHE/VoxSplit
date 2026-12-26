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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun AboutScreen(
    prismMode: Boolean,
    onBack: () -> Unit
) {
    val bg = Color.Black
    val fg = Color.White
    val borderColor = if (prismMode) Color(0xFF00E5FF) else Color.White
    val accent = if (prismMode) Color(0xFFFF00E5) else Color.White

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
            Box(
                modifier = Modifier
                    .border(1.dp, borderColor, RoundedCornerShape(2.dp))
                    .clickable(onClick = onBack)
                    .padding(horizontal = 10.dp, vertical = 6.dp)
            ) {
                Text(
                    text = "← RETOUR",
                    color = fg,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp
                )
            }
            Text(
                text = "ABOUT // CREDITS",
                color = accent,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 13.sp
            )
        }

        CreditCard(
            title = "APPLICATION",
            borderColor = borderColor,
            fg = fg,
            lines = listOf(
                "VoxSplitP8P v1.0.9",
                "Auteur : André (DEDANCHE)",
                "Licence : GNU GPL-3.0",
                "VIBECODED WITH GEMINI",
                "Repo : github.com/DEDANCHE/VoxSplit",
                "Séparation vocale hors ligne arm64-v8a"
            )
        )

        CreditCard(
            title = "MODÈLES IA & SÉPARATION VOCALE",
            borderColor = borderColor,
            fg = fg,
            lines = listOf(
                "• Kim_Vocal_2 (MDX-Net) — Kimberley Jensen",
                "• Ultimate Vocal Remover (UVR5) — Anjok07, aufr33, TRvlvr",
                "  (UVR-MDX-NET-Voc_FT, UVR_MDXNET_Main)",
                "• KUIELab — Architecture MDX-Net (kuielab/mdx-net)",
                "• Miroirs ONNX Hugging Face : aaatmy, notabilia"
            )
        )

        CreditCard(
            title = "RUNTIMES & FRAMEWORKS OPEN SOURCE",
            borderColor = borderColor,
            fg = fg,
            lines = listOf(
                "• Microsoft ONNX Runtime Mobile (v1.32.0) — Licence MIT",
                "• Android Jetpack Compose & AndroidX — Apache 2.0",
                "• Kotlin & Kotlinx Coroutines (JetBrains) — Apache 2.0",
                "• Android NDK / MediaCodec / MediaStore — AOSP"
            )
        )

        CreditCard(
            title = "DSP C++20 & ANALYSE AUDIO",
            borderColor = borderColor,
            fg = fg,
            lines = listOf(
                "• STFT / iSTFT Stockham mixte-radix cachée (n_fft=6144/7680)",
                "• Goertzel fenêtré Hann C2–B5 + Krumhansl-Schmuckler (Key)",
                "• Détecteur BPM 2 bandes percussives + peigne & prior Ellis",
                "• Rééchantillonnage cubique Hermite & export WAV 16/24-bit"
            )
        )

        Text(
            text = "Merci à toutes les équipes et contributeurs open source qui rendent la séparation vocale locale possible sur mobile.",
            color = fg.copy(alpha = 0.7f),
            fontFamily = FontFamily.Monospace,
            fontSize = 10.sp,
            modifier = Modifier.padding(top = 4.dp, bottom = 12.dp)
        )
    }
}

@Composable
private fun CreditCard(
    title: String,
    borderColor: Color,
    fg: Color,
    lines: List<String>
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, borderColor, RoundedCornerShape(2.dp))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(
            text = title,
            color = fg,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            fontSize = 11.sp
        )
        lines.forEach { line ->
            Text(
                text = line,
                color = fg.copy(alpha = 0.85f),
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp
            )
        }
    }
}

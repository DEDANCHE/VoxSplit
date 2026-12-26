package com.dedanche.acapella

import android.content.Context
import java.io.File

data class BundledModel(
    val path: String,
    val displayName: String
)

object ModelAssetManager {
    private const val ASSETS_SUBDIR = "models"
    private val PREFERRED_NAMES = listOf(
        "Kim_Vocal_2.ort",
        "Kim_Vocal_2.onnx",
        "UVR-MDX-NET-Voc_FT.ort",
        "UVR-MDX-NET-Voc_FT.onnx"
    )

    fun ensureBundledModel(context: Context): BundledModel? {
        val assetNames = runCatching {
            context.assets.list(ASSETS_SUBDIR).orEmpty()
        }.getOrDefault(emptyArray())

        val chosen = PREFERRED_NAMES.firstOrNull { it in assetNames }
            ?: assetNames.firstOrNull {
                it.endsWith(".ort", ignoreCase = true) || it.endsWith(".onnx", ignoreCase = true)
            }
            ?: return null

        val outDir = File(context.filesDir, ASSETS_SUBDIR).apply { mkdirs() }
        val dest = File(outDir, chosen)
        val expectedLen = runCatching {
            context.assets.openFd("$ASSETS_SUBDIR/$chosen").use { it.length }
        }.getOrDefault(-1L)

        val isUpToDate = if (expectedLen > 0L) {
            dest.exists() && dest.length() == expectedLen
        } else {
            dest.exists() && dest.length() > 1024L
        }
        if (isUpToDate) {
            return BundledModel(dest.absolutePath, "$chosen (INTÉGRÉ)")
        }

        val tmp = File(outDir, "$chosen.tmp")
        val ok = runCatching {
            context.assets.open("$ASSETS_SUBDIR/$chosen").use { input ->
                tmp.outputStream().buffered(64 * 1024).use { output ->
                    input.copyTo(output)
                }
            }
            if (tmp.length() <= 1024L) {
                tmp.delete()
                return@runCatching false
            }
            if (dest.exists()) dest.delete()
            tmp.renameTo(dest) || run {
                tmp.copyTo(dest, overwrite = true)
                tmp.delete()
                true
            }
        }.getOrDefault(false)

        if (!ok) {
            runCatching { tmp.delete() }
            return null
        }
        return BundledModel(dest.absolutePath, "$chosen (INTÉGRÉ)")
    }
}

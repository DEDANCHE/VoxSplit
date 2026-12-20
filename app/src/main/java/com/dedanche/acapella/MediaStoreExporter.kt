package com.dedanche.acapella

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File

object MediaStoreExporter {
    fun publishWav(context: Context, sourceWav: File, relativeSubDir: String = "VoxSplit"): Uri? {
        if (!sourceWav.exists() || sourceWav.length() <= 44L) return null

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, sourceWav.name)
                put(MediaStore.Audio.Media.MIME_TYPE, "audio/wav")
                put(MediaStore.Audio.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MUSIC}/$relativeSubDir")
                put(MediaStore.Audio.Media.IS_PENDING, 1)
            }

            val uri = resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values) ?: return null
            return try {
                val stream = resolver.openOutputStream(uri)
                if (stream == null) {
                    resolver.delete(uri, null, null)
                    return null
                }
                stream.use { out ->
                    sourceWav.inputStream().buffered(64 * 1024).use { it.copyTo(out) }
                }

                values.clear()
                values.put(MediaStore.Audio.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                uri
            } catch (_: Exception) {
                runCatching { resolver.delete(uri, null, null) }
                null
            }
        }

        val fallbackDir = File(context.getExternalFilesDir(Environment.DIRECTORY_MUSIC), relativeSubDir)
            .apply { mkdirs() }
        val target = File(fallbackDir, sourceWav.name)
        return runCatching {
            sourceWav.copyTo(target, overwrite = true)
            Uri.fromFile(target)
        }.getOrNull()
    }
}

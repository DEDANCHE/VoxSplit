package com.dedanche.acapella

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import java.io.File

object MediaStoreExporter {
    fun publishWavToTree(context: Context, treeUri: Uri, sourceWav: File): Uri? {
        if (!sourceWav.exists() || sourceWav.length() <= 44L) return null
        val resolver = context.contentResolver
        return runCatching {
            val treeDocId = DocumentsContract.getTreeDocumentId(treeUri)
            val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, treeDocId)
            val docUri = DocumentsContract.createDocument(
                resolver,
                parentDocUri,
                "audio/wav",
                sourceWav.name
            ) ?: return null

            val written = try {
                val out = resolver.openOutputStream(docUri)
                if (out == null) {
                    runCatching { DocumentsContract.deleteDocument(resolver, docUri) }
                    return null
                }
                out.use { stream ->
                    sourceWav.inputStream().buffered(64 * 1024).use { it.copyTo(stream) }
                }
                true
            } catch (_: Exception) {
                runCatching { DocumentsContract.deleteDocument(resolver, docUri) }
                false
            }
            if (written) docUri else null
        }.getOrNull()
    }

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

package com.dedanche.acapella

import android.content.Context

data class SavedPrefs(
    val prismMode: Boolean,
    val hp80Hz: Boolean,
    val export24b: Boolean,
    val intraThreads: Int,
    val chunkSec: Int,
    val modelPath: String? = null,
    val modelDisplayName: String? = null
)

object AppPrefs {
    private const val PREFS_NAME = "voxsplit_prefs"
    private const val KEY_PRISM = "prism_mode"
    private const val KEY_HP80 = "hp_80hz"
    private const val KEY_24B = "export_24b"
    private const val KEY_THREADS = "intra_threads"
    private const val KEY_CHUNK = "chunk_sec"
    private const val KEY_MODEL_PATH = "model_path"
    private const val KEY_MODEL_NAME = "model_display_name"

    fun load(context: Context, fallbackThreads: Int, fallbackChunk: Int): SavedPrefs {
        val sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return SavedPrefs(
            prismMode = sp.getBoolean(KEY_PRISM, false),
            hp80Hz = sp.getBoolean(KEY_HP80, true),
            export24b = sp.getBoolean(KEY_24B, false),
            intraThreads = sp.getInt(KEY_THREADS, fallbackThreads).coerceIn(2, 6),
            chunkSec = sp.getInt(KEY_CHUNK, fallbackChunk).coerceIn(6, 10),
            modelPath = sp.getString(KEY_MODEL_PATH, null),
            modelDisplayName = sp.getString(KEY_MODEL_NAME, null)
        )
    }

    fun save(
        context: Context,
        prismMode: Boolean,
        hp80Hz: Boolean,
        export24b: Boolean,
        intraThreads: Int,
        chunkSec: Int,
        modelPath: String? = null,
        modelDisplayName: String? = null
    ) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_PRISM, prismMode)
            .putBoolean(KEY_HP80, hp80Hz)
            .putBoolean(KEY_24B, export24b)
            .putInt(KEY_THREADS, intraThreads.coerceIn(2, 6))
            .putInt(KEY_CHUNK, chunkSec.coerceIn(6, 10))
            .putString(KEY_MODEL_PATH, modelPath)
            .putString(KEY_MODEL_NAME, modelDisplayName)
            .apply()
    }
}

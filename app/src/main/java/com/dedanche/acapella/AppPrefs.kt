package com.dedanche.acapella

import android.content.Context

data class SavedPrefs(
    val hp80Hz: Boolean,
    val intraThreads: Int,
    val overlapMode: Int,
    val modelPath: String? = null,
    val modelDisplayName: String? = null,
    val outputTreeUri: String? = null,
    val outputTreeLabel: String? = null
)

object AppPrefs {
    private const val PREFS_NAME = "voxsplit_prefs"
    private const val KEY_HP80 = "hp_80hz"
    private const val KEY_THREADS = "intra_threads"
    private const val KEY_OVERLAP = "overlap_mode"
    private const val KEY_MODEL_PATH = "model_path"
    private const val KEY_MODEL_NAME = "model_display_name"
    private const val KEY_OUTPUT_TREE_URI = "output_tree_uri"
    private const val KEY_OUTPUT_TREE_LABEL = "output_tree_label"

    fun normalizeThreads(raw: Int): Int = when {
        raw <= 4 -> 4
        raw == 5 -> 5
        raw <= 7 -> 6
        else -> 8
    }

    fun load(context: Context, fallbackThreads: Int, fallbackOverlap: Int = 1): SavedPrefs {
        val sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return SavedPrefs(
            hp80Hz = sp.getBoolean(KEY_HP80, true),
            intraThreads = normalizeThreads(sp.getInt(KEY_THREADS, fallbackThreads)),
            overlapMode = sp.getInt(KEY_OVERLAP, fallbackOverlap).coerceIn(0, 2),
            modelPath = sp.getString(KEY_MODEL_PATH, null),
            modelDisplayName = sp.getString(KEY_MODEL_NAME, null),
            outputTreeUri = sp.getString(KEY_OUTPUT_TREE_URI, null),
            outputTreeLabel = sp.getString(KEY_OUTPUT_TREE_LABEL, null)
        )
    }

    fun save(
        context: Context,
        hp80Hz: Boolean,
        intraThreads: Int,
        overlapMode: Int,
        modelPath: String? = null,
        modelDisplayName: String? = null,
        outputTreeUri: String? = null,
        outputTreeLabel: String? = null
    ) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_HP80, hp80Hz)
            .putInt(KEY_THREADS, normalizeThreads(intraThreads))
            .putInt(KEY_OVERLAP, overlapMode.coerceIn(0, 2))
            .putString(KEY_MODEL_PATH, modelPath)
            .putString(KEY_MODEL_NAME, modelDisplayName)
            .putString(KEY_OUTPUT_TREE_URI, outputTreeUri)
            .putString(KEY_OUTPUT_TREE_LABEL, outputTreeLabel)
            .apply()
    }
}

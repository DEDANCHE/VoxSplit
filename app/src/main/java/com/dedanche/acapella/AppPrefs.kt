package com.dedanche.acapella

import android.content.Context

data class SavedPrefs(
    val prismMode: Boolean,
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
    private const val KEY_PRISM = "prism_mode"
    private const val KEY_HP80 = "hp_80hz"
    private const val KEY_THREADS = "intra_threads"
    private const val KEY_OVERLAP = "overlap_mode"
    private const val KEY_MODEL_PATH = "model_path"
    private const val KEY_MODEL_NAME = "model_display_name"
    private const val KEY_OUTPUT_TREE_URI = "output_tree_uri"
    private const val KEY_OUTPUT_TREE_LABEL = "output_tree_label"

    fun load(context: Context, fallbackThreads: Int, fallbackOverlap: Int = 1): SavedPrefs {
        val sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return SavedPrefs(
            prismMode = sp.getBoolean(KEY_PRISM, false),
            hp80Hz = sp.getBoolean(KEY_HP80, true),
            intraThreads = sp.getInt(KEY_THREADS, fallbackThreads).coerceIn(2, 6),
            overlapMode = sp.getInt(KEY_OVERLAP, fallbackOverlap).coerceIn(0, 2),
            modelPath = sp.getString(KEY_MODEL_PATH, null),
            modelDisplayName = sp.getString(KEY_MODEL_NAME, null),
            outputTreeUri = sp.getString(KEY_OUTPUT_TREE_URI, null),
            outputTreeLabel = sp.getString(KEY_OUTPUT_TREE_LABEL, null)
        )
    }

    fun save(
        context: Context,
        prismMode: Boolean,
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
            .putBoolean(KEY_PRISM, prismMode)
            .putBoolean(KEY_HP80, hp80Hz)
            .putInt(KEY_THREADS, intraThreads.coerceIn(2, 6))
            .putInt(KEY_OVERLAP, overlapMode.coerceIn(0, 2))
            .putString(KEY_MODEL_PATH, modelPath)
            .putString(KEY_MODEL_NAME, modelDisplayName)
            .putString(KEY_OUTPUT_TREE_URI, outputTreeUri)
            .putString(KEY_OUTPUT_TREE_LABEL, outputTreeLabel)
            .apply()
    }
}

package com.dedanche.acapella

import android.content.Context

data class SavedPrefs(
    val hp80Hz: Boolean,
    val intraThreads: Int,
    val overlapMode: Int,
    val turbo2x: Boolean = true,
    val useNnapi: Boolean = false,
    val softLimit: Boolean = true,
    val vocalGate: Boolean = false,
    val normalizePeak: Boolean = false,
    val includeTagsInName: Boolean = true,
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
    private const val KEY_TURBO_2X = "turbo_2x"
    private const val KEY_USE_NNAPI = "use_nnapi"
    private const val KEY_SOFT_LIMIT = "soft_limit"
    private const val KEY_VOCAL_GATE = "vocal_gate"
    private const val KEY_NORMALIZE_PEAK = "normalize_peak"
    private const val KEY_INCLUDE_TAGS = "include_tags_in_name"
    private const val KEY_MODEL_PATH = "model_path"
    private const val KEY_MODEL_NAME = "model_display_name"
    private const val KEY_OUTPUT_TREE_URI = "output_tree_uri"
    private const val KEY_OUTPUT_TREE_LABEL = "output_tree_label"

    fun normalizeThreads(raw: Int): Int = when {
        raw <= 4 -> 4
        raw <= 6 -> 6
        raw <= 8 -> 8
        else -> 9
    }

    fun load(context: Context, fallbackThreads: Int, fallbackOverlap: Int = 1): SavedPrefs {
        val sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return SavedPrefs(
            hp80Hz = sp.getBoolean(KEY_HP80, true),
            intraThreads = normalizeThreads(sp.getInt(KEY_THREADS, fallbackThreads)),
            overlapMode = sp.getInt(KEY_OVERLAP, fallbackOverlap).coerceIn(0, 2),
            turbo2x = sp.getBoolean(KEY_TURBO_2X, true),
            useNnapi = sp.getBoolean(KEY_USE_NNAPI, false),
            softLimit = sp.getBoolean(KEY_SOFT_LIMIT, true),
            vocalGate = sp.getBoolean(KEY_VOCAL_GATE, false),
            normalizePeak = sp.getBoolean(KEY_NORMALIZE_PEAK, false),
            includeTagsInName = sp.getBoolean(KEY_INCLUDE_TAGS, true),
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
        turbo2x: Boolean = true,
        useNnapi: Boolean = false,
        softLimit: Boolean = true,
        vocalGate: Boolean = false,
        normalizePeak: Boolean = false,
        includeTagsInName: Boolean = true,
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
            .putBoolean(KEY_TURBO_2X, turbo2x)
            .putBoolean(KEY_USE_NNAPI, useNnapi)
            .putBoolean(KEY_SOFT_LIMIT, softLimit)
            .putBoolean(KEY_VOCAL_GATE, vocalGate)
            .putBoolean(KEY_NORMALIZE_PEAK, normalizePeak)
            .putBoolean(KEY_INCLUDE_TAGS, includeTagsInName)
            .putString(KEY_MODEL_PATH, modelPath)
            .putString(KEY_MODEL_NAME, modelDisplayName)
            .putString(KEY_OUTPUT_TREE_URI, outputTreeUri)
            .putString(KEY_OUTPUT_TREE_LABEL, outputTreeLabel)
            .apply()
    }
}

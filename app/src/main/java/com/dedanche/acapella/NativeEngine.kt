package com.dedanche.acapella

interface ProgressListener {
    fun onProgress(pct: Int, status: String)
}

object NativeEngine {
    val isLibraryLoaded: Boolean = runCatching {
        System.loadLibrary("vocal_engine")
    }.isSuccess

    external fun cancel()

    external fun analyzeBpm(mono: FloatArray, sampleRate: Int): Float

    external fun analyzeKey(mono: FloatArray, sampleRate: Int): String

    external fun extractVocalsPlanar(
        modelPath: String,
        outputPath16: String,
        outputPath24: String?,
        chunkSec: Int,
        intraThreads: Int,
        hp80Hz: Boolean,
        moderatePauseMs: Int,
        severePauseMs: Int,
        listener: ProgressListener
    ): Int
}

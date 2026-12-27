package com.dedanche.acapella

object NativeEngine {
    val isLibraryLoaded: Boolean = runCatching {
        System.loadLibrary("vocal_engine")
    }.isSuccess

    external fun cancel()

    external fun resetCancel()

    external fun analyzeBpm(mono: FloatArray, sampleRate: Int): Float

    external fun analyzeKey(mono: FloatArray, sampleRate: Int): String

    external fun mdxStftChunk(
        left: FloatArray,
        right: FloatArray,
        nFft: Int,
        hopLength: Int,
        dimF: Int,
        dimT: Int
    ): FloatArray?

    external fun mdxIstftChunk(
        spec: FloatArray,
        nFft: Int,
        hopLength: Int,
        dimF: Int,
        dimT: Int,
        outLeft: FloatArray,
        outRight: FloatArray
    ): Boolean

    external fun postProcessAndExportWav(
        left: FloatArray,
        right: FloatArray,
        inputSampleRate: Int,
        targetSampleRate: Int,
        primaryBits: Int,
        hp80Hz: Boolean,
        softLimit: Boolean = true,
        vocalGate: Boolean = false,
        normalizePeak: Boolean = false,
        outPathPrimary: String,
        outPathSecondary24: String?
    ): Boolean
}

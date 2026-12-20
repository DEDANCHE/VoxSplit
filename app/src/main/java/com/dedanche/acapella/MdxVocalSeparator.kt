package com.dedanche.acapella

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.content.Context
import java.nio.FloatBuffer
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

data class SeparationResult(
    val left: FloatArray,
    val right: FloatArray,
    val sampleRate: Int,
    val bpm: Float,
    val key: String
)

data class MdxParams(
    val nFft: Int = 7680,
    val hopLength: Int = 1024,
    val dimF: Int = 3072,
    val dimT: Int = 256,
    val compensate: Float = 1.009f
)

object MdxVocalSeparator {
    fun separate(
        context: Context,
        modelPath: String,
        audio: DecodedStereoAudio,
        intraThreads: Int,
        params: MdxParams = MdxParams(),
        isCancelled: () -> Boolean,
        onProgress: (Int, String) -> Unit
    ): SeparationResult? {
        val env = OrtEnvironment.getEnvironment()
        val opts = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(intraThreads.coerceIn(1, 6))
            setInterOpNumThreads(1)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        }

        return opts.use { sessionOptions ->
            env.createSession(modelPath, sessionOptions).use { session ->
                val inputName = session.inputNames.firstOrNull() ?: return null
                val inputInfo = session.inputInfo[inputName]?.info as? TensorInfo
                val shape = inputInfo?.shape

                val dimF = if (shape != null && shape.size == 4 && shape[2] > 0L) {
                    shape[2].toInt()
                } else {
                    params.dimF
                }
                val dimT = if (shape != null && shape.size == 4 && shape[3] > 0L) {
                    shape[3].toInt()
                } else {
                    params.dimT
                }
                val nFft = params.nFft
                val hop = params.hopLength
                val chunkSamples = max(hop, (dimT - 1) * hop)
                val margin = min(chunkSamples / 8, 44100)
                val stepSamples = max(hop, chunkSamples - 2 * margin)

                val totalSamples = min(audio.left.size, audio.right.size)
                val outLeft = FloatArray(totalSamples)
                val outRight = FloatArray(totalSamples)
                val weightSum = FloatArray(totalSamples)

                val numChunks = max(1, ceil(totalSamples.toDouble() / stepSamples.toDouble()).toInt())
                val chunkL = FloatArray(chunkSamples)
                val chunkR = FloatArray(chunkSamples)
                val sepL = FloatArray(chunkSamples)
                val sepR = FloatArray(chunkSamples)
                val inputShape = longArrayOf(1L, 4L, dimF.toLong(), dimT.toLong())

                for (c in 0 until numChunks) {
                    if (isCancelled()) return null

                    val start = c * stepSamples
                    val copyLen = min(chunkSamples, totalSamples - start)
                    chunkL.fill(0f)
                    chunkR.fill(0f)
                    System.arraycopy(audio.left, start, chunkL, 0, copyLen)
                    System.arraycopy(audio.right, start, chunkR, 0, copyLen)

                    val spec = NativeEngine.mdxStftChunk(chunkL, chunkR, nFft, hop, dimF, dimT)
                        ?: return null

                    val outSpec: FloatArray = OnnxTensor.createTensor(
                        env,
                        FloatBuffer.wrap(spec),
                        inputShape
                    ).use { tensor ->
                        session.run(mapOf(inputName to tensor)).use { result ->
                            val raw = result[0].value as? Array<*> ?: return null
                            flatten4D(raw, 4 * dimF * dimT) ?: return null
                        }
                    }

                    val istftOk = NativeEngine.mdxIstftChunk(outSpec, nFft, hop, dimF, dimT, sepL, sepR)
                    if (!istftOk) return null

                    val fadeLen = if (numChunks > 1) margin else 0
                    for (i in 0 until copyLen) {
                        var w = 1.0f
                        if (c > 0 && i < fadeLen) {
                            w = i.toFloat() / fadeLen.toFloat()
                        }
                        if (c < numChunks - 1 && i >= copyLen - fadeLen && fadeLen > 0) {
                            val tail = (copyLen - 1 - i).toFloat() / fadeLen.toFloat()
                            w = min(w, tail.coerceIn(0f, 1f))
                        }
                        val dstIdx = start + i
                        outLeft[dstIdx] += sepL[i] * params.compensate * w
                        outRight[dstIdx] += sepR[i] * params.compensate * w
                        weightSum[dstIdx] += w
                    }

                    val pct = 10 + (((c + 1) * 80) / numChunks)
                    val thermal = ThermalMonitor.snapshot(context)
                    onProgress(pct.coerceIn(10, 90), "IA ${c + 1}/$numChunks (${thermal.label})")

                    if (thermal.label == "SEVERE" || thermal.label == "CRITICAL") {
                        runCatching { Thread.sleep(thermal.severePauseMs.toLong()) }
                    } else if (thermal.label == "MODERATE") {
                        runCatching { Thread.sleep(thermal.moderatePauseMs.toLong()) }
                    }
                }

                for (i in 0 until totalSamples) {
                    val w = weightSum[i]
                    if (w > 1e-6f) {
                        outLeft[i] /= w
                        outRight[i] /= w
                    }
                }

                val monoLen = min(totalSamples, audio.sampleRate * 30)
                val mono = FloatArray(monoLen) { i -> 0.5f * (outLeft[i] + outRight[i]) }
                val bpm = runCatching { NativeEngine.analyzeBpm(mono, audio.sampleRate) }.getOrDefault(0f)
                val key = runCatching { NativeEngine.analyzeKey(mono, audio.sampleRate) }.getOrDefault("N/A")

                SeparationResult(
                    left = outLeft,
                    right = outRight,
                    sampleRate = audio.sampleRate,
                    bpm = bpm,
                    key = key
                )
            }
        }
    }

    private fun flatten4D(batch: Array<*>, expectedSize: Int): FloatArray? {
        val chArr = batch.firstOrNull() as? Array<*> ?: return null
        val out = FloatArray(expectedSize)
        var offset = 0
        for (chItem in chArr) {
            val freqArr = chItem as? Array<*> ?: return null
            for (freqItem in freqArr) {
                val timeArr = freqItem as? FloatArray ?: return null
                if (offset + timeArr.size > expectedSize) return null
                System.arraycopy(timeArr, 0, out, offset, timeArr.size)
                offset += timeArr.size
            }
        }
        return if (offset == expectedSize) out else null
    }
}

package com.dedanche.acapella

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.content.Context
import android.os.SystemClock
import java.io.File
import java.nio.FloatBuffer
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

data class SeparationResult(
    val left: FloatArray,
    val right: FloatArray,
    val instLeft: FloatArray,
    val instRight: FloatArray,
    val sampleRate: Int
)

data class MdxParams(
    val nFft: Int = 7680,
    val hopLength: Int = 1024,
    val dimF: Int = 3072,
    val dimT: Int = 256,
    val compensate: Float = 1.009f
) {
    companion object {
        fun forModelPath(modelPath: String): MdxParams {
            val name = File(modelPath).name.lowercase()
            return when {
                name.contains("kim_vocal_2") -> MdxParams(
                    nFft = 7680, hopLength = 1024, dimF = 3072, dimT = 256, compensate = 1.009f
                )
                name.contains("voc_ft") || name.contains("inst_hq") -> MdxParams(
                    nFft = 6144, hopLength = 1024, dimF = 3072, dimT = 256, compensate = 1.035f
                )
                name.contains("mdxnet_main") || name.contains("main") -> MdxParams(
                    nFft = 6144, hopLength = 1024, dimF = 2048, dimT = 256, compensate = 1.035f
                )
                else -> MdxParams()
            }
        }
    }
}

object MdxVocalSeparator {
    fun separate(
        context: Context,
        modelPath: String,
        audio: DecodedStereoAudio,
        intraThreads: Int,
        overlapMargin: Int = 8192,
        params: MdxParams = MdxParams.forModelPath(modelPath),
        isCancelled: () -> Boolean,
        onProgress: (
            pct: Int,
            status: String,
            thermalLabel: String,
            elapsedSec: Int,
            remainingSec: Int
        ) -> Unit
    ): SeparationResult? {
        val threads = intraThreads.coerceIn(1, 8)
        val env = OrtEnvironment.getEnvironment()
        val opts = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(threads)
            setInterOpNumThreads(1)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            runCatching {
                addConfigEntry("session.intra_op.allow_spinning", "1")
            }
            // Enable ARM64 NEON XNNPACK EP when available; safely falls back to default CPU EP
            runCatching {
                addXnnpack(mapOf("intra_op_num_threads" to threads.toString()))
            }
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
                // Controlled by OVERLAP selector: FAST (4096), BAL (8192), HIGH (16384)
                val margin = min(chunkSamples / 8, overlapMargin.coerceIn(2048, 24576))
                val stepSamples = max(hop, chunkSamples - 2 * margin)

                val totalSamples = min(audio.left.size, audio.right.size)
                if (totalSamples <= 0) return null

                val outLeft = FloatArray(totalSamples)
                val outRight = FloatArray(totalSamples)
                val weightSum = FloatArray(totalSamples)

                val numChunks = if (totalSamples <= chunkSamples) {
                    1
                } else {
                    1 + ceil((totalSamples - chunkSamples).toDouble() / stepSamples.toDouble()).toInt()
                }

                val chunkL = FloatArray(chunkSamples)
                val chunkR = FloatArray(chunkSamples)
                val sepL = FloatArray(chunkSamples)
                val sepR = FloatArray(chunkSamples)
                val expectedSpecSize = 4 * dimF * dimT
                val outSpec = FloatArray(expectedSpecSize)
                val inputShape = longArrayOf(1L, 4L, dimF.toLong(), dimT.toLong())
                val startMs = SystemClock.elapsedRealtime()
                var prevEnd = 0

                for (c in 0 until numChunks) {
                    if (isCancelled()) return null

                    // Anchor the final chunk at totalSamples - chunkSamples so MDX-Net always sees a full window
                    val start = when {
                        numChunks == 1 -> 0
                        c == numChunks - 1 -> (totalSamples - chunkSamples).coerceAtLeast(0)
                        else -> c * stepSamples
                    }
                    val copyLen = min(chunkSamples, totalSamples - start)
                    chunkL.fill(0f)
                    chunkR.fill(0f)
                    System.arraycopy(audio.left, start, chunkL, 0, copyLen)
                    System.arraycopy(audio.right, start, chunkR, 0, copyLen)

                    val spec = NativeEngine.mdxStftChunk(chunkL, chunkR, nFft, hop, dimF, dimT)
                        ?: return null

                    val tensorOk = OnnxTensor.createTensor(
                        env,
                        FloatBuffer.wrap(spec),
                        inputShape
                    ).use { tensor ->
                        session.run(mapOf(inputName to tensor)).use { result ->
                            val outTensor = result[0] as? OnnxTensor
                            val fb = outTensor?.floatBuffer
                            if (fb != null && fb.remaining() >= expectedSpecSize) {
                                fb.get(outSpec, 0, expectedSpecSize)
                                true
                            } else {
                                false
                            }
                        }
                    }
                    if (!tensorOk) return null

                    val istftOk = NativeEngine.mdxIstftChunk(outSpec, nFft, hop, dimF, dimT, sepL, sepR)
                    if (!istftOk) return null

                    val leadFadeLen = if (c > 0) min(margin, (prevEnd - start).coerceAtLeast(0)) else 0
                    val trailFadeLen = if (c < numChunks - 1) min(margin, copyLen) else 0

                    for (i in 0 until copyLen) {
                        var w = 1.0f
                        if (leadFadeLen > 0 && i < leadFadeLen) {
                            w = (i + 1).toFloat() / (leadFadeLen + 1).toFloat()
                        }
                        if (trailFadeLen > 0 && i >= copyLen - trailFadeLen) {
                            val tail = (copyLen - i).toFloat() / (trailFadeLen + 1).toFloat()
                            w = min(w, tail.coerceIn(0f, 1f))
                        }
                        val dstIdx = start + i
                        outLeft[dstIdx] += sepL[i] * params.compensate * w
                        outRight[dstIdx] += sepR[i] * params.compensate * w
                        weightSum[dstIdx] += w
                    }
                    prevEnd = start + copyLen

                    val done = c + 1
                    val elapsedMs = SystemClock.elapsedRealtime() - startMs
                    val elapsedSec = (elapsedMs / 1000L).toInt().coerceAtLeast(0)
                    val avgPerChunkMs = elapsedMs.toDouble() / done.toDouble()
                    val remainingSec = ((numChunks - done) * avgPerChunkMs / 1000.0).toInt().coerceAtLeast(0)

                    val pct = 10 + ((done * 80) / numChunks)
                    val thermal = ThermalMonitor.snapshot(context)
                    onProgress(
                        pct.coerceIn(10, 90),
                        "IA $done/$numChunks (${thermal.label})",
                        thermal.label,
                        elapsedSec,
                        remainingSec
                    )

                    // Generous thermal headroom: only pause on SEVERE or CRITICAL
                    if (thermal.label == "SEVERE" || thermal.label == "CRITICAL") {
                        runCatching { Thread.sleep(thermal.severePauseMs.toLong()) }
                    }
                }

                // Normalize vocals and mutate audio.left/audio.right in-place as the instrumental stem
                // (avoids allocating two extra full-track FloatArrays, saving ~100 MB peak RAM on long tracks)
                for (i in 0 until totalSamples) {
                    val w = weightSum[i]
                    if (w > 1e-6f) {
                        outLeft[i] /= w
                        outRight[i] /= w
                    }
                    audio.left[i] -= outLeft[i]
                    audio.right[i] -= outRight[i]
                }

                SeparationResult(
                    left = outLeft,
                    right = outRight,
                    instLeft = audio.left,
                    instRight = audio.right,
                    sampleRate = audio.sampleRate
                )
            }
        }
    }
}

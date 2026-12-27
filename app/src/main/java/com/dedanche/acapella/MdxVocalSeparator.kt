package com.dedanche.acapella

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.content.Context
import android.os.Process
import android.os.SystemClock
import java.io.File
import java.nio.FloatBuffer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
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
    private fun createSessionOptions(numThreads: Int, useNnapi: Boolean): OrtSession.SessionOptions {
        return OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(numThreads)
            setInterOpNumThreads(2)
            setExecutionMode(OrtSession.SessionOptions.ExecutionMode.PARALLEL)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            runCatching {
                addConfigEntry("session.intra_op.allow_spinning", "1")
                addConfigEntry("session.set_denormal_as_zero", "1")
            }
            // Optional NNAPI EP (GPU/TPU on Tensor G3) with clean fallback to XNNPACK NEON
            if (useNnapi) {
                runCatching { addNnapi() }
            }
            runCatching {
                addXnnpack(mapOf("intra_op_num_threads" to numThreads.toString()))
            }
        }
    }

    fun separate(
        context: Context,
        modelPath: String,
        audio: DecodedStereoAudio,
        intraThreads: Int,
        overlapMargin: Int = 8192,
        turbo2x: Boolean = true,
        useNnapi: Boolean = false,
        params: MdxParams = MdxParams.forModelPath(modelPath),
        isCancelled: () -> Boolean,
        onProgress: (
            pct: Int,
            status: String,
            thermalLabel: String,
            tempC: Float?,
            speedRt: Float?,
            elapsedSec: Int,
            remainingSec: Int
        ) -> Unit
    ): SeparationResult? {
        val threads = intraThreads.coerceIn(1, 9)
        val env = OrtEnvironment.getEnvironment()
        val totalSamples = min(audio.left.size, audio.right.size)
        if (totalSamples <= 0) return null

        val hop = params.hopLength

        val optionsList = mutableListOf<OrtSession.SessionOptions>()
        val sessions = mutableListOf<OrtSession>()
        try {
            val opts0 = createSessionOptions(threads, useNnapi)
            optionsList += opts0
            sessions += env.createSession(modelPath, opts0)

            val primarySession = sessions.firstOrNull() ?: return null
            val inputName = primarySession.inputNames.firstOrNull() ?: return null
            val inputInfo = primarySession.inputInfo[inputName]?.info as? TensorInfo
            val shape = inputInfo?.shape
            val supportsDynamicBatch = shape != null && shape.size == 4 && shape[0] <= 0L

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
            val chunkSamples = max(hop, (dimT - 1) * hop)
            // Controlled by OVERLAP selector: FAST (4096), BAL (8192), HIGH (16384)
            val margin = min(chunkSamples / 8, overlapMargin.coerceIn(2048, 24576))
            val stepSamples = max(hop, chunkSamples - 2 * margin)

            val outLeft = FloatArray(totalSamples)
            val outRight = FloatArray(totalSamples)
            val weightSum = FloatArray(totalSamples)

            val numChunks = if (totalSamples <= chunkSamples) {
                1
            } else {
                1 + ceil((totalSamples - chunkSamples).toDouble() / stepSamples.toDouble()).toInt()
            }

            val useBatched2 = turbo2x && supportsDynamicBatch && numChunks >= 2
            val wantDualSessions = !useBatched2 && turbo2x && !useNnapi && numChunks >= 2 && threads >= 4
            if (wantDualSessions) {
                val threadsPerWorker = (threads / 2).coerceAtLeast(2)
                runCatching {
                    val opts1 = createSessionOptions(threadsPerWorker, useNnapi = false)
                    optionsList += opts1
                    sessions += env.createSession(modelPath, opts1)
                }
            }

            val expectedSpecSize = 4 * dimF * dimT
            val inputShape1 = longArrayOf(1L, 4L, dimF.toLong(), dimT.toLong())
            val inputShape2 = longArrayOf(2L, 4L, dimF.toLong(), dimT.toLong())
            val startMs = SystemClock.elapsedRealtime()
            val activeWorkers = min(sessions.size, numChunks)

            val nextChunk = AtomicInteger(0)
            val completedChunks = AtomicInteger(0)
            val failed = AtomicBoolean(false)
            val mergeLock = Any()

            val modeTag = when {
                useNnapi && useBatched2 -> " [NNAPI B2]"
                useNnapi -> " [NNAPI]"
                useBatched2 -> " [B2]"
                activeWorkers > 1 -> " [2×]"
                else -> ""
            }

            fun chunkStartFor(c: Int): Int = when {
                numChunks == 1 -> 0
                c == numChunks - 1 -> (totalSamples - chunkSamples).coerceAtLeast(0)
                else -> c * stepSamples
            }

            fun mergeChunkLocked(
                c: Int,
                start: Int,
                copyLen: Int,
                sepL: FloatArray,
                sepR: FloatArray
            ): ThermalProfile {
                val leadFadeLen = if (c > 0) {
                    val prevStart = (c - 1) * stepSamples
                    val prevEnd = min(totalSamples, prevStart + chunkSamples)
                    min(margin, (prevEnd - start).coerceAtLeast(0))
                } else {
                    0
                }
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
                val done = completedChunks.incrementAndGet()
                val elapsedMs = SystemClock.elapsedRealtime() - startMs
                val elapsedSec = (elapsedMs / 1000L).toInt().coerceAtLeast(0)
                val avgPerChunkMs = elapsedMs.toDouble() / done.toDouble()
                val remainingSec = ((numChunks - done) * avgPerChunkMs / 1000.0).toInt().coerceAtLeast(0)
                val pct = 10 + ((done * 80) / numChunks)
                val processedAudioSec = (done.toDouble() / numChunks.toDouble()) *
                    (totalSamples.toDouble() / audio.sampleRate.toDouble())
                val speedRt = if (elapsedMs > 250L) {
                    (processedAudioSec / (elapsedMs / 1000.0)).toFloat()
                } else {
                    null
                }
                val thermal = ThermalMonitor.snapshot(context)
                onProgress(
                    pct.coerceIn(10, 90),
                    "IA $done/$numChunks$modeTag (${thermal.label})",
                    thermal.label,
                    thermal.tempC,
                    speedRt,
                    elapsedSec,
                    remainingSec
                )
                return thermal
            }

            fun runSingleChunk(
                session: OrtSession,
                c: Int,
                chunkL: FloatArray,
                chunkR: FloatArray,
                sepL: FloatArray,
                sepR: FloatArray,
                outSpec: FloatArray
            ): Boolean {
                val start = chunkStartFor(c)
                val copyLen = min(chunkSamples, totalSamples - start)
                chunkL.fill(0f)
                chunkR.fill(0f)
                System.arraycopy(audio.left, start, chunkL, 0, copyLen)
                System.arraycopy(audio.right, start, chunkR, 0, copyLen)

                val spec = NativeEngine.mdxStftChunk(chunkL, chunkR, nFft, hop, dimF, dimT)
                    ?: return false

                val tensorOk = OnnxTensor.createTensor(
                    env,
                    FloatBuffer.wrap(spec),
                    inputShape1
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
                if (!tensorOk) return false
                if (!NativeEngine.mdxIstftChunk(outSpec, nFft, hop, dimF, dimT, sepL, sepR)) {
                    return false
                }
                val thermal = synchronized(mergeLock) {
                    mergeChunkLocked(c, start, copyLen, sepL, sepR)
                }
                if (thermal.label == "SEVERE" || thermal.label == "CRITICAL") {
                    runCatching { Thread.sleep(thermal.severePauseMs.toLong()) }
                }
                return true
            }

            if (useBatched2) {
                runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_MORE_FAVORABLE) }
                val chunkL = FloatArray(chunkSamples)
                val chunkR = FloatArray(chunkSamples)
                val sepL = FloatArray(chunkSamples)
                val sepR = FloatArray(chunkSamples)
                val outSpec1 = FloatArray(expectedSpecSize)
                val batchSpecIn = FloatArray(expectedSpecSize * 2)
                val batchSpecOut = FloatArray(expectedSpecSize * 2)
                val sliceOut = FloatArray(expectedSpecSize)

                var c = 0
                while (c < numChunks && !failed.get() && !isCancelled()) {
                    if (c + 1 < numChunks) {
                        val s0 = chunkStartFor(c)
                        val len0 = min(chunkSamples, totalSamples - s0)
                        chunkL.fill(0f)
                        chunkR.fill(0f)
                        System.arraycopy(audio.left, s0, chunkL, 0, len0)
                        System.arraycopy(audio.right, s0, chunkR, 0, len0)
                        val spec0 = NativeEngine.mdxStftChunk(chunkL, chunkR, nFft, hop, dimF, dimT)

                        val s1 = chunkStartFor(c + 1)
                        val len1 = min(chunkSamples, totalSamples - s1)
                        chunkL.fill(0f)
                        chunkR.fill(0f)
                        System.arraycopy(audio.left, s1, chunkL, 0, len1)
                        System.arraycopy(audio.right, s1, chunkR, 0, len1)
                        val spec1 = NativeEngine.mdxStftChunk(chunkL, chunkR, nFft, hop, dimF, dimT)

                        if (spec0 == null || spec1 == null) {
                            failed.set(true)
                            break
                        }

                        System.arraycopy(spec0, 0, batchSpecIn, 0, expectedSpecSize)
                        System.arraycopy(spec1, 0, batchSpecIn, expectedSpecSize, expectedSpecSize)

                        val batchOk = runCatching {
                            OnnxTensor.createTensor(
                                env,
                                FloatBuffer.wrap(batchSpecIn),
                                inputShape2
                            ).use { tensor ->
                                primarySession.run(mapOf(inputName to tensor)).use { result ->
                                    val outTensor = result[0] as? OnnxTensor
                                    val fb = outTensor?.floatBuffer
                                    if (fb != null && fb.remaining() >= expectedSpecSize * 2) {
                                        fb.get(batchSpecOut, 0, expectedSpecSize * 2)
                                        true
                                    } else {
                                        false
                                    }
                                }
                            }
                        }.getOrDefault(false)

                        if (batchOk) {
                            System.arraycopy(batchSpecOut, 0, sliceOut, 0, expectedSpecSize)
                            if (!NativeEngine.mdxIstftChunk(sliceOut, nFft, hop, dimF, dimT, sepL, sepR)) {
                                failed.set(true)
                                break
                            }
                            synchronized(mergeLock) { mergeChunkLocked(c, s0, len0, sepL, sepR) }

                            System.arraycopy(batchSpecOut, expectedSpecSize, sliceOut, 0, expectedSpecSize)
                            if (!NativeEngine.mdxIstftChunk(sliceOut, nFft, hop, dimF, dimT, sepL, sepR)) {
                                failed.set(true)
                                break
                            }
                            val thermal = synchronized(mergeLock) { mergeChunkLocked(c + 1, s1, len1, sepL, sepR) }
                            if (thermal.label == "SEVERE" || thermal.label == "CRITICAL") {
                                runCatching { Thread.sleep(thermal.severePauseMs.toLong()) }
                            }
                            c += 2
                            continue
                        }
                        // Fall back to batch_size=1 if a backend rejects B=2
                        if (!runSingleChunk(primarySession, c, chunkL, chunkR, sepL, sepR, outSpec1)) {
                            failed.set(true)
                            break
                        }
                        c += 1
                    } else {
                        if (!runSingleChunk(primarySession, c, chunkL, chunkR, sepL, sepR, outSpec1)) {
                            failed.set(true)
                            break
                        }
                        c += 1
                    }
                }
            } else {
                fun runWorker(session: OrtSession) {
                    runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_MORE_FAVORABLE) }
                    val chunkL = FloatArray(chunkSamples)
                    val chunkR = FloatArray(chunkSamples)
                    val sepL = FloatArray(chunkSamples)
                    val sepR = FloatArray(chunkSamples)
                    val outSpec = FloatArray(expectedSpecSize)

                    while (!failed.get() && !isCancelled()) {
                        val c = nextChunk.getAndIncrement()
                        if (c >= numChunks) break
                        if (!runSingleChunk(session, c, chunkL, chunkR, sepL, sepR, outSpec)) {
                            failed.set(true)
                            break
                        }
                    }
                }

                if (activeWorkers >= 2) {
                    val bgThread = Thread({ runWorker(sessions[1]) }, "VoxSplit-ORT-W1")
                    bgThread.start()
                    try {
                        runWorker(sessions[0])
                    } finally {
                        runCatching { bgThread.join() }
                    }
                } else {
                    runWorker(sessions[0])
                }
            }

            if (failed.get() || isCancelled()) return null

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

            return SeparationResult(
                left = outLeft,
                right = outRight,
                instLeft = audio.left,
                instRight = audio.right,
                sampleRate = audio.sampleRate
            )
        } finally {
            sessions.forEach { runCatching { it.close() } }
            optionsList.forEach { runCatching { it.close() } }
        }
    }
}

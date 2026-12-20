package com.dedanche.acapella

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import java.nio.ByteOrder

data class DecodedStereoAudio(
    val left: FloatArray,
    val right: FloatArray,
    val sampleRate: Int
)

object AudioDecoder {
    const val TARGET_SAMPLE_RATE = 44100
    private const val TIMEOUT_US = 10_000L

    fun decodeToStereo44k(
        context: Context,
        uri: Uri,
        isCancelled: () -> Boolean,
        onProgress: (Int) -> Unit = {}
    ): DecodedStereoAudio? {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(context, uri, null)
            var trackIndex = -1
            var inputFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) {
                    trackIndex = i
                    inputFormat = fmt
                    break
                }
            }
            if (trackIndex < 0 || inputFormat == null) return null

            extractor.selectTrack(trackIndex)
            val mime = inputFormat.getString(MediaFormat.KEY_MIME) ?: return null
            val durationUs = if (inputFormat.containsKey(MediaFormat.KEY_DURATION)) {
                inputFormat.getLong(MediaFormat.KEY_DURATION)
            } else {
                0L
            }

            var srcSampleRate = if (inputFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            } else {
                TARGET_SAMPLE_RATE
            }
            var srcChannels = if (inputFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            } else {
                2
            }
            var pcmEncoding = AudioFormat.ENCODING_PCM_16BIT

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(inputFormat, null, null, 0)
            codec.start()

            val leftChunks = ArrayList<FloatArray>()
            val rightChunks = ArrayList<FloatArray>()
            var totalFrames = 0
            var inputDone = false
            var outputDone = false
            var lastPct = -1
            val info = MediaCodec.BufferInfo()

            while (!outputDone) {
                if (isCancelled()) return null

                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(TIMEOUT_US)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)
                        if (inBuf != null) {
                            val sampleSize = extractor.readSampleData(inBuf, 0)
                            if (sampleSize < 0) {
                                codec.queueInputBuffer(
                                    inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM
                                )
                                inputDone = true
                            } else {
                                codec.queueInputBuffer(
                                    inIdx, 0, sampleSize, extractor.sampleTime, 0
                                )
                                extractor.advance()
                            }
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(info, TIMEOUT_US)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val fmt = codec.outputFormat
                        if (fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            srcSampleRate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        }
                        if (fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            srcChannels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                        }
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
                            fmt.containsKey(MediaFormat.KEY_PCM_ENCODING)
                        ) {
                            pcmEncoding = fmt.getInteger(MediaFormat.KEY_PCM_ENCODING)
                        }
                    }
                    outIdx >= 0 -> {
                        val outBuf = codec.getOutputBuffer(outIdx)
                        if (outBuf != null && info.size > 0) {
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            outBuf.order(ByteOrder.LITTLE_ENDIAN)

                            val (lArr, rArr) = if (pcmEncoding == AudioFormat.ENCODING_PCM_FLOAT) {
                                val floatCount = info.size / 4
                                val frames = floatCount / srcChannels
                                val l = FloatArray(frames)
                                val r = FloatArray(frames)
                                val fb = outBuf.asFloatBuffer()
                                for (f in 0 until frames) {
                                    val base = f * srcChannels
                                    val lv = fb.get(base)
                                    val rv = if (srcChannels > 1) fb.get(base + 1) else lv
                                    l[f] = lv
                                    r[f] = rv
                                }
                                l to r
                            } else {
                                val shortCount = info.size / 2
                                val frames = shortCount / srcChannels
                                val l = FloatArray(frames)
                                val r = FloatArray(frames)
                                val sb = outBuf.asShortBuffer()
                                for (f in 0 until frames) {
                                    val base = f * srcChannels
                                    val lv = sb.get(base) / 32768f
                                    val rv = if (srcChannels > 1) sb.get(base + 1) / 32768f else lv
                                    l[f] = lv
                                    r[f] = rv
                                }
                                l to r
                            }

                            if (lArr.isNotEmpty()) {
                                leftChunks += lArr
                                rightChunks += rArr
                                totalFrames += lArr.size
                            }

                            if (durationUs > 0L) {
                                val pct = ((info.presentationTimeUs * 100L) / durationUs).toInt().coerceIn(0, 100)
                                if (pct != lastPct) {
                                    lastPct = pct
                                    onProgress(pct)
                                }
                            }
                        }

                        codec.releaseOutputBuffer(outIdx, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
                    }
                }
            }

            if (totalFrames == 0) return null

            val rawLeft = FloatArray(totalFrames)
            val rawRight = FloatArray(totalFrames)
            var offset = 0
            for (i in leftChunks.indices) {
                val l = leftChunks[i]
                val r = rightChunks[i]
                System.arraycopy(l, 0, rawLeft, offset, l.size)
                System.arraycopy(r, 0, rawRight, offset, r.size)
                offset += l.size
            }

            if (srcSampleRate == TARGET_SAMPLE_RATE || srcSampleRate <= 0) {
                return DecodedStereoAudio(rawLeft, rawRight, TARGET_SAMPLE_RATE)
            }

            val ratio = srcSampleRate.toDouble() / TARGET_SAMPLE_RATE.toDouble()
            val targetFrames = (totalFrames / ratio).toInt().coerceAtLeast(1)
            val resLeft = FloatArray(targetFrames)
            val resRight = FloatArray(targetFrames)
            for (i in 0 until targetFrames) {
                val srcPos = i * ratio
                val idx0 = srcPos.toInt().coerceIn(0, totalFrames - 1)
                val idx1 = (idx0 + 1).coerceAtMost(totalFrames - 1)
                val frac = (srcPos - idx0).toFloat()
                resLeft[i] = rawLeft[idx0] + (rawLeft[idx1] - rawLeft[idx0]) * frac
                resRight[i] = rawRight[idx0] + (rawRight[idx1] - rawRight[idx0]) * frac
            }
            return DecodedStereoAudio(resLeft, resRight, TARGET_SAMPLE_RATE)
        } catch (_: Throwable) {
            return null
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }
}

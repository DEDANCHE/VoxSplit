package com.dedanche.acapella

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import java.nio.ByteOrder
import kotlin.math.min
import kotlin.math.roundToInt

data class MonoAnalysisAudio(
    val mono: FloatArray,
    val sampleRate: Int,
    val sourceFormatLabel: String,
    val durationSec: Int?
)

data class DecodedStereoAudio(
    val left: FloatArray,
    val right: FloatArray,
    val sampleRate: Int,
    val sourceSampleRate: Int = sampleRate,
    val sourceBitDepth: Int = 16
) {
    val durationSec: Int
        get() = if (sampleRate > 0) {
            (min(left.size, right.size).toDouble() / sampleRate.toDouble()).roundToInt()
        } else {
            0
        }

    val sourceFormatLabel: String
        get() {
            val khz = if (sourceSampleRate % 1000 == 0) {
                "${sourceSampleRate / 1000}"
            } else {
                String.format(java.util.Locale.US, "%.1f", sourceSampleRate / 1000.0)
            }
            return "${sourceBitDepth}B / ${khz}KHZ"
        }
}

object AudioDecoder {
    const val TARGET_SAMPLE_RATE = 44100
    private const val TIMEOUT_US = 10_000L

    fun probeDurationSec(context: Context, uri: Uri): Int? {
        val retriever = MediaMetadataRetriever()
        val fromRetriever = try {
            retriever.setDataSource(context, uri)
            val ms = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()
            if (ms != null && ms > 0L) {
                ((ms + 500L) / 1000L).toInt().coerceAtLeast(1)
            } else {
                null
            }
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { retriever.release() }
        }
        if (fromRetriever != null) return fromRetriever

        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(context, uri, null)
            var found: Int? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/") && fmt.containsKey(MediaFormat.KEY_DURATION)) {
                    val us = fmt.getLong(MediaFormat.KEY_DURATION)
                    if (us > 0L) {
                        found = ((us + 500_000L) / 1_000_000L).toInt().coerceAtLeast(1)
                    }
                    break
                }
            }
            found
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { extractor.release() }
        }
    }

    private fun probeHeaderBitDepth(context: Context, uri: Uri): Int? = runCatching {
        val header = ByteArray(8192)
        val read = context.contentResolver.openInputStream(uri)?.use { it.read(header) } ?: return null
        if (read < 12) return null

        // WAV / RIFF: parse chunks to locate "fmt " and read bitsPerSample (LE uint16 at +14)
        if (header[0] == 'R'.code.toByte() && header[1] == 'I'.code.toByte() &&
            header[2] == 'F'.code.toByte() && header[3] == 'F'.code.toByte() &&
            header[8] == 'W'.code.toByte() && header[9] == 'A'.code.toByte() &&
            header[10] == 'V'.code.toByte() && header[11] == 'E'.code.toByte()
        ) {
            var pos = 12
            while (pos + 8 <= read) {
                val id0 = header[pos].toInt().toChar()
                val id1 = header[pos + 1].toInt().toChar()
                val id2 = header[pos + 2].toInt().toChar()
                val id3 = header[pos + 3].toInt().toChar()
                val size = (header[pos + 4].toInt() and 0xFF) or
                    ((header[pos + 5].toInt() and 0xFF) shl 8) or
                    ((header[pos + 6].toInt() and 0xFF) shl 16) or
                    ((header[pos + 7].toInt() and 0xFF) shl 24)
                if (id0 == 'f' && id1 == 'm' && id2 == 't' && id3 == ' ' && pos + 8 + 16 <= read) {
                    val bps = (header[pos + 22].toInt() and 0xFF) or
                        ((header[pos + 23].toInt() and 0xFF) shl 8)
                    return if (bps >= 24) 24 else 16
                }
                if (size < 0 || pos + 8 + size > read) break
                pos += 8 + size + (size and 1)
            }
        }

        // FLAC: "fLaC" + STREAMINFO metadata block (type 0): bits-per-sample is 5 bits starting at byte 20.4
        if (read >= 22 &&
            header[0] == 'f'.code.toByte() && header[1] == 'L'.code.toByte() &&
            header[2] == 'a'.code.toByte() && header[3] == 'C'.code.toByte()
        ) {
            val blockType = header[4].toInt() and 0x7F
            if (blockType == 0) {
                val b20 = header[20].toInt() and 0xFF
                val b21 = header[21].toInt() and 0xFF
                val bpsMinus1 = ((b20 and 0x01) shl 4) or ((b21 shr 4) and 0x0F)
                val bps = bpsMinus1 + 1
                return if (bps >= 24) 24 else 16
            }
        }
        null
    }.getOrNull()

    private fun isHighBitDepthEncoding(encoding: Int): Boolean {
        if (encoding == AudioFormat.ENCODING_PCM_FLOAT) return true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (encoding == AudioFormat.ENCODING_PCM_24BIT_PACKED ||
                encoding == AudioFormat.ENCODING_PCM_32BIT
            ) {
                return true
            }
        }
        return false
    }

    fun decodeMonoForAnalysis(
        context: Context,
        uri: Uri,
        maxSeconds: Int = 60
    ): MonoAnalysisAudio? {
        val headerBitDepth = probeHeaderBitDepth(context, uri)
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
            val durationSec = if (durationUs > 0L) {
                ((durationUs + 500_000L) / 1_000_000L).toInt().coerceAtLeast(1)
            } else {
                null
            }

            if (durationUs > maxSeconds.toLong() * 1_000_000L) {
                extractor.seekTo(durationUs / 4L, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
            }

            var srcSampleRate = if (inputFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            } else {
                TARGET_SAMPLE_RATE
            }
            var srcChannels = if (inputFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
            } else {
                2
            }
            var pcmEncoding = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
                inputFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)
            ) {
                inputFormat.getInteger(MediaFormat.KEY_PCM_ENCODING)
            } else {
                AudioFormat.ENCODING_PCM_16BIT
            }
            var detectedHighBitDepth = isHighBitDepthEncoding(pcmEncoding)

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(inputFormat, null, null, 0)
            codec.start()

            val targetMaxFrames = srcSampleRate * maxSeconds
            val chunks = ArrayList<FloatArray>()
            var totalFrames = 0
            var inputDone = false
            var outputDone = false
            val info = MediaCodec.BufferInfo()

            while (!outputDone && totalFrames < targetMaxFrames) {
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
                            if (isHighBitDepthEncoding(pcmEncoding)) {
                                detectedHighBitDepth = true
                            }
                        }
                    }
                    outIdx >= 0 -> {
                        val outBuf = codec.getOutputBuffer(outIdx)
                        if (outBuf != null && info.size > 0) {
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            outBuf.order(ByteOrder.LITTLE_ENDIAN)

                            val monoChunk: FloatArray = when {
                                pcmEncoding == AudioFormat.ENCODING_PCM_FLOAT -> {
                                    val frames = (info.size / 4) / srcChannels
                                    val fb = outBuf.asFloatBuffer()
                                    FloatArray(frames) { f ->
                                        val base = f * srcChannels
                                        val lv = fb.get(base)
                                        val rv = if (srcChannels > 1) fb.get(base + 1) else lv
                                        0.5f * (lv + rv)
                                    }
                                }
                                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                                    pcmEncoding == AudioFormat.ENCODING_PCM_24BIT_PACKED -> {
                                    val bytesPerFrame = 3 * srcChannels
                                    val frames = if (bytesPerFrame > 0) info.size / bytesPerFrame else 0
                                    val basePos = outBuf.position()
                                    FloatArray(frames) { f ->
                                        val pL = basePos + f * bytesPerFrame
                                        val sL = (outBuf.get(pL + 2).toInt() shl 16) or
                                            ((outBuf.get(pL + 1).toInt() and 0xFF) shl 8) or
                                            (outBuf.get(pL).toInt() and 0xFF)
                                        val lv = sL / 8388608f
                                        val rv = if (srcChannels > 1) {
                                            val pR = pL + 3
                                            val sR = (outBuf.get(pR + 2).toInt() shl 16) or
                                                ((outBuf.get(pR + 1).toInt() and 0xFF) shl 8) or
                                                (outBuf.get(pR).toInt() and 0xFF)
                                            sR / 8388608f
                                        } else {
                                            lv
                                        }
                                        0.5f * (lv + rv)
                                    }
                                }
                                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                                    pcmEncoding == AudioFormat.ENCODING_PCM_32BIT -> {
                                    val frames = (info.size / 4) / srcChannels
                                    val ib = outBuf.asIntBuffer()
                                    FloatArray(frames) { f ->
                                        val base = f * srcChannels
                                        val lv = ib.get(base) / 2147483648f
                                        val rv = if (srcChannels > 1) ib.get(base + 1) / 2147483648f else lv
                                        0.5f * (lv + rv)
                                    }
                                }
                                else -> {
                                    val frames = (info.size / 2) / srcChannels
                                    val sb = outBuf.asShortBuffer()
                                    FloatArray(frames) { f ->
                                        val base = f * srcChannels
                                        val lv = sb.get(base) / 32768f
                                        val rv = if (srcChannels > 1) sb.get(base + 1) / 32768f else lv
                                        0.5f * (lv + rv)
                                    }
                                }
                            }
                            if (monoChunk.isNotEmpty()) {
                                chunks += monoChunk
                                totalFrames += monoChunk.size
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
            val outLen = min(totalFrames, srcSampleRate * maxSeconds)
            val mono = FloatArray(outLen)
            var offset = 0
            for (c in chunks) {
                if (offset >= outLen) break
                val copyLen = min(c.size, outLen - offset)
                System.arraycopy(c, 0, mono, offset, copyLen)
                offset += copyLen
            }
            val sr = if (srcSampleRate > 0) srcSampleRate else TARGET_SAMPLE_RATE
            val bits = headerBitDepth ?: if (detectedHighBitDepth) 24 else 16
            val khz = if (sr % 1000 == 0) {
                "${sr / 1000}"
            } else {
                String.format(java.util.Locale.US, "%.1f", sr / 1000.0)
            }
            return MonoAnalysisAudio(
                mono = mono,
                sampleRate = sr,
                sourceFormatLabel = "${bits}B / ${khz}KHZ",
                durationSec = durationSec
            )
        } catch (_: Throwable) {
            return null
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    fun decodeToStereo44k(
        context: Context,
        uri: Uri,
        isCancelled: () -> Boolean,
        onProgress: (Int) -> Unit = {}
    ): DecodedStereoAudio? {
        val headerBitDepth = probeHeaderBitDepth(context, uri)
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
            var pcmEncoding = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
                inputFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)
            ) {
                inputFormat.getInteger(MediaFormat.KEY_PCM_ENCODING)
            } else {
                AudioFormat.ENCODING_PCM_16BIT
            }
            var detectedHighBitDepth = isHighBitDepthEncoding(pcmEncoding)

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
                            if (isHighBitDepthEncoding(pcmEncoding)) {
                                detectedHighBitDepth = true
                            }
                        }
                    }
                    outIdx >= 0 -> {
                        val outBuf = codec.getOutputBuffer(outIdx)
                        if (outBuf != null && info.size > 0) {
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            outBuf.order(ByteOrder.LITTLE_ENDIAN)

                            val (lArr, rArr) = when {
                                pcmEncoding == AudioFormat.ENCODING_PCM_FLOAT -> {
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
                                }
                                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                                    pcmEncoding == AudioFormat.ENCODING_PCM_24BIT_PACKED -> {
                                    val bytesPerFrame = 3 * srcChannels
                                    val frames = if (bytesPerFrame > 0) info.size / bytesPerFrame else 0
                                    val l = FloatArray(frames)
                                    val r = FloatArray(frames)
                                    val basePos = outBuf.position()
                                    for (f in 0 until frames) {
                                        val pL = basePos + f * bytesPerFrame
                                        val b0L = outBuf.get(pL).toInt() and 0xFF
                                        val b1L = outBuf.get(pL + 1).toInt() and 0xFF
                                        val b2L = outBuf.get(pL + 2).toInt() // sign-extended MSB
                                        val sL = (b2L shl 16) or (b1L shl 8) or b0L
                                        val lv = sL / 8388608f
                                        val rv = if (srcChannels > 1) {
                                            val pR = pL + 3
                                            val b0R = outBuf.get(pR).toInt() and 0xFF
                                            val b1R = outBuf.get(pR + 1).toInt() and 0xFF
                                            val b2R = outBuf.get(pR + 2).toInt()
                                            val sR = (b2R shl 16) or (b1R shl 8) or b0R
                                            sR / 8388608f
                                        } else {
                                            lv
                                        }
                                        l[f] = lv
                                        r[f] = rv
                                    }
                                    l to r
                                }
                                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                                    pcmEncoding == AudioFormat.ENCODING_PCM_32BIT -> {
                                    val intCount = info.size / 4
                                    val frames = intCount / srcChannels
                                    val l = FloatArray(frames)
                                    val r = FloatArray(frames)
                                    val ib = outBuf.asIntBuffer()
                                    for (f in 0 until frames) {
                                        val base = f * srcChannels
                                        val lv = ib.get(base) / 2147483648f
                                        val rv = if (srcChannels > 1) ib.get(base + 1) / 2147483648f else lv
                                        l[f] = lv
                                        r[f] = rv
                                    }
                                    l to r
                                }
                                else -> {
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
            leftChunks.clear()
            rightChunks.clear()

            val preservedSampleRate = if (srcSampleRate > 0) srcSampleRate else TARGET_SAMPLE_RATE
            val preservedBitDepth = headerBitDepth ?: if (detectedHighBitDepth) 24 else 16

            if (preservedSampleRate == TARGET_SAMPLE_RATE) {
                return DecodedStereoAudio(
                    left = rawLeft,
                    right = rawRight,
                    sampleRate = TARGET_SAMPLE_RATE,
                    sourceSampleRate = preservedSampleRate,
                    sourceBitDepth = preservedBitDepth
                )
            }

            val ratio = preservedSampleRate.toDouble() / TARGET_SAMPLE_RATE.toDouble()
            val targetFrames = (totalFrames / ratio).roundToInt().coerceAtLeast(1)
            val resLeft = resampleCubicHermite(rawLeft, totalFrames, targetFrames, ratio)
            val resRight = resampleCubicHermite(rawRight, totalFrames, targetFrames, ratio)
            return DecodedStereoAudio(
                left = resLeft,
                right = resRight,
                sampleRate = TARGET_SAMPLE_RATE,
                sourceSampleRate = preservedSampleRate,
                sourceBitDepth = preservedBitDepth
            )
        } catch (_: Throwable) {
            return null
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun resampleCubicHermite(
        src: FloatArray,
        srcLen: Int,
        dstLen: Int,
        ratio: Double
    ): FloatArray {
        val out = FloatArray(dstLen)
        val last = srcLen - 1
        for (i in 0 until dstLen) {
            val pos = i * ratio
            val idx = kotlin.math.floor(pos).toInt()
            val t = (pos - idx).toFloat()

            val y0 = src[(idx - 1).coerceIn(0, last)]
            val y1 = src[idx.coerceIn(0, last)]
            val y2 = src[(idx + 1).coerceIn(0, last)]
            val y3 = src[(idx + 2).coerceIn(0, last)]

            val a0 = -0.5f * y0 + 1.5f * y1 - 1.5f * y2 + 0.5f * y3
            val a1 = y0 - 2.5f * y1 + 2.0f * y2 - 0.5f * y3
            val a2 = -0.5f * y0 + 0.5f * y2
            val a3 = y1
            out[i] = ((a0 * t + a1) * t + a2) * t + a3
        }
        return out
    }
}

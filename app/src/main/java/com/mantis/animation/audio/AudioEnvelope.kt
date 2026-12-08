package com.mantis.animation.audio

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.File
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Decodes an audio file once, on import, into a tiny amplitude envelope the
 * timeline can draw. The audio itself is never kept in memory: playback is
 * Android's MediaPlayer reading the file from disk.
 *
 * Runs a single bounded decode on the caller's thread and always releases the
 * codec and extractor; nothing keeps running afterwards.
 */
object AudioEnvelope {

    data class Result(val durationMs: Int, val envelope: String)

    private const val BUCKETS = 100
    // ~10 minutes of 44.1 kHz audio in 1024-frame blocks; beyond that the
    // envelope stops growing rather than risking memory on a huge file.
    private const val MAX_BLOCKS = 26000

    private fun MediaFormat.optInt(key: String, def: Int): Int =
        if (containsKey(key)) getInteger(key) else def

    fun decode(file: File): Result {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(file.absolutePath)
            var track = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val candidate = extractor.getTrackFormat(i)
                val mime = candidate.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    track = i
                    format = candidate
                    break
                }
            }
            if (track < 0 || format == null) return Result(0, "")
            extractor.selectTrack(track)
            val durationMs = if (format.containsKey(MediaFormat.KEY_DURATION))
                (format.getLong(MediaFormat.KEY_DURATION) / 1000).toInt() else 0
            val mime = format.getString(MediaFormat.KEY_MIME)
                ?: return Result(durationMs, "")
            val decoder = MediaCodec.createDecoderByType(mime)
            codec = decoder
            decoder.configure(format, null, null, 0)
            decoder.start()

            var channels = format.optInt(MediaFormat.KEY_CHANNEL_COUNT, 2).coerceAtLeast(1)
            var pcmFloat = false
            val blocks = ArrayList<Float>()
            var blockSum = 0.0
            var blockCount = 0
            val blockSize = 1024 // mono frames per block
            var inputDone = false
            var outputDone = false
            val info = MediaCodec.BufferInfo()

            while (!outputDone) {
                if (!inputDone) {
                    val inIndex = decoder.dequeueInputBuffer(10_000)
                    if (inIndex >= 0) {
                        val buffer = decoder.getInputBuffer(inIndex)
                        val size = if (buffer != null) extractor.readSampleData(buffer, 0) else -1
                        if (size < 0) {
                            decoder.queueInputBuffer(inIndex, 0, 0, 0,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            decoder.queueInputBuffer(inIndex, 0, size,
                                extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                when (val outIndex = decoder.dequeueOutputBuffer(info, 10_000)) {
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val outFormat = decoder.outputFormat
                        channels = outFormat.optInt(MediaFormat.KEY_CHANNEL_COUNT, channels)
                            .coerceAtLeast(1)
                        pcmFloat = outFormat.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                            outFormat.getInteger(MediaFormat.KEY_PCM_ENCODING) ==
                            AudioFormat.ENCODING_PCM_FLOAT
                    }
                    MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                    else -> if (outIndex >= 0) {
                        if (info.size > 0) {
                            val buffer = decoder.getOutputBuffer(outIndex)
                            if (buffer != null) {
                                buffer.position(info.offset)
                                buffer.limit(info.offset + info.size)
                                buffer.order(ByteOrder.LITTLE_ENDIAN)
                                if (pcmFloat) {
                                    val floats = buffer.asFloatBuffer()
                                    val n = floats.remaining()
                                    var i = 0
                                    while (i < n) {
                                        var v = 0f
                                        for (c in 0 until channels) {
                                            if (i + c >= n) break
                                            v += floats.get(i + c)
                                        }
                                        v /= channels
                                        blockSum += (v.toDouble() * v)
                                        if (++blockCount >= blockSize) {
                                            blocks.add(sqrt(blockSum / blockCount).toFloat())
                                            blockSum = 0.0; blockCount = 0
                                        }
                                        i += channels
                                    }
                                } else {
                                    val shorts = buffer.asShortBuffer()
                                    val n = shorts.remaining()
                                    var i = 0
                                    while (i < n) {
                                        var v = 0f
                                        for (c in 0 until channels) {
                                            if (i + c >= n) break
                                            v += shorts.get(i + c)
                                        }
                                        v /= channels
                                        blockSum += (v.toDouble() * v)
                                        if (++blockCount >= blockSize) {
                                            blocks.add((sqrt(blockSum / blockCount) /
                                                32768.0).toFloat())
                                            blockSum = 0.0; blockCount = 0
                                        }
                                        i += channels
                                    }
                                }
                            }
                        }
                        decoder.releaseOutputBuffer(outIndex, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0)
                            outputDone = true
                    }
                }
                if (blocks.size >= MAX_BLOCKS) break
            }

            if (blocks.isEmpty()) return Result(durationMs, "")
            // Peak per bucket, normalised to 0..9.
            var peakAll = 0.0001f
            for (v in blocks) peakAll = max(peakAll, v)
            val envelope = StringBuilder()
            for (bucket in 0 until BUCKETS) {
                val from = bucket * blocks.size / BUCKETS
                val to = max(from + 1, (bucket + 1) * blocks.size / BUCKETS)
                var peak = 0f
                for (i in from until minOf(to, blocks.size)) peak = max(peak, blocks[i])
                envelope.append(((peak / peakAll) * 9f).toInt().coerceIn(0, 9))
            }
            return Result(durationMs, envelope.toString())
        } catch (t: Throwable) {
            return Result(0, "")
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }
}

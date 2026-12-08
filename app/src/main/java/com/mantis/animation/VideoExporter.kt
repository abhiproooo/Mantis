package com.mantis.animation

import android.graphics.Bitmap
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.nio.ByteBuffer

/**
 * On-device MP4 export. Each frame is drawn by the native engine into an ARGB
 * bitmap, converted to YUV 4:2:0 and handed to the hardware H.264 encoder, then
 * muxed into a normal .mp4 that any player or editor can open.
 *
 * Everything the app draws for editing (grid, points, handles) is deliberately
 * left out: [frameRenderer] is expected to draw the artwork only.
 */
object VideoExporter {

    /** Outcome of an export; message carries the reason when ok is false. */
    data class Result(val ok: Boolean, val message: String? = null)

    /**
     * Encodes [frameCount] frames at [fps] into [out].
     *
     * @param frameRenderer draws frame `index` into the bitmap it is given.
     * @param onProgress reports how many frames have been submitted.
     * @param audioFile optional soundtrack; its audio track is copied into the
     *   MP4 unchanged, clipped to the animation length (as Moho exports it).
     */
    fun export(
        out: File,
        width: Int,
        height: Int,
        fps: Int,
        frameCount: Int,
        frameRenderer: (Bitmap, Int) -> Unit,
        onProgress: (Int) -> Unit = {},
        audioFile: File? = null
    ): Result {
        if (frameCount <= 0) return Result(false, "no frames to encode")
        // H.264 wants macroblock-aligned frames; rounding down to 16 keeps the
        // aspect ratio within a fraction of a percent of the project.
        val w = (width / 16).coerceAtLeast(1) * 16
        val h = (height / 16).coerceAtLeast(1) * 16
        val rate = fps.coerceIn(1, 60)
        // Generous for flat line art; hardware encoders still keep files small.
        val bitrate = (w * h * 4).coerceIn(2_000_000, 24_000_000)

        var encoder: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var extractor: MediaExtractor? = null
        var track = -1
        var audioMuxTrack = -1
        var muxerStarted = false
        var bitmap: Bitmap? = null

        // The whole body is one expression: the result is returned after the
        // finally block has released the encoder and the muxer.
        return try {
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h)
            format.setInteger(
                MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible
            )
            format.setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            format.setInteger(MediaFormat.KEY_FRAME_RATE, rate)
            format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)

            val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            encoder = codec
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()

            val mux = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = mux

            // The soundtrack is remuxed, not re-encoded: MediaExtractor hands
            // over the original compressed samples, so quality is untouched.
            var audioFormat: MediaFormat? = null
            var audioMaxInput = 256 * 1024
            if (audioFile != null && audioFile.exists()) {
                runCatching {
                    val ex = MediaExtractor()
                    ex.setDataSource(audioFile.absolutePath)
                    var picked = -1
                    for (i in 0 until ex.trackCount) {
                        val f = ex.getTrackFormat(i)
                        val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
                        if (!mime.startsWith("audio/")) continue
                        picked = i
                        audioFormat = f
                        if (f.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE))
                            audioMaxInput = f.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE)
                        break
                    }
                    if (picked >= 0) {
                        ex.selectTrack(picked)
                        extractor = ex
                    } else {
                        ex.release()
                    }
                }.onFailure { runCatching { extractor?.release() }; extractor = null }
            }

            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            bitmap = bmp
            val argb = IntArray(w * h)
            val info = MediaCodec.BufferInfo()
            val frameBytes = w * h * 3 / 2

            var submitted = 0
            var sawEos = false
            var eosQueued = false
            // A wedged encoder must not hang the app: give up after ~25 s
            // without a single output buffer.
            var idlePolls = 0

            while (!sawEos) {
                // Feed a frame whenever the encoder has room, then a single
                // end-of-stream once every frame is in.
                val inIndex = codec.dequeueInputBuffer(5_000L)
                if (inIndex >= 0 && submitted < frameCount) {
                    frameRenderer(bmp, submitted)
                    bmp.getPixels(argb, 0, w, 0, 0, w, h)
                    // Some encoders only expose a raw ByteBuffer; fall back to
                    // NV12 rather than failing the whole export.
                    val image = runCatching { codec.getInputImage(inIndex) }.getOrNull()
                    if (image != null) {
                        fillImage(image, argb, w, h)
                    } else {
                        val raw = codec.getInputBuffer(inIndex)
                            ?: return Result(false, "encoder rejected its input buffer")
                        fillPlanar(raw, argb, w, h)
                    }
                    val pts = submitted * 1_000_000L / rate
                    codec.queueInputBuffer(inIndex, 0, frameBytes, pts, 0)
                    submitted++
                    onProgress(submitted)
                } else if (inIndex >= 0 && !eosQueued) {
                    codec.queueInputBuffer(
                        inIndex, 0, 0,
                        frameCount * 1_000_000L / rate,
                        MediaCodec.BUFFER_FLAG_END_OF_STREAM
                    )
                    eosQueued = true
                }

                // Drain everything the encoder has finished right now.
                var produced = false
                var outIndex = codec.dequeueOutputBuffer(info, 5_000L)
                while (outIndex >= 0 || outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    produced = true
                    if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        if (!muxerStarted) {
                            track = mux.addTrack(codec.outputFormat)
                            audioFormat?.let { audioMuxTrack = mux.addTrack(it) }
                            mux.start()
                            muxerStarted = true
                        }
                        outIndex = codec.dequeueOutputBuffer(info, 5_000L)
                        continue
                    }
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) sawEos = true
                    val buffer = codec.getOutputBuffer(outIndex)
                    if (buffer != null && info.size > 0 && muxerStarted &&
                        (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0
                    ) {
                        buffer.position(info.offset)
                        buffer.limit(info.offset + info.size)
                        mux.writeSampleData(track, buffer, info)
                    }
                    codec.releaseOutputBuffer(outIndex, false)
                    if (sawEos) break
                    outIndex = codec.dequeueOutputBuffer(info, 0L)
                }
                if (produced || sawEos) idlePolls = 0
                else if (++idlePolls > 5000) return Result(false, "encoder stopped responding")
            }

            // No sample ever came out, so the muxer cannot produce a valid file.
            if (!muxerStarted) return Result(false, "encoder produced no video samples")

            // Copy the audio samples after the video so the muxer interleaves
            // them; stop at the animation length instead of letting a longer
            // track run past the picture.
            val audio = extractor
            if (audio != null && audioMuxTrack >= 0) {
                val videoEndUs = frameCount * 1_000_000L / rate
                val buffer = ByteBuffer.allocateDirect(audioMaxInput)
                val info = MediaCodec.BufferInfo()
                while (true) {
                    val size = audio.readSampleData(buffer, 0)
                    if (size < 0) break
                    val pts = audio.sampleTime
                    if (pts > videoEndUs) break
                    info.offset = 0
                    info.size = size
                    info.presentationTimeUs = maxOf(0L, pts)
                    info.flags = if ((audio.sampleFlags and
                            MediaExtractor.SAMPLE_FLAG_SYNC) != 0)
                        MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                    mux.writeSampleData(audioMuxTrack, buffer, info)
                    if (!audio.advance()) break
                }
            }
            Result(true)
        } catch (t: Throwable) {
            Result(false, t.message ?: t.javaClass.simpleName)
        } finally {
            runCatching { extractor?.release() }
            runCatching { encoder?.stop() }
            runCatching { encoder?.release() }
            runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
            runCatching { bitmap?.recycle() }
        }
    }

    /**
     * ARGB -> YUV via the encoder's own [Image]. Plane row and pixel strides are
     * honoured, so this works for planar I420 and semi-planar NV12 alike: each
     * chroma plane already points at its own byte offset.
     */
    private fun fillImage(image: Image, argb: IntArray, w: Int, h: Int) {
        val yPlane = image.planes[0]
        val uPlane = image.planes[1]
        val vPlane = image.planes[2]
        val yBuf = yPlane.buffer
        val uBuf = uPlane.buffer
        val vBuf = vPlane.buffer
        val yRow = yPlane.rowStride
        val yPix = yPlane.pixelStride
        val uRow = uPlane.rowStride
        val uPix = uPlane.pixelStride
        val vRow = vPlane.rowStride
        val vPix = vPlane.pixelStride
        // Absolute puts must stay inside both capacity and limit.
        val yLimit = minOf(yBuf.capacity(), yBuf.limit())
        val uLimit = minOf(uBuf.capacity(), uBuf.limit())
        val vLimit = minOf(vBuf.capacity(), vBuf.limit())

        var i = 0
        for (y in 0 until h) {
            var dst = y * yRow
            for (x in 0 until w) {
                val c = argb[i++]
                val r = (c ushr 16) and 0xFF
                val g = (c ushr 8) and 0xFF
                val b = c and 0xFF
                val luma = ((66 * r + 129 * g + 25 * b + 128) shr 8) + 16
                if (dst >= 0 && dst < yLimit) yBuf.put(dst, luma.toByte())
                dst += yPix
            }
        }

        val cw = (w + 1) / 2
        val ch = (h + 1) / 2
        for (cy in 0 until ch) {
            var uDst = cy * uRow
            var vDst = cy * vRow
            for (cx in 0 until cw) {
                var r = 0
                var g = 0
                var b = 0
                var n = 0
                for (dy in 0 until 2) {
                    val py = cy * 2 + dy
                    if (py >= h) continue
                    for (dx in 0 until 2) {
                        val px = cx * 2 + dx
                        if (px >= w) continue
                        val c = argb[py * w + px]
                        r += (c ushr 16) and 0xFF
                        g += (c ushr 8) and 0xFF
                        b += c and 0xFF
                        n++
                    }
                }
                if (n > 0) {
                    r /= n; g /= n; b /= n
                    val u = (((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128).coerceIn(0, 255)
                    val v = (((112 * r - 94 * g - 18 * b + 128) shr 8) + 128).coerceIn(0, 255)
                    if (uDst >= 0 && uDst < uLimit) uBuf.put(uDst, u.toByte())
                    if (vDst >= 0 && vDst < vLimit) vBuf.put(vDst, v.toByte())
                }
                uDst += uPix
                vDst += vPix
            }
        }

        // Raw video ignores the buffer position, but leaving it at the end is
        // invalid, so rewind every plane to its start.
        yBuf.position(0)
        uBuf.position(0)
        vBuf.position(0)
    }

    /** Fallback for encoders that expose only a ByteBuffer: NV12 layout. */
    private fun fillPlanar(buffer: ByteBuffer, argb: IntArray, w: Int, h: Int) {
        val limit = minOf(buffer.capacity(), buffer.limit())
        var i = 0
        for (y in 0 until h) {
            for (x in 0 until w) {
                val c = argb[i++]
                val r = (c ushr 16) and 0xFF
                val g = (c ushr 8) and 0xFF
                val b = c and 0xFF
                val luma = ((66 * r + 129 * g + 25 * b + 128) shr 8) + 16
                val dst = y * w + x
                if (dst < limit) buffer.put(dst, luma.toByte())
            }
        }
        val cw = (w + 1) / 2
        val ch = (h + 1) / 2
        val uvBase = w * h
        for (cy in 0 until ch) {
            for (cx in 0 until cw) {
                var r = 0
                var g = 0
                var b = 0
                var n = 0
                for (dy in 0 until 2) {
                    val py = cy * 2 + dy
                    if (py >= h) continue
                    for (dx in 0 until 2) {
                        val px = cx * 2 + dx
                        if (px >= w) continue
                        val c = argb[py * w + px]
                        r += (c ushr 16) and 0xFF
                        g += (c ushr 8) and 0xFF
                        b += c and 0xFF
                        n++
                    }
                }
                if (n == 0) continue
                r /= n; g /= n; b /= n
                val u = (((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128).coerceIn(0, 255)
                val v = (((112 * r - 94 * g - 18 * b + 128) shr 8) + 128).coerceIn(0, 255)
                val dst = uvBase + (cy * cw + cx) * 2
                if (dst < limit) buffer.put(dst, u.toByte())
                if (dst + 1 < limit) buffer.put(dst + 1, v.toByte())
            }
        }
        buffer.position(0)
    }
}

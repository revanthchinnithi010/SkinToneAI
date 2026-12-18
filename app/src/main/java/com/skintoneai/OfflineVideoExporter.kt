package com.skintoneai

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.nio.ByteBuffer
import kotlin.math.max

/**
 * Offline AVC video renderer. AI inference is performed locally for every sampled frame.
 * Audio is copied from the original container without re-encoding.
 */
class OfflineVideoExporter(private val context: Context) {
    suspend fun export(
        input: Uri,
        engine: SkinRetouchEngine,
        tone: Float,
        brightness: Float,
        smoothness: Float,
        onProgress: (Float) -> Unit
    ): Uri {
        val resolver = context.contentResolver
        val retriever = MediaMetadataRetriever()
        val extractor = MediaExtractor()
        var encoder: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var outputUri: Uri? = null
        var muxerStarted = false
        var descriptor: android.os.ParcelFileDescriptor? = null
        var videoTrack = -1
        var audioTrack = -1
        try {
            retriever.setDataSource(context, input)
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                ?: error("Could not read video duration")
            val srcW = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()
                ?: error("Could not read video width")
            val srcH = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()
                ?: error("Could not read video height")
            val scale = minOf(1f, 1280f / max(srcW, srcH).toFloat())
            val width = (srcW * scale).toInt().coerceAtLeast(2) / 2 * 2
            val height = (srcH * scale).toInt().coerceAtLeast(2) / 2 * 2
            val fps = 15
            val frameDurationUs = 1_000_000L / fps
            val frameCount = max(1L, durationMs * fps / 1000L)

            val codecInfo = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.firstOrNull { info ->
                info.isEncoder && info.supportedTypes.any { it.equals("video/avc", true) } &&
                    runCatching {
                        val caps = info.getCapabilitiesForType("video/avc")
                        caps.colorFormats.any { it == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar ||
                            it == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar }
                    }.getOrDefault(false)
            } ?: error("This phone has no compatible H.264 encoder")
            val caps = codecInfo.getCapabilitiesForType("video/avc")
            val colorFormat = if (caps.colorFormats.contains(MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar))
                MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar
            else MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar

            val format = MediaFormat.createVideoFormat("video/avc", width, height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, colorFormat)
                setInteger(MediaFormat.KEY_BIT_RATE, (width * height * 3).coerceAtLeast(1_500_000))
                setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
            }
            encoder = MediaCodec.createByCodecName(codecInfo.name)
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)

            extractor.setDataSource(context, input, null)
            for (i in 0 until extractor.trackCount) {
                val track = extractor.getTrackFormat(i)
                if (track.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                    audioTrack = i
                    break
                }
            }

            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, "SkinToneAI_${System.currentTimeMillis()}.mp4")
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                if (Build.VERSION.SDK_INT >= 29) put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/SkinToneAI")
            }
            outputUri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                ?: error("Could not create output video in Gallery")
            descriptor = resolver.openFileDescriptor(outputUri, "w")
                ?: error("Could not open output video")
            muxer = MediaMuxer(descriptor.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

            var audioFormat: MediaFormat? = null
            if (audioTrack >= 0) {
                audioFormat = extractor.getTrackFormat(audioTrack)
                extractor.selectTrack(audioTrack)
            }

            encoder.start()
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var frameIndex = 0L
            while (!outputDone) {
                currentCoroutineContext().ensureActive()
                if (!inputDone && frameIndex < frameCount) {
                    val inputIndex = encoder.dequeueInputBuffer(10_000)
                    if (inputIndex >= 0) {
                        val timeUs = frameIndex * frameDurationUs
                        val frame = retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST)
                        if (frame == null) {
                            encoder.queueInputBuffer(inputIndex, 0, 0, timeUs, 0)
                            frameIndex++
                            onProgress((frameIndex.toFloat() / frameCount.toFloat()).coerceIn(0f, 0.98f))
                        } else {
                            val scaled = if (frame.width != width || frame.height != height)
                                Bitmap.createScaledBitmap(frame, width, height, true) else frame
                            val retouched = engine.process(scaled, tone, brightness, smoothness, true)
                            if (scaled !== frame) scaled.recycle()
                            frame.recycle()
                            val bytes = bitmapToYuv420(retouched, colorFormat == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar)
                            retouched.recycle()
                            val buffer = encoder.getInputBuffer(inputIndex) ?: error("Encoder input buffer unavailable")
                            buffer.clear()
                            buffer.put(bytes)
                            encoder.queueInputBuffer(inputIndex, 0, bytes.size, timeUs, 0)
                            frameIndex++
                            onProgress((frameIndex.toFloat() / frameCount.toFloat()).coerceIn(0f, 0.98f))
                        }
                    }
                } else if (!inputDone) {
                    val inputIndex = encoder.dequeueInputBuffer(10_000)
                    if (inputIndex >= 0) {
                        encoder.queueInputBuffer(inputIndex, 0, 0, frameIndex * frameDurationUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    }
                }

                val outputIndex = encoder.dequeueOutputBuffer(info, 10_000)
                when {
                    outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        videoTrack = muxer.addTrack(encoder.outputFormat)
                        if (audioFormat != null) muxer.addTrack(audioFormat)
                        muxer.start()
                        muxerStarted = true
                    }
                    outputIndex >= 0 -> {
                        val encoded = encoder.getOutputBuffer(outputIndex)
                        if (encoded != null && info.size > 0 && muxerStarted &&
                            (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                            encoded.position(info.offset)
                            encoded.limit(info.offset + info.size)
                            muxer.writeSampleData(videoTrack, encoded, info)
                        }
                        outputDone = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        encoder.releaseOutputBuffer(outputIndex, false)
                    }
                }
            }

            // Copy original audio packets directly; no cloud service or audio re-encoding.
            if (audioTrack >= 0 && muxerStarted) {
                extractor.seekTo(0, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                val audioBuffer = ByteBuffer.allocate(1024 * 1024)
                val audioInfo = MediaCodec.BufferInfo()
                while (true) {
                    currentCoroutineContext().ensureActive()
                    audioBuffer.clear()
                    val size = extractor.readSampleData(audioBuffer, 0)
                    if (size < 0) break
                    if (extractor.sampleTrackIndex == audioTrack) {
                        audioInfo.set(0, size, extractor.sampleTime, extractor.sampleFlags)
                        muxer.writeSampleData(1, audioBuffer, audioInfo)
                    }
                    extractor.advance()
                }
            }
            onProgress(1f)
            return outputUri
        } catch (e: Exception) {
            outputUri?.let { runCatching { resolver.delete(it, null, null) } }
            throw e
        } finally {
            runCatching { encoder?.stop() }
            runCatching { encoder?.release() }
            runCatching { if (muxerStarted) muxer?.stop() }
            runCatching { muxer?.release() }
            runCatching { descriptor?.close() }
            runCatching { retriever.release() }
            runCatching { extractor.release() }
        }
    }

    private fun bitmapToYuv420(bitmap: Bitmap, semiPlanar: Boolean): ByteArray {
        val w = bitmap.width
        val h = bitmap.height
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        val ySize = w * h
        val out = ByteArray(ySize + ySize / 2)
        var yIndex = 0
        var uvIndex = ySize
        for (row in 0 until h) for (col in 0 until w) {
            val c = pixels[row * w + col]
            val r = (c shr 16) and 255
            val g = (c shr 8) and 255
            val b = c and 255
            val y = (((66 * r + 129 * g + 25 * b + 128) shr 8) + 16).coerceIn(0, 255)
            out[yIndex++] = y.toByte()
            if (row % 2 == 0 && col % 2 == 0) {
                val u = (((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128).coerceIn(0, 255)
                val v = (((112 * r - 94 * g - 18 * b + 128) shr 8) + 128).coerceIn(0, 255)
                if (semiPlanar) {
                    out[uvIndex++] = u.toByte()
                    out[uvIndex++] = v.toByte()
                } else {
                    val uvPos = (row / 2) * (w / 2) + col / 2
                    out[ySize + uvPos] = u.toByte()
                    out[ySize + ySize / 4 + uvPos] = v.toByte()
                }
            }
        }
        return out
    }
}

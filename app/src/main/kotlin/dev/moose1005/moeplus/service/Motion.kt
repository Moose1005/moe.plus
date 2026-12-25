package dev.moose1005.moeplus.service

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageFormat
import android.hardware.HardwareBuffer
import android.media.ImageReader
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.File
import kotlin.concurrent.thread

class MotionSession(file: File, val rotation: Int) : AutoCloseable {
    @Volatile
    var failed = false
        private set

    @Volatile
    var loopCount = 0
        private set

    @Volatile
    private var pendingLoop = false

    @Volatile
    private var running = true

    private val extractor = MediaExtractor()
    private val reader: ImageReader
    private val codec: MediaCodec
    private val worker: Thread
    private var current: android.media.Image? = null
    private var previous: android.media.Image? = null
    private var loopHold: android.media.Image? = null

    init {
        extractor.setDataSource(file.path)
        val track = (0 until extractor.trackCount).firstOrNull {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
        } ?: throw IllegalArgumentException("The file has no video track")
        val format = extractor.getTrackFormat(track)
        val mime = format.getString(MediaFormat.KEY_MIME) ?: throw IllegalArgumentException("The video track has no codec")
        val width = format.getInteger(MediaFormat.KEY_WIDTH)
        val height = format.getInteger(MediaFormat.KEY_HEIGHT)
        reader = ImageReader.newInstance(
            width, height, ImageFormat.RGBA_8888, MAX_IMAGES,
            HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE or HardwareBuffer.USAGE_GPU_COLOR_OUTPUT,
        )
        codec = MediaCodec.createDecoderByType(mime)
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
        codec.configure(format, reader.surface, null, 0)
        codec.start()
        extractor.selectTrack(track)
        worker = thread(name = "moe-motion", isDaemon = true) { decodeLoop() }
    }

    fun frame(): Bitmap? {
        val image = try {
            if (pendingLoop) {
                val held = reader.acquireNextImage()
                if (held != null) {
                    loopHold?.close()
                    loopHold = held
                    loopCount++
                    pendingLoop = false
                }
                held
            } else {
                reader.acquireLatestImage()
            }
        } catch (e: Exception) {
            failed = true
            null
        } ?: return null
        if (previous != null && previous !== loopHold) previous?.close()
        previous = current
        current = image
        return Bitmap.wrapHardwareBuffer(image.hardwareBuffer ?: return null, ColorSpace.get(ColorSpace.Named.SRGB))
    }

    fun loopBitmap(): Bitmap? =
        loopHold?.hardwareBuffer?.let { Bitmap.wrapHardwareBuffer(it, ColorSpace.get(ColorSpace.Named.SRGB)) }

    fun releaseLoop() {
        loopHold?.close()
        loopHold = null
    }

    private fun decodeLoop() {
        val info = MediaCodec.BufferInfo()
        var inputDone = false
        try {
            while (running) {
                if (!inputDone) {
                    val index = codec.dequeueInputBuffer(TIMEOUT_US)
                    if (index >= 0) {
                        val buffer = codec.getInputBuffer(index) ?: continue
                        val sample = extractor.readSampleData(buffer, 0)
                        if (sample < 0) {
                            codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(index, 0, sample, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val index = codec.dequeueOutputBuffer(info, TIMEOUT_US)
                if (index >= 0) {
                    val end = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    codec.releaseOutputBuffer(index, true)
                    if (end && running) {
                        pendingLoop = true
                        extractor.seekTo(0, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                        codec.flush()
                        codec.start()
                        inputDone = false
                    }
                }
            }
        } catch (e: Exception) {
            if (running) failed = true
        }
    }

    override fun close() {
        if (!running) return
        running = false
        worker.join(JOIN_MS)
        try {
            codec.stop()
        } catch (e: Exception) {
            Unit
        }
        codec.release()
        setOfNotNull(current, previous, loopHold).forEach { it.close() }
        current = null
        previous = null
        loopHold = null
        reader.close()
        extractor.release()
    }

    private companion object {
        const val MAX_IMAGES = 4
        const val TIMEOUT_US = 10_000L
        const val JOIN_MS = 500L
    }
}

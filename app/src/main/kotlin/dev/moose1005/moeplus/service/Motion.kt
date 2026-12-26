package dev.moose1005.moeplus.service

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.hardware.HardwareBuffer
import android.media.ImageReader
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.util.Log
import java.io.File
import java.util.concurrent.locks.LockSupport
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
    private var codec: MediaCodec
    private val mime: String
    private val format: MediaFormat
    private val worker: Thread
    private var current: android.media.Image? = null
    private var previous: android.media.Image? = null
    private var loopHold: android.media.Image? = null

    @Volatile
    var lastFrameNs = System.nanoTime()
        private set

    init {
        extractor.setDataSource(file.path)
        val track = (0 until extractor.trackCount).firstOrNull {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
        } ?: throw IllegalArgumentException("The file has no video track")
        format = extractor.getTrackFormat(track)
        mime = format.getString(MediaFormat.KEY_MIME) ?: throw IllegalArgumentException("The video track has no codec")
        val width = format.getInteger(MediaFormat.KEY_WIDTH)
        val height = format.getInteger(MediaFormat.KEY_HEIGHT)
        reader = ImageReader.newInstance(
            width, height, HardwareBuffer.RGBA_8888, MAX_IMAGES,
            HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE or HardwareBuffer.USAGE_GPU_COLOR_OUTPUT,
        )
        codec = MediaCodec.createDecoderByType(mime)
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
        codec.configure(format, reader.surface, null, 0)
        codec.start()
        extractor.selectTrack(track)
        worker = thread(name = "moe-motion", isDaemon = true) { decodeLoop() }
        Log.i(TAG, "Motion session open: ${file.name} ${width}x$height")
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
        lastFrameNs = System.nanoTime()
        return wrap(image)
    }

    fun loopBitmap(): Bitmap? = loopHold?.let { wrap(it) }

    private fun wrap(image: android.media.Image): Bitmap? {
        val buffer = image.hardwareBuffer ?: return null
        val bitmap = Bitmap.wrapHardwareBuffer(buffer, ColorSpace.get(ColorSpace.Named.SRGB))
        buffer.close()
        return bitmap
    }

    fun releaseLoop() {
        loopHold?.close()
        loopHold = null
    }

    private fun decodeLoop() {
        val info = MediaCodec.BufferInfo()
        var inputDone = false
        var anchorPtsUs = -1L
        var anchorNs = 0L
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
                    if (!end) {
                        if (anchorPtsUs < 0) {
                            anchorPtsUs = info.presentationTimeUs
                            anchorNs = System.nanoTime()
                        }
                        val waitNs = anchorNs + (info.presentationTimeUs - anchorPtsUs) * 1000 - System.nanoTime()
                        if (waitNs > 0) LockSupport.parkNanos(minOf(waitNs, MAX_PARK_NS))
                    }
                    codec.releaseOutputBuffer(index, true)
                    if (end && running) {
                        pendingLoop = true
                        anchorPtsUs = -1
                        Log.d(TAG, "Motion loop restart")
                        extractor.seekTo(0, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                        try {
                            codec.flush()
                        } catch (e: Exception) {
                            Log.w(TAG, "Motion flush failed; the decoder is recreated", e)
                            recreateCodec()
                        }
                        inputDone = false
                    }
                }
            }
        } catch (e: Exception) {
            if (running) {
                Log.w(TAG, "Motion decode failed", e)
                failed = true
            }
        }
    }

    private fun recreateCodec() {
        try {
            codec.release()
        } catch (e: Exception) {
            Unit
        }
        codec = MediaCodec.createDecoderByType(mime)
        codec.configure(format, reader.surface, null, 0)
        codec.start()
    }

    override fun close() {
        if (!running) return
        running = false
        Log.d(TAG, "Motion session close")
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
        const val TAG = "MoePlus"
        const val MAX_IMAGES = 6
        const val TIMEOUT_US = 10_000L
        const val JOIN_MS = 500L
        const val MAX_PARK_NS = 100_000_000L
    }
}

package dev.moose1005.moeplus.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

data class Blob(val hash: String, val bytes: Long, val mime: String, val width: Int, val height: Int)

data class Bounds(val mime: String, val width: Int, val height: Int)

data class VideoInfo(val mime: String, val width: Int, val height: Int, val durationMs: Long, val fps: Int, val rotation: Int)

data class MotionBlob(val video: Blob, val poster: Blob, val info: VideoInfo)

private const val POSTER_QUALITY = 90

fun decodeBounds(file: File): Bounds? {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, options)
    val mime = options.outMimeType ?: return null
    return Bounds(mime, options.outWidth, options.outHeight).takeIf { it.width > 0 && it.height > 0 }
}

interface VideoProbe {
    fun info(file: File): VideoInfo?
    fun poster(file: File, info: VideoInfo): ByteArray?
}

class AndroidVideoProbe : VideoProbe {
    override fun info(file: File): VideoInfo? {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.path)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
            } ?: return null
            val format = extractor.getTrackFormat(track)
            val codec = format.getString(MediaFormat.KEY_MIME).orEmpty()
            val width = format.getInteger(MediaFormat.KEY_WIDTH)
            val height = format.getInteger(MediaFormat.KEY_HEIGHT)
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(file.path)
                val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                val frames = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)?.toLongOrNull()
                val fps = if (frames != null && durationMs > 0) (frames * 1000.0 / durationMs).toInt().coerceIn(1, 120) else 30
                val mime = if (codec.contains("vp8") || codec.contains("vp9") || codec.contains("av01")) "video/webm" else "video/mp4"
                return VideoInfo(mime, width, height, durationMs, fps, rotation)
            } finally {
                retriever.release()
            }
        } catch (e: Exception) {
            return null
        } finally {
            extractor.release()
        }
    }

    override fun poster(file: File, info: VideoInfo): ByteArray? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.path)
            val us = info.durationMs * 1000
            val at = if (us < 2_000_000) 0L else us / 10
            val frame = retriever.getFrameAtTime(at, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: return null
            val bytes = ByteArrayOutputStream()
            frame.compress(Bitmap.CompressFormat.WEBP_LOSSY, POSTER_QUALITY, bytes)
            frame.recycle()
            bytes.toByteArray()
        } catch (e: Exception) {
            null
        } finally {
            retriever.release()
        }
    }
}

class Blobs(
    private val root: File,
    private val bounds: (File) -> Bounds? = ::decodeBounds,
    private val video: VideoProbe = AndroidVideoProbe(),
) {
    class Pins internal constructor() {
        internal val held = ArrayList<String>()
    }

    private class Received(val file: File, val hash: String, val bytes: Long)

    private val temp = File(root, "tmp")
    private val pinned = HashMap<String, Int>()
    private val writing = HashSet<File>()

    init {
        temp.mkdirs()
    }

    fun file(hash: String): File = File(root, hash)
    fun pins(): Pins = Pins()
    fun hold(pins: Pins, hash: String): Boolean = synchronized(pinned) {
        if (!file(hash).isFile) return false
        pin(pins, hash)
        true
    }

    fun adopt(pins: Pins, hashes: Collection<String>) = synchronized(pinned) {
        hashes.forEach { pin(pins, it) }
    }

    suspend fun install(pins: Pins, input: InputStream): Blob = withContext(Dispatchers.IO) {
        val received = receive(input)
        try {
            val image = bounds(received.file) ?: throw IOException("The file is not an image")
            commit(pins, received)
            Blob(received.hash, received.bytes, image.mime, image.width, image.height)
        } catch (e: Exception) {
            abandon(received)
            throw e
        }
    }

    suspend fun installMotion(pins: Pins, input: InputStream): MotionBlob = withContext(Dispatchers.IO) {
        val received = receive(input)
        try {
            val info = video.info(received.file) ?: throw IOException("The file is not a video")
            val posterBytes = video.poster(received.file, info) ?: throw IOException("The video has no usable frame")
            val poster = install(pins, ByteArrayInputStream(posterBytes))
            commit(pins, received)
            val sideways = info.rotation == 90 || info.rotation == 270
            val wide = if (sideways) info.height else info.width
            val tall = if (sideways) info.width else info.height
            MotionBlob(Blob(received.hash, received.bytes, info.mime, wide, tall), poster, info)
        } catch (e: Exception) {
            abandon(received)
            throw e
        }
    }

    private suspend fun receive(input: InputStream): Received {
        val file = synchronized(pinned) { File.createTempFile("blob", null, temp).also(writing::add) }
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            var bytes = 0L
            file.outputStream().use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    coroutineContext.ensureActive()
                    val read = input.read(buffer)
                    if (read < 0) break
                    bytes += read
                    if (bytes > MAX_BYTES) throw IOException("The media file is too large")
                    digest.update(buffer, 0, read)
                    output.write(buffer, 0, read)
                }
            }
            val hash = digest.digest().joinToString("") { "%02x".format(it) }
            return Received(file, hash, bytes)
        } catch (e: Exception) {
            synchronized(pinned) {
                writing -= file
                file.delete()
            }
            throw e
        }
    }

    private fun commit(pins: Pins, received: Received) = synchronized(pinned) {
        writing -= received.file
        pin(pins, received.hash)
        if (!file(received.hash).isFile && !received.file.renameTo(file(received.hash))) throw IOException("The media file cannot be stored")
    }

    private fun abandon(received: Received) = synchronized(pinned) {
        writing -= received.file
        received.file.delete()
    }

    fun release(pins: Pins, referenced: Set<String>) = synchronized(pinned) {
        val released = pins.held.toList()
        pins.held.clear()
        for (hash in released) {
            val count = pinned.getValue(hash) - 1
            if (count == 0) pinned.remove(hash) else pinned[hash] = count
        }
        released.distinct().filter { it !in referenced && it !in pinned }.forEach { file(it).delete() }
    }

    fun discard(hashes: Collection<String>) = synchronized(pinned) {
        hashes.filter { it !in pinned }.forEach { file(it).delete() }
    }

    fun sweep(referenced: Set<String>) = synchronized(pinned) {
        temp.listFiles()?.filter { it !in writing }?.forEach(File::delete)
        root.listFiles()?.filter { it.isFile && it.name !in referenced && it.name !in pinned }?.forEach(File::delete)
    }

    fun size(hashes: Collection<String>): Long = hashes.sumOf { file(it).length() }
    private fun pin(pins: Pins, hash: String) {
        pins.held += hash
        pinned[hash] = (pinned[hash] ?: 0) + 1
    }
    private companion object {
        const val MAX_BYTES = 64L * 1024 * 1024
    }
}

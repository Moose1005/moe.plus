package dev.moose1005.moeplus.data

import dev.moose1005.moeplus.Fixture
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BlobsTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val root get() = java.io.File(folder.root, "blobs")

    private fun Fixture.install(pins: Blobs.Pins, content: String) = runBlocking { blobs.install(pins, content.byteInputStream()) }

    @Test
    fun `the same content is stored once and stays while one pin holds it`() = Fixture(folder.root).use { fixture ->
        val first = fixture.blobs.pins()
        val second = fixture.blobs.pins()
        val blob = fixture.install(first, "image")
        assertEquals(blob, fixture.install(second, "image"))
        fixture.blobs.release(first, emptySet())
        assertTrue(fixture.blobs.file(blob.hash).isFile)
        fixture.blobs.release(second, emptySet())
        assertFalse(fixture.blobs.file(blob.hash).isFile)
    }

    @Test
    fun `a released image stays while the app data refers to it`() = Fixture(folder.root).use { fixture ->
        val pins = fixture.blobs.pins()
        val blob = fixture.install(pins, "image")
        fixture.blobs.release(pins, setOf(blob.hash))
        assertTrue(fixture.blobs.file(blob.hash).isFile)
    }

    @Test
    fun `a file that is not an image leaves nothing behind`() = Fixture(folder.root).use { fixture ->
        assertThrows(IOException::class.java) { fixture.install(fixture.blobs.pins(), Fixture.BROKEN) }
        assertEquals(listOf("tmp"), root.list()?.toList())
        assertEquals(0, java.io.File(root, "tmp").list()?.size)
    }

    @Test
    fun `the sweep keeps referenced and pinned images`() = Fixture(folder.root).use { fixture ->
        val referenced = fixture.stored("a")
        val pinned = fixture.stored("b")
        val unused = fixture.stored("c")
        val pins = fixture.blobs.pins()
        assertTrue(fixture.blobs.hold(pins, pinned.blob))
        fixture.blobs.sweep(setOf(referenced.blob))
        assertTrue(fixture.blobs.file(referenced.blob).isFile)
        assertTrue(fixture.blobs.file(pinned.blob).isFile)
        assertFalse(fixture.blobs.file(unused.blob).isFile)
    }

    private fun motionBlobs(probe: VideoProbe) =
        Blobs(root, { Bounds("image/webp", 720, 1280) }, probe)

    private val clipProbe = object : VideoProbe {
        override fun info(file: java.io.File) = VideoInfo("video/mp4", 720, 1280, 5000, 30, 0)
        override fun poster(file: java.io.File, info: VideoInfo) = byteArrayOf(9, 9, 9)
    }

    @Test
    fun `a motion install stores the video and its poster and pins both`() {
        val blobs = motionBlobs(clipProbe)
        val pins = blobs.pins()
        val motion = runBlocking { blobs.installMotion(pins, "video".byteInputStream()) }
        assertEquals("video/mp4", motion.video.mime)
        assertEquals(720, motion.video.width)
        assertTrue(blobs.file(motion.video.hash).isFile)
        assertTrue(blobs.file(motion.poster.hash).isFile)
        blobs.release(pins, emptySet())
        assertFalse(blobs.file(motion.video.hash).isFile)
        assertFalse(blobs.file(motion.poster.hash).isFile)
    }

    @Test
    fun `a sideways video reports display dimensions`() {
        val probe = object : VideoProbe {
            override fun info(file: java.io.File) = VideoInfo("video/mp4", 1280, 720, 5000, 30, 90)
            override fun poster(file: java.io.File, info: VideoInfo) = byteArrayOf(9)
        }
        val blobs = motionBlobs(probe)
        val motion = runBlocking { blobs.installMotion(blobs.pins(), "video".byteInputStream()) }
        assertEquals(720, motion.video.width)
        assertEquals(1280, motion.video.height)
        assertEquals(90, motion.info.rotation)
    }

    @Test
    fun `a file that is not a video leaves nothing behind`() {
        val probe = object : VideoProbe {
            override fun info(file: java.io.File): VideoInfo? = null
            override fun poster(file: java.io.File, info: VideoInfo): ByteArray? = null
        }
        val blobs = motionBlobs(probe)
        assertThrows(IOException::class.java) { runBlocking { blobs.installMotion(blobs.pins(), "nope".byteInputStream()) } }
        assertEquals(listOf("tmp"), root.list()?.toList())
        assertEquals(0, java.io.File(root, "tmp").list()?.size)
    }
}

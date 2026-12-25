package dev.moose1005.moeplus.model

import dev.moose1005.moeplus.data.decodeUpgraded
import dev.moose1005.moeplus.data.moeJson
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MotionTest {
    private val video = Image(
        "folder:clip", "videohash", "video/mp4", 720, 1280, 1000, Provider.FOLDER,
        title = "clip.mp4", motion = Motion("posterhash", 5000, 30),
    )

    @Test
    fun `the blob set includes motion posters`() {
        val data = AppData(shown = mapOf(Screen.HOME to Shown(video, 0)))
        assertEquals(setOf("videohash", "posterhash"), data.blobs())
    }

    @Test
    fun `state without motion fields still decodes`() {
        val data = decodeUpgraded<AppData>("""{"sources":[],"home":{"sourceId":null,"frequency":"EVERY_SCREEN_OFF"}}""")
        assertEquals(MotionPolicy.ANIMATE, data.homeMotion)
        assertEquals(MotionPolicy.STILL, data.lockMotion)
        assertNull(data.shown(Screen.HOME))
    }

    @Test
    fun `motion survives a serialization round trip`() {
        val data = AppData(favorites = listOf(video))
        val back = moeJson.decodeFromString<AppData>(moeJson.encodeToString(data))
        assertEquals(video, back.favorites.single())
    }

    @Test
    fun `the motion policy is set per screen`() {
        val data = AppData().withMotion(Screen.LOCK, MotionPolicy.ANIMATE).withMotion(Screen.HOME, MotionPolicy.STILL)
        assertEquals(MotionPolicy.ANIMATE, data.motion(Screen.LOCK))
        assertEquals(MotionPolicy.STILL, data.motion(Screen.HOME))
    }
}

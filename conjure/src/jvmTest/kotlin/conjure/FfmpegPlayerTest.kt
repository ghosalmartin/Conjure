package conjure

import org.bytedeco.ffmpeg.global.avcodec
import org.bytedeco.ffmpeg.global.avutil
import org.bytedeco.javacv.FFmpegFrameRecorder
import org.bytedeco.javacv.Frame
import java.io.File
import java.nio.ByteBuffer
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The desktop player, on a two-second video made for the test: 20 frames at 10 a second. */
class FfmpegPlayerTest {

    private val video = File.createTempFile("conjure", ".mp4").also { file ->
        FFmpegFrameRecorder(file, 64, 48).apply {
            format = "mp4"
            videoCodec = avcodec.AV_CODEC_ID_MPEG4
            pixelFormat = avutil.AV_PIX_FMT_YUV420P
            frameRate = 10.0
            start()
            repeat(20) { i ->
                val frame = Frame(64, 48, Frame.DEPTH_UBYTE, 3)
                val pixels = frame.image[0] as ByteBuffer
                while (pixels.hasRemaining()) pixels.put((i * 12).toByte())
                pixels.rewind()
                record(frame, avutil.AV_PIX_FMT_BGR24)
            }
            stop()
            release()
        }
    }
    private var player: FfmpegPlayer? = null

    @AfterTest
    fun cleanUp() {
        player?.release()
        video.delete()
    }

    private fun until(what: String, timeoutMs: Long = 5000, check: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (!check()) {
            if (System.currentTimeMillis() > end) throw AssertionError("Timed out waiting for $what")
            Thread.sleep(20)
        }
    }

    @Test
    fun `plays, pauses, seeks and ends`() {
        assertTrue(playsMedia)
        val p = FfmpegPlayer(video.absolutePath, PlayerOptions(autoplay = false, loop = false, muted = true)).also { player = it }

        // Not playing, it shows its first frame, and knows how long it is.
        until("the first frame") { p.frame != null }
        assertFalse(p.playback.playing)
        assertEquals(2.0, assertNotNull(p.playback.duration), 0.15)
        assertEquals(0.0, p.playback.position, 0.05)

        p.play()
        until("playing on") { p.playback.position >= 0.5 }
        assertTrue(p.playback.playing)

        // Paused, a seek goes there, and shows the frame there.
        p.pause()
        p.seek(1.5)
        until("the seek") { kotlin.math.abs(p.playback.position - 1.5) < 0.11 }
        Thread.sleep(300)
        assertEquals(1.5, p.playback.position, 0.11)
        assertFalse(p.playback.playing)

        p.play()
        until("the end") { p.playback.ended }
        assertFalse(p.playback.playing)

        // Played again from the end: from the start.
        p.play()
        until("playing again") { p.playback.playing && p.playback.position < 1.0 }
    }

    @Test
    fun `loops`() {
        val p = FfmpegPlayer(video.absolutePath, PlayerOptions(autoplay = true, loop = true, muted = true)).also { player = it }
        until("near the end") { p.playback.position >= 1.7 }
        until("round again", 3000) { p.playback.position < 0.5 }
        assertFalse(p.playback.ended)
        assertTrue(p.playback.playing)
    }

    @Test
    fun `a url that doesn't open plays nothing and doesn't buffer forever`() {
        val p = FfmpegPlayer(File(video.parentFile, "missing-${System.nanoTime()}.mp4").absolutePath, PlayerOptions(autoplay = true, loop = false, muted = true)).also { player = it }
        until("giving up") { !p.playback.buffering }
        assertEquals(null, p.frame)
    }
}

package conjure

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import org.bytedeco.ffmpeg.global.avutil
import org.bytedeco.javacpp.Loader
import org.bytedeco.javacv.FFmpegFrameGrabber
import org.bytedeco.javacv.Frame
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.ShortBuffer
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.SourceDataLine
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * On desktop, FFmpeg, through JavaCV, decodes video and audio. The app brings FFmpeg's native libraries for the systems
 * it runs on, `org.bytedeco:ffmpeg` and `org.bytedeco:javacpp` with a platform's classifier, as `macosx-arm64`; without
 * them nothing plays, and a video shows its poster and a message.
 */
internal actual val playsMedia: Boolean by lazy {
    runCatching {
        Loader.load(org.bytedeco.ffmpeg.global.avformat::class.java)
        // Only what goes wrong, not each stream's details as it opens.
        avutil.av_log_set_level(avutil.AV_LOG_ERROR)
    }
        .onFailure { System.err.println("Conjure: no FFmpeg for this system, so media doesn't play: $it") }
        .isSuccess
}

@Composable
internal actual fun rememberPlayer(url: String, options: PlayerOptions): Player {
    val player = remember(url) { FfmpegPlayer(url, options) }
    DisposableEffect(player) { onDispose { player.release() } }
    return player
}

/** The latest frame, drawn as the video's `fit` says. Desktop has no controls of its own: content draws its own. */
@Composable
internal actual fun PlayerSurface(player: Player, controls: Boolean, cover: Boolean, modifier: Modifier) {
    val frame = (player as FfmpegPlayer).frame
    Canvas(modifier.clipToBounds()) {
        val image = frame ?: return@Canvas
        val scale = if (cover) maxOf(size.width / image.width, size.height / image.height) else min(size.width / image.width, size.height / image.height)
        val w = (image.width * scale).roundToInt()
        val h = (image.height * scale).roundToInt()
        drawImage(
            image,
            dstOffset = IntOffset(((size.width - w) / 2).roundToInt(), ((size.height - h) / 2).roundToInt()),
            dstSize = IntSize(w, h),
            filterQuality = FilterQuality.Medium,
        )
    }
}

/**
 * Plays [url] on a thread of its own, which alone touches the grabber: it opens it, decodes, keeps frames to their
 * time, and does what it is asked, through the fields here, between frames. Frames are scaled down to at most
 * [MAX_WIDTH] wide, which is plenty for a phone-sized window and keeps copying each one cheap.
 */
internal class FfmpegPlayer(private val url: String, options: PlayerOptions) : Player {
    var frame: ImageBitmap? by mutableStateOf(null)
        private set

    private val lock = Object()
    @Volatile private var playing = options.autoplay
    @Volatile private var muted = options.muted
    @Volatile private var seekTo: Double? = options.start.takeIf { it > 0 }
    @Volatile private var running = true
    @Volatile private var buffering = true
    @Volatile private var ended = false
    @Volatile private var position = options.start
    @Volatile private var duration: Double? = null
    private val loop = options.loop

    private val thread = Thread(::run, "conjure-media").apply { isDaemon = true; start() }

    override val playback: Playback
        get() = Playback(playing = playing && !ended, buffering = buffering, ended = ended, position = position, duration = duration)

    override fun play() = command {
        if (ended) { seekTo = 0.0; ended = false }
        playing = true
    }

    override fun pause() = command { playing = false }

    override fun seek(seconds: Double) = command {
        seekTo = seconds.coerceAtLeast(0.0)
        ended = false
    }

    override fun mute(muted: Boolean) = command { this.muted = muted }

    override fun release() = command { running = false }

    private inline fun command(change: () -> Unit) = synchronized(lock) {
        change()
        lock.notifyAll()
    }

    private fun run() {
        if (!playsMedia) return
        val grabber = FFmpegFrameGrabber(url).apply {
            pixelFormat = avutil.AV_PIX_FMT_BGRA
            sampleFormat = avutil.AV_SAMPLE_FMT_S16
            audioChannels = 2
        }
        var line: SourceDataLine? = null
        try {
            grabber.start()
            if (grabber.imageWidth > MAX_WIDTH) {
                grabber.imageHeight = grabber.imageHeight * MAX_WIDTH / grabber.imageWidth
                grabber.imageWidth = MAX_WIDTH
            }
            duration = grabber.lengthInTime.takeIf { it > 0 }?.let { it / 1_000_000.0 }
            val hasAudio = grabber.audioChannels > 0 && grabber.sampleRate > 0
            // Where the clock started: the wall time, in nanoseconds, at which the media was at mediaAt, in microseconds.
            var wallAt = System.nanoTime()
            var mediaAt = 0L
            var showNext = true
            while (running) {
                // Asked to go somewhere: there, the frame there shown even when paused, and the clock from it.
                seekTo?.let { to ->
                    seekTo = null
                    grabber.setTimestamp((to * 1_000_000).toLong(), true)
                    line?.flush()
                    showNext = true
                }
                if (!playing && !showNext) {
                    line?.stop()
                    synchronized(lock) { while (running && !playing && seekTo == null) lock.wait() }
                    line?.start()
                    wallAt = System.nanoTime()
                    mediaAt = (position * 1_000_000).toLong()
                    continue
                }
                val sound = hasAudio && !muted && playing
                if (sound && line == null) line = openLine(grabber.sampleRate)
                if (!sound) line?.flush()
                val got: Frame? = grabber.grabFrame(sound, true, true, false, true)
                if (got == null) {
                    if (loop) { grabber.setTimestamp(0, true); wallAt = System.nanoTime(); mediaAt = 0; continue }
                    ended = true
                    playing = false
                    duration = duration ?: position
                    synchronized(lock) { while (running && !playing && seekTo == null) lock.wait() }
                    continue
                }
                buffering = false
                val at = got.timestamp
                if (got.image != null) {
                    if (showNext) {
                        // The first frame after opening, seeking or pausing starts the clock.
                        wallAt = System.nanoTime()
                        mediaAt = at
                        showNext = false
                    } else {
                        val due = wallAt + (at - mediaAt) * 1000
                        val wait = due - System.nanoTime()
                        // Far behind, as after a stall on the network: start the clock again from here.
                        if (wait < -250_000_000) { wallAt = System.nanoTime(); mediaAt = at }
                        else if (wait > 0) synchronized(lock) { if (running && playing && seekTo == null) lock.wait(wait / 1_000_000, (wait % 1_000_000).toInt()) }
                        if (seekTo != null || !running) continue
                    }
                    frame = image(got)
                    position = at / 1_000_000.0
                } else if (got.samples != null && sound) {
                    line?.let { write(it, got.samples[0] as ShortBuffer) }
                }
            }
        } catch (e: InterruptedException) {
            // Released.
        } catch (e: Exception) {
            System.err.println("Conjure: couldn't play $url: $e")
        } finally {
            buffering = false
            runCatching { line?.close() }
            runCatching { grabber.close() }
        }
    }

    /** A copy of [frame]'s picture, which the grabber reuses for the next. */
    private fun image(frame: Frame): ImageBitmap {
        val buffer = (frame.image[0] as ByteBuffer).duplicate()
        val bytes = ByteArray(frame.imageStride * frame.imageHeight).also { buffer.rewind(); buffer.get(it, 0, min(it.size, buffer.remaining())) }
        val info = ImageInfo(frame.imageWidth, frame.imageHeight, ColorType.BGRA_8888, ColorAlphaType.OPAQUE)
        return Image.makeRaster(info, bytes, frame.imageStride).toComposeImageBitmap()
    }

    private fun openLine(rate: Int): SourceDataLine? = runCatching {
        val format = AudioFormat(rate.toFloat(), 16, 2, true, false)
        AudioSystem.getSourceDataLine(format).apply { open(format, rate * 4 / 2); start() }
    }.getOrNull()

    private fun write(line: SourceDataLine, samples: ShortBuffer) {
        val shorts = samples.duplicate().also { it.rewind() }
        val bytes = ByteBuffer.allocate(shorts.remaining() * 2).order(ByteOrder.LITTLE_ENDIAN)
        bytes.asShortBuffer().put(shorts)
        line.write(bytes.array(), 0, bytes.capacity())
    }

    private companion object {
        const val MAX_WIDTH = 960
    }
}

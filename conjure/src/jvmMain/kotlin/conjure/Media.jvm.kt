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
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import org.bytedeco.ffmpeg.global.avutil
import org.bytedeco.javacpp.Loader
import org.bytedeco.javacv.FFmpegFrameGrabber
import org.bytedeco.javacv.Frame
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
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
internal actual val playsMedia: Boolean get() = ffmpeg.value

/** Known once FFmpeg's libraries have loaded, or failed to: loading them takes half a second or more. */
internal actual val playsMediaIfKnown: Boolean? get() = if (ffmpeg.isInitialized()) ffmpeg.value else null

private val ffmpeg = lazy {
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
    val ffmpeg = player as FfmpegPlayer
    val frame = ffmpeg.frame
    Canvas(modifier.clipToBounds().onSizeChanged { ffmpeg.fit(it.width, it.height, cover) }) {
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
 * time, and does what it is asked, through the fields here, between frames. Frames are scaled to the size they are
 * drawn at, never up, and at most [MAX_WIDTH] wide until that is known, so that a small tile decodes little; and each
 * goes into one of three bitmaps in turn, so that playing makes no garbage: one is written while another is drawn.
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
    @Volatile private var drawnWidth = 0
    @Volatile private var drawnHeight = 0
    @Volatile private var drawnCover = false
    private val bitmaps = Array(3) { Bitmap() }
    private val drawn = arrayOfNulls<ImageBitmap>(3)
    private var next = 0
    private var bytes = ByteArray(0)

    /** Says the picture is drawn [width] by [height] pixels, filling it if [cover]: frames are decoded to fit. */
    fun fit(width: Int, height: Int, cover: Boolean) {
        drawnWidth = width
        drawnHeight = height
        drawnCover = cover
    }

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
            val sourceWidth = grabber.imageWidth
            val sourceHeight = grabber.imageHeight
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
                if (sourceWidth > 0 && sourceHeight > 0) scaleTo(grabber, sourceWidth, sourceHeight)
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
            synchronized(bitmaps) { bitmaps.forEach { runCatching { it.close() } } }
        }
    }

    /** Has the grabber scale frames to the size they are drawn at, as near as the source allows and never up. */
    private fun scaleTo(grabber: FFmpegFrameGrabber, sourceWidth: Int, sourceHeight: Int) {
        val w = drawnWidth
        val h = drawnHeight
        val scale = if (w <= 0 || h <= 0) min(1f, MAX_WIDTH.toFloat() / sourceWidth)
        else {
            val fits = if (drawnCover) maxOf(w.toFloat() / sourceWidth, h.toFloat() / sourceHeight) else min(w.toFloat() / sourceWidth, h.toFloat() / sourceHeight)
            min(1f, fits)
        }
        // Even sizes, which scalers like, and not so small as to be nothing.
        val width = ((sourceWidth * scale).roundToInt() / 2 * 2).coerceAtLeast(16)
        val height = ((sourceHeight * scale).roundToInt() / 2 * 2).coerceAtLeast(16)
        if (width != grabber.imageWidth || height != grabber.imageHeight) {
            grabber.imageWidth = width
            grabber.imageHeight = height
        }
    }

    /** [frame]'s picture, which the grabber reuses for the next, copied into the next of the bitmaps. */
    private fun image(frame: Frame): ImageBitmap {
        val buffer = (frame.image[0] as ByteBuffer).duplicate()
        val size = frame.imageStride * frame.imageHeight
        if (bytes.size != size) bytes = ByteArray(size)
        buffer.rewind()
        buffer.get(bytes, 0, min(size, buffer.remaining()))
        val i = next
        next = (next + 1) % bitmaps.size
        val bitmap = bitmaps[i]
        val info = ImageInfo(frame.imageWidth, frame.imageHeight, ColorType.BGRA_8888, ColorAlphaType.OPAQUE)
        synchronized(bitmaps) {
            bitmap.installPixels(info, bytes, frame.imageStride)
            bitmap.setImmutable()
        }
        return drawn[i] ?: bitmap.asComposeImageBitmap().also { drawn[i] = it }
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

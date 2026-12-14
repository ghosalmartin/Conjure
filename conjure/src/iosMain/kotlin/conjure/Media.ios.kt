package conjure

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.UIKitViewController
import kotlinx.cinterop.ExperimentalForeignApi
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioSessionCategoryPlayback
import platform.AVFAudio.setActive
import platform.AVFoundation.AVLayerVideoGravityResizeAspect
import platform.AVFoundation.AVLayerVideoGravityResizeAspectFill
import platform.AVFoundation.AVPlayer
import platform.AVFoundation.AVPlayerItemDidPlayToEndTimeNotification
import platform.AVFoundation.AVPlayerTimeControlStatusPaused
import platform.AVFoundation.AVPlayerTimeControlStatusWaitingToPlayAtSpecifiedRate
import platform.AVFoundation.currentItem
import platform.AVFoundation.currentTime
import platform.AVFoundation.duration
import platform.AVFoundation.muted
import platform.AVFoundation.pause
import platform.AVFoundation.play
import platform.AVFoundation.seekToTime
import platform.AVFoundation.timeControlStatus
import platform.AVKit.AVPlayerViewController
import platform.CoreMedia.CMTimeGetSeconds
import platform.CoreMedia.CMTimeMakeWithSeconds
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSThread
import platform.Foundation.NSURL
import platform.darwin.NSObjectProtocol
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

internal actual val playsMedia: Boolean = true

/** On iOS, AVPlayer. */
@Composable
internal actual fun rememberPlayer(url: String, options: PlayerOptions): Player {
    val player = remember(url) { AVPlayerPlayer(url, options) }
    DisposableEffect(player) { onDispose { player.release() } }
    return player
}

/** On iOS, an AVPlayerViewController, with its own controls if asked. */
@Composable
internal actual fun PlayerSurface(player: Player, controls: Boolean, cover: Boolean, modifier: Modifier) {
    val av = (player as AVPlayerPlayer).av
    // A view for each player: a new url makes a new player, and the view must show it rather than the one released.
    key(player) {
        UIKitViewController(
            factory = { AVPlayerViewController().apply { this.player = av } },
            modifier = modifier,
            update = {
                it.showsPlaybackControls = controls
                it.videoGravity = if (cover) AVLayerVideoGravityResizeAspectFill else AVLayerVideoGravityResizeAspect
            },
            onRelease = { it.player = null },
        )
    }
}

@OptIn(ExperimentalForeignApi::class)
private class AVPlayerPlayer(url: String, options: PlayerOptions) : Player {
    val av = AVPlayer(uRL = NSURL.URLWithString(url) ?: NSURL.URLWithString("about:blank")!!)
    private var ended = false
    private var released = false

    /** At the end, it starts again if it loops; otherwise it stays ended until played again. */
    private val observer: NSObjectProtocol = NSNotificationCenter.defaultCenter.addObserverForName(
        AVPlayerItemDidPlayToEndTimeNotification, av.currentItem, NSOperationQueue.mainQueue,
    ) { _ ->
        if (options.loop) {
            av.seekToTime(CMTimeMakeWithSeconds(0.0, TIMESCALE))
            av.play()
        } else ended = true
    }

    init {
        av.muted = options.muted
        if (options.start > 0) av.seekToTime(CMTimeMakeWithSeconds(options.start, TIMESCALE))
        if (options.autoplay) play()
    }

    /** So sound plays with the ring switch silent, as video does: only with sound, so a muted one leaves other apps' alone. */
    private fun sound() {
        if (av.muted) return
        AVAudioSession.sharedInstance().setCategory(AVAudioSessionCategoryPlayback, null)
        AVAudioSession.sharedInstance().setActive(true, null)
    }

    private fun onMain(block: () -> Unit) {
        if (NSThread.isMainThread) block() else dispatch_async(dispatch_get_main_queue(), block)
    }

    override val playback: Playback
        get() {
            val status = av.timeControlStatus
            val duration = av.currentItem?.let { CMTimeGetSeconds(it.duration) }?.takeIf { it.isFinite() && it > 0 }
            return Playback(
                playing = !ended && status != AVPlayerTimeControlStatusPaused,
                buffering = status == AVPlayerTimeControlStatusWaitingToPlayAtSpecifiedRate,
                ended = ended,
                position = CMTimeGetSeconds(av.currentTime()).takeIf { it.isFinite() } ?: 0.0,
                duration = duration,
            )
        }

    override fun play() = onMain {
        if (released) return@onMain
        if (ended) {
            ended = false
            av.seekToTime(CMTimeMakeWithSeconds(0.0, TIMESCALE))
        }
        sound()
        av.play()
    }

    override fun pause() = onMain { av.pause() }

    override fun seek(seconds: Double) = onMain {
        ended = false
        av.seekToTime(CMTimeMakeWithSeconds(seconds, TIMESCALE))
    }

    override fun mute(muted: Boolean) = onMain {
        av.muted = muted
        if (av.timeControlStatus != AVPlayerTimeControlStatusPaused) sound()
    }

    override fun release() = onMain {
        released = true
        av.pause()
        NSNotificationCenter.defaultCenter.removeObserver(observer)
    }

    private companion object {
        const val TIMESCALE = 600
    }
}

package conjure

import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player as Media3Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView

internal actual val playsMedia: Boolean = true

internal actual val playsMediaIfKnown: Boolean? = true

/** Media3's cache for [MediaCache], one for the app. */
private object Media3Cache {
    private var cache: SimpleCache? = null

    @androidx.annotation.OptIn(UnstableApi::class)
    fun of(context: android.content.Context): SimpleCache = synchronized(this) {
        cache ?: SimpleCache(java.io.File(context.cacheDir, "media"), LeastRecentlyUsedCacheEvictor(MediaCache.maxBytes), StandaloneDatabaseProvider(context)).also { cache = it }
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
private fun exoPlayer(context: android.content.Context): ExoPlayer {
    val source = CacheDataSource.Factory()
        .setCache(Media3Cache.of(context))
        .setUpstreamDataSourceFactory(DefaultDataSource.Factory(context))
        .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    return ExoPlayer.Builder(context).setMediaSourceFactory(DefaultMediaSourceFactory(source)).build()
}

/** On Android, Media3's ExoPlayer. */
@Composable
internal actual fun rememberPlayerMaker(): (url: String, options: PlayerOptions) -> Player {
    val context = LocalContext.current.applicationContext
    // The cache reads its index from the disk when it is first made: ahead of the first player, off the main thread.
    LaunchedEffect(context) { withContext(Dispatchers.IO) { Media3Cache.of(context) } }
    return remember(context) { { url, options -> ExoPlayerPlayer(exoPlayer(context), url, options) } }
}

/** On Android, Media3's PlayerView, with its own controls if asked. */
@Composable
internal actual fun PlayerSurface(player: Player, controls: Boolean, cover: Boolean, modifier: Modifier) {
    val exo = (player as ExoPlayerPlayer).exo
    // A view for each player: a new url makes a new player, and the view must show it rather than the one released.
    key(player) {
        AndroidView(
            factory = { PlayerView(it).apply { this.player = exo } },
            update = {
                it.useController = controls
                it.resizeMode = if (cover) AspectRatioFrameLayout.RESIZE_MODE_ZOOM else AspectRatioFrameLayout.RESIZE_MODE_FIT
            },
            onRelease = { it.player = null },
            modifier = modifier,
        )
    }
}

private class ExoPlayerPlayer(val exo: ExoPlayer, url: String, options: PlayerOptions) : Player {
    private val main = Handler(Looper.getMainLooper())

    init {
        exo.setMediaItem(MediaItem.fromUri(url))
        exo.repeatMode = if (options.loop) Media3Player.REPEAT_MODE_ONE else Media3Player.REPEAT_MODE_OFF
        exo.volume = if (options.muted) 0f else 1f
        // With sound it takes the audio focus, pausing for a call and giving way to other apps; muted, it leaves it.
        exo.setAudioAttributes(MEDIA, !options.muted)
        exo.setHandleAudioBecomingNoisy(true)
        if (options.start > 0) exo.seekTo((options.start * 1000).toLong())
        exo.playWhenReady = options.autoplay
        exo.prepare()
    }

    /** ExoPlayer is used only on the thread it was made on: the main one. */
    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block)
    }

    override val playback: Playback
        get() = Playback(
            // Meaning to play: buffering in the middle of playing is still playing; waiting on the audio focus isn't.
            playing = exo.playWhenReady && exo.playbackSuppressionReason == Media3Player.PLAYBACK_SUPPRESSION_REASON_NONE &&
                exo.playbackState.let { it == Media3Player.STATE_READY || it == Media3Player.STATE_BUFFERING },
            buffering = exo.playbackState == Media3Player.STATE_BUFFERING,
            ended = exo.playbackState == Media3Player.STATE_ENDED,
            position = exo.currentPosition / 1000.0,
            duration = exo.duration.takeIf { it != C.TIME_UNSET && it > 0 }?.let { it / 1000.0 },
        )

    override fun play() = onMain {
        // Played again from the end: from the start.
        if (exo.playbackState == Media3Player.STATE_ENDED) exo.seekTo(0)
        exo.play()
    }

    override fun pause() = onMain { exo.pause() }

    override fun toggle() = onMain { if (playback.playing) exo.pause() else play() }

    override fun seek(seconds: Double) = onMain { exo.seekTo((seconds * 1000).toLong()) }

    override fun mute(muted: Boolean) = onMain {
        exo.volume = if (muted) 0f else 1f
        exo.setAudioAttributes(MEDIA, !muted)
    }

    override fun release() = onMain { exo.release() }

    private companion object {
        val MEDIA: AudioAttributes = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build()
    }
}

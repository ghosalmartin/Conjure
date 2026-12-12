package conjure

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier

/** On desktop nothing plays: a video shows its poster and a message, and actions do nothing. */
internal actual val playsMedia: Boolean = false

@Composable
internal actual fun rememberPlayer(url: String, options: PlayerOptions): Player = remember(url) { Silent }

@Composable
internal actual fun PlayerSurface(player: Player, controls: Boolean, cover: Boolean, modifier: Modifier) {
    Box(modifier)
}

/** A player that never plays. */
private object Silent : Player {
    override val playback: Playback = Playback()
    override fun play() {}
    override fun pause() {}
    override fun seek(seconds: Double) {}
    override fun mute(muted: Boolean) {}
    override fun release() {}
}

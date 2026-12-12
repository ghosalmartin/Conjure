package conjure

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlin.math.roundToLong

/*
 * Video and audio: `video` draws a player, `audio` plays without one. Both take
 *
 * - `url`, what to play, and `id`, the name actions control it by;
 * - `autoplay`, to start as soon as it can, `loop`, to start again at the end, and `muted`;
 * - `state`, a route, where what it is doing is written, about every half second while it changes: `playing`,
 *   `buffering` and `ended`, true or false; `position` and `duration`, in seconds; `progress`, from 0 to 1; and
 *   `elapsed` and `total`, the same as text, such as "1:05", for content to show as it is.
 *
 * `play`, true or false, plays or pauses it whenever it changes, as when only the video on the page scrolled to should
 * play; it starts as `play` says, whatever `autoplay` says.
 *
 * A video also takes `controls`, to show the platform's own; `fit`, "contain", the default, to show all of the picture,
 * or "cover", to fill its box and crop what is over; and `poster`, an image shown over it until it first plays; a tap
 * on the poster plays it. Without a height or an `aspect`, a video is 16:9. On desktop there is no player: the
 * poster is shown, with a message, and actions do nothing.
 *
 * An audio draws its `children`, if it has any, so content can put its own controls around it.
 *
 * Actions control a player by its `id` with a `media` step: `{"media": "play", "id": "trailer"}`, and "pause",
 * "toggle", "mute", "unmute", or "seek", with `to`, in seconds. Each player emits, with its `id`, `url`, `position`
 * and `duration`:
 * - `media.play` and `media.pause`, when it starts and stops, however that happened, going from the screen included;
 * - `media.ended`, when it reaches the end, or starts again from it when it loops;
 * - `media.progress`, as it passes each quarter, with `quartile`: 25, 50, 75 and 100, once each time through.
 */

/** What a player is doing: [position] and [duration] in seconds, the duration null until it is known. */
public data class Playback(
    val playing: Boolean = false,
    val buffering: Boolean = false,
    val ended: Boolean = false,
    val position: Double = 0.0,
    val duration: Double? = null,
)

/** A player that actions can control, by the `id` it was drawn with. */
public interface MediaController {
    /** What it is doing now. */
    public val playback: Playback

    public fun play()
    public fun pause()
    public fun seek(seconds: Double)
    public fun mute(muted: Boolean)
    public fun toggle(): Unit = if (playback.playing) pause() else play()
}

/** The players drawn now, by `id`, for `media` steps to control. */
public class MediaControllers {
    private val players = MutableStateFlow<Map<String, MediaController>>(emptyMap())

    /** The player drawn with [id], if one is drawn now. */
    public operator fun get(id: String): MediaController? = players.value[id]

    /** Makes [controller] the one actions reach by [id], until it is [unregister]ed. */
    public fun register(id: String, controller: MediaController): Unit = players.update { it + (id to controller) }

    /** Forgets [controller], if it is still the one for [id]; a newer one with the same id stays. */
    public fun unregister(id: String, controller: MediaController): Unit = players.update { if (it[id] === controller) it - id else it }

    private val keepPlaying = MutableStateFlow<Set<String>>(emptySet())
    private var paused: List<MediaController> = emptyList()
    private var unnamed = 0

    /**
     * A name for a player drawn without an `id`, so it is registered all the same, and pauses with the app. No step
     * names it: it starts with a character content doesn't write.
     */
    internal fun unnamed(): String = "\u0000player${unnamed++}"

    /** Says the player with [id] plays on in the background, or not. */
    public fun playsInBackground(id: String, plays: Boolean): Unit = keepPlaying.update { if (plays) it + id else it - id }

    /** Pauses every player playing, except those that play in the background, remembering which. */
    internal fun pause() {
        paused = players.value.filter { (id, player) -> player.playback.playing && id !in keepPlaying.value }.values.toList()
        for (player in paused) player.pause()
    }

    /** Plays again the players [pause] paused, that are still drawn. */
    internal fun resume() {
        val drawn = players.value.values.toSet()
        for (player in paused) if (player in drawn) player.play()
        paused = emptyList()
    }
}

/**
 * Does a computed `media` step: plays, pauses, toggles, mutes, unmutes or seeks the player drawn with its `id`. A step
 * for a player that isn't drawn, or that it doesn't know, does nothing.
 */
internal fun Spellbook.media(step: Map<*, *>) {
    val id = step["id"]?.toString() ?: return
    val player = media[id] ?: return
    when (step["media"]) {
        "play" -> player.play()
        "pause" -> player.pause()
        "toggle" -> player.toggle()
        "mute" -> player.mute(true)
        "unmute" -> player.mute(false)
        "seek" -> (step["to"] as? Number)?.toDouble()?.let { player.seek(it.coerceAtLeast(0.0)) }
    }
}

/**
 * Turns what a player does into what content sees: [report] is given its playback at each tick, writes it at [state]
 * when it has changed, and emits `media.*` events as it starts, stops, ends and passes each quarter. [properties] go
 * with every event.
 */
internal class PlaybackReporter(
    state: List<Any>?,
    private val properties: Map<String, Any?>,
    private val write: suspend (List<Any>, Any?) -> Unit,
    private val emit: suspend (String, Map<String, Any?>) -> Unit,
) {
    private var last: Playback? = null
    private var written: Map<String, Any?>? = null
    private val passed = mutableSetOf<Int>()

    /** Where it writes; a new route is written at once, whether or not the playback has changed. */
    var state: List<Any>? = state
        set(value) {
            if (value != field) written = null
            field = value
        }

    /**
     * Says the player has stopped, as it goes: what it last reported, not playing, is written at its state, and
     * `media.pause` is emitted if it was playing, so neither the store nor analytics are left thinking it plays on.
     */
    suspend fun stop() {
        val now = last ?: return
        if (now.playing || now.buffering) report(now.copy(playing = false, buffering = false))
    }

    suspend fun report(now: Playback) {
        val before = last
        last = now
        val duration = now.duration?.takeIf { it > 0 }
        fun event(name: String, extra: Map<String, Any?> = emptyMap()) =
            properties + mapOf("position" to seconds(now.position), "duration" to duration?.let(::seconds)) + extra

        // Looping: from near the end back to near the start is one time through ended, and another begun.
        val wrapped = before != null && duration != null && before.position >= duration * 0.9 && now.position < before.position - 1
        if (wrapped) {
            for (q in QUARTILES) if (q !in passed) { passed += q; emit("media.progress", event("media.progress", mapOf("quartile" to q))) }
            emit("media.ended", event("media.ended"))
            passed.clear()
        }
        if (now.playing && before?.playing != true) emit("media.play", event("media.play"))
        if (!now.playing && before?.playing == true && !now.ended) emit("media.pause", event("media.pause"))
        if (duration != null) {
            val reached = if (now.ended) 100 else (now.position / duration * 100).toInt()
            for (q in QUARTILES) if (reached >= q && q !in passed) {
                passed += q
                emit("media.progress", event("media.progress", mapOf("quartile" to q)))
            }
        }
        if (now.ended && before?.ended != true) emit("media.ended", event("media.ended"))
        // Played again after the end: another time through.
        if (!now.ended && before?.ended == true) passed.clear()

        val route = state
        if (route != null) {
            val values = values(now)
            if (values != written) {
                written = values
                write(route, values)
            }
        }
    }

    companion object {
        private val QUARTILES = listOf(25, 50, 75, 100)

        /** What is written at a player's `state`. */
        fun values(playback: Playback): Map<String, Any?> {
            val duration = playback.duration?.takeIf { it > 0 }
            return mapOf(
                "playing" to playback.playing,
                "buffering" to playback.buffering,
                "ended" to playback.ended,
                "position" to seconds(playback.position),
                "duration" to duration?.let(::seconds),
                "progress" to if (duration == null) 0.0 else ((playback.position / duration).coerceIn(0.0, 1.0) * 1000).roundToLong() / 1000.0,
                "elapsed" to clock(playback.position),
                "total" to duration?.let(::clock),
            )
        }

        /** Seconds to a tenth, so the state changes only as often as it is written. */
        private fun seconds(value: Double): Double = (value * 10).roundToLong() / 10.0

        /** Seconds as text: "m:ss", or "h:mm:ss" from an hour. */
        fun clock(value: Double): String {
            val total = value.coerceAtLeast(0.0).toLong()
            val h = total / 3600
            val m = total % 3600 / 60
            val s = total % 60
            fun two(n: Long) = n.toString().padStart(2, '0')
            return if (h > 0) "$h:${two(m)}:${two(s)}" else "$m:${two(s)}"
        }
    }
}

/** How a player is to start: everything it is told once, when it is made for its url. */
internal data class PlayerOptions(val autoplay: Boolean, val loop: Boolean, val muted: Boolean)

/** How a player for [node] starts: as its `play` says, if it says, or else as `autoplay` does. */
internal fun playerOptions(node: Map<*, *>): PlayerOptions =
    PlayerOptions(autoplay = (node["play"] as? Boolean) ?: (node["autoplay"] == true), loop = node["loop"] == true, muted = node["muted"] == true)

/** A player on this platform, which plays and is released when it is no longer drawn. */
internal interface Player : MediaController {
    fun release()
}

/** A player for [url], made on this platform, and released when it leaves the composition or the url changes. */
@Composable
internal expect fun rememberPlayer(url: String, options: PlayerOptions): Player

/** Where [player] draws its picture, with the platform's own controls if [controls], filling its box and cropping if [cover]. */
@Composable
internal expect fun PlayerSurface(player: Player, controls: Boolean, cover: Boolean, modifier: Modifier)

/** Whether this platform plays media; without it, a video shows its poster and a message. */
internal expect val playsMedia: Boolean

/** Draws a `video`. */
@Composable
internal fun Video(node: Map<*, *>) {
    val sized = node["height"] != null || node["aspect"] != null || node["fill"] == true || node["fill"] == "height"
    val modifier = (if (sized) node else node + ("aspect" to 16.0 / 9.0)).modifierFor()
    val url = node["url"]?.toString()
    if (url == null || !playsMedia) {
        Box(modifier) { Poster(node, null) }
        return
    }
    val player = Playing(node, url)
    var started by remember(player) { mutableStateOf(false) }
    LaunchedEffect(player) {
        while (!started) {
            val now = player.playback
            if (now.playing || now.position > 0) started = true
            delay(TICK)
        }
    }
    Box(modifier) {
        PlayerSurface(player, node["controls"] == true, node["fit"] == "cover", Modifier.fillMaxSize())
        if (!started && node["poster"] != null) Poster(node, player)
    }
}

/** A video's poster, over it until it first plays, or with a message where nothing plays. A tap plays it. */
@Composable
private fun Poster(node: Map<*, *>, player: Player?) {
    val poster = buildMap<String, Any?> {
        put("type", "image")
        put("url", node["poster"])
        put("fill", true)
        put("fit", "cover")
        put("placeholder", node["placeholder"] ?: "surface")
        put("alt", node["alt"])
    }
    Box(if (player != null) Modifier.fillMaxSize().clickable(onClick = { player.play() }, onLongClick = null) else Modifier.fillMaxSize()) {
        CompositionLocalProvider(LocalPending provides null, LocalCarried provides null, LocalSlot provides Slot.None) { ContentImage(poster) }
        if (player == null) CompositionLocalProvider(LocalPending provides null, LocalCarried provides null, LocalSlot provides Slot.InBox(this)) {
            Render(mapOf("type" to "text", "text" to (node["unsupported"] ?: "Video plays on Android and iOS"), "style" to "caption", "align" to "center", "padding" to "m", "background" to "scrim", "corners" to 8))
        }
    }
}

/** Draws an `audio`: plays with no picture, drawing its `children`, if any. */
@Composable
internal fun Audio(node: Map<*, *>) {
    val url = node["url"]?.toString()
    if (url != null && playsMedia) Playing(node, url)
    Box(node.modifierFor()) {
        CompositionLocalProvider(LocalSlot provides Slot.InBox(this), LocalPending provides null, LocalCarried provides null) { Render(node["children"]) }
    }
}

/**
 * The player for [node], playing [url]: registered by its `id` for actions to control, or by a name of its own without
 * one, so that every player pauses with the app; and reporting what it does at its `state` and as events, every [TICK]
 * while it is drawn, and once more when it goes.
 */
@Composable
private fun Playing(node: Map<*, *>, url: String): Player {
    val play = node["play"] as? Boolean
    val options = playerOptions(node)
    val player = rememberPlayer(url, options)
    if (play != null) LaunchedEffect(player, play) { if (play) player.play() else player.pause() }
    val spellbook = LocalSpellbook.current
    val emit = rememberEmit()
    val id = node["id"]?.toString()
    val name = id ?: remember(spellbook) { spellbook.media.unnamed() }
    val muted = options.muted
    LaunchedEffect(player, muted) { player.mute(muted) }
    val background = node["background"] == "play"
    DisposableEffect(name, player, background) {
        spellbook.media.register(name, player)
        spellbook.media.playsInBackground(name, background)
        onDispose {
            spellbook.media.unregister(name, player)
            spellbook.media.playsInBackground(name, false)
        }
    }
    val state = when (val s = node["state"]) {
        is String -> route(s)
        is List<*> -> s.filterNotNull()
        else -> null
    }
    val reporter = remember(player, id) {
        PlaybackReporter(
            state,
            mapOf("id" to id, "url" to url, "media" to node["type"]),
            write = { route, value -> spellbook.set(route, value) },
            emit = { event, properties -> emit(event, properties) },
        )
    }
    LaunchedEffect(reporter, state) {
        reporter.state = state
        while (true) {
            reporter.report(player.playback)
            delay(TICK)
        }
    }
    // Gone, it plays no more: said in the provider's scope, which outlives what is drawn.
    val scope = LocalActionScope.current
    DisposableEffect(reporter) { onDispose { scope?.launch { reporter.stop() } } }
    return player
}

/** How often a player's state is read, written and turned into events, in milliseconds. */
private const val TICK = 500L

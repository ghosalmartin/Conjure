package conjure

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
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
 * Players pause with the app, unless `"background": "play"`, and play on when it comes back. A video also waits while
 * none of it is on the screen, or while a sheet or a dialog is over it, and plays on when it is seen again, if it was
 * playing. Drawn again where it was, as when going back to its screen or scrolling back to it in a list, a player
 * starts where it got to.
 *
 * A video also takes `controls`, to show the platform's own; `fit`, "contain", the default, to show all of the picture,
 * or "cover", to fill its box and crop what is over; and `poster`, an image shown over it until it first plays; a tap
 * on the poster plays it. Without a height or an `aspect`, a video is 16:9. On desktop, without FFmpeg's native libraries,
 * nothing plays: the poster is shown, with a message, and actions do nothing.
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

/**
 * A player something can hold paused, for as long as anything holds it: the app in the background, or a video off the
 * screen or under a sheet. Let go, it goes back to what it was doing when first held; what it is asked meanwhile, to
 * play or to pause, changes that rather than the player.
 */
internal class Held(val player: MediaController) : MediaController {
    private val holds = mutableSetOf<Hold>()
    private var resume = false

    override val playback: Playback get() = player.playback

    fun hold(hold: Hold) {
        if (holds.isEmpty()) {
            resume = player.playback.playing
            if (resume) player.pause()
        }
        holds += hold
    }

    fun letGo(hold: Hold) {
        if (!holds.remove(hold) || holds.isNotEmpty()) return
        if (resume) player.play()
        resume = false
    }

    override fun play() { if (holds.isEmpty()) player.play() else resume = true }
    override fun pause() { if (holds.isEmpty()) player.pause() else resume = false }
    override fun toggle() { if (holds.isEmpty()) player.toggle() else resume = !resume }
    override fun seek(seconds: Double) = player.seek(seconds)
    override fun mute(muted: Boolean) = player.mute(muted)
}

/** What holds a player paused. */
internal enum class Hold { Background, Unseen }

/** The players drawn now, by `id`, for `media` steps to control. */
public class MediaControllers {
    private val players = MutableStateFlow<Map<String, Held>>(emptyMap())

    /** The player drawn with [id], if one is drawn now. */
    public operator fun get(id: String): MediaController? = players.value[id]

    /**
     * Makes [controller] the one actions reach by [id], until it is [unregister]ed. Drawn with the app in the
     * background, it waits for the foreground to start, unless it plays in the background.
     */
    public fun register(id: String, controller: MediaController) {
        val held = controller as? Held ?: Held(controller)
        if (background && id !in keepPlaying.value) held.hold(Hold.Background)
        players.update { it + (id to held) }
    }

    /** Forgets [controller], if it is still the one for [id]; a newer one with the same id stays. */
    public fun unregister(id: String, controller: MediaController): Unit =
        players.update { it[id].let { held -> if (held === controller || held?.player === controller) it - id else it } }

    private val keepPlaying = MutableStateFlow<Set<String>>(emptySet())
    private var background = false
    private var unnamed = 0

    /**
     * A name for a player drawn without an `id`, so it is registered all the same, and pauses with the app. No step
     * names it: it starts with a character content doesn't write.
     */
    internal fun unnamed(): String = "\u0000player${unnamed++}"

    /** Says the player with [id] plays on in the background, or not. */
    public fun playsInBackground(id: String, plays: Boolean) {
        keepPlaying.update { if (plays) it + id else it - id }
        if (background) players.value[id]?.let { if (plays) it.letGo(Hold.Background) else it.hold(Hold.Background) }
    }

    /** Pauses every player playing, except those that play in the background, until [resume]. */
    internal fun pause() {
        background = true
        for ((id, player) in players.value) if (id !in keepPlaying.value) player.hold(Hold.Background)
    }

    /** Plays again the players [pause] paused, that are still drawn. */
    internal fun resume() {
        background = false
        for (player in players.value.values) player.letGo(Hold.Background)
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

/** How a player is to start: everything it is told once, when it is made for its url, [start] in seconds included. */
internal data class PlayerOptions(val autoplay: Boolean, val loop: Boolean, val muted: Boolean, val start: Double = 0.0)

/** How a player for [node] starts: as its `play` says, if it says, or else as `autoplay` does. */
internal fun playerOptions(node: Map<*, *>): PlayerOptions =
    PlayerOptions(autoplay = (node["play"] as? Boolean) ?: (node["autoplay"] == true), loop = node["loop"] == true, muted = node["muted"] == true)

/** A player on this platform, which plays and is released when it is no longer drawn. */
internal interface Player : MediaController {
    fun release()
}

/** How this platform makes a player for a url: called when the player is first needed, on the main thread. */
@Composable
internal expect fun rememberPlayerMaker(): (url: String, options: PlayerOptions) -> Player

/**
 * A player made only once it is needed, by [make]: a video's when it is first seen, an audio's once it is drawn. Making
 * one opens what it plays and takes a decoder, which is slow, and a list draws videos ahead of those that show, more
 * of them the faster it is flung. Until it is made it keeps what it is asked, to play or pause, seek and mute, and is
 * made as it was last asked; it says it plays if it would.
 */
internal class LaterPlayer(private val options: PlayerOptions, private val make: (PlayerOptions) -> Player) : Player {
    /** The player, once made. */
    var made: Player? by mutableStateOf(null)
        private set

    @kotlin.concurrent.Volatile private var playing = options.autoplay
    @kotlin.concurrent.Volatile private var muted = options.muted
    @kotlin.concurrent.Volatile private var at = options.start
    @kotlin.concurrent.Volatile private var released = false

    /** Makes the player, if it isn't made and hasn't gone. */
    fun make() {
        if (made == null && !released) made = make(options.copy(autoplay = playing, muted = muted, start = at))
    }

    override val playback: Playback get() = made?.playback ?: Playback(playing = playing, position = at)

    override fun play() { made?.play() ?: run { playing = true } }
    override fun pause() { made?.pause() ?: run { playing = false } }
    override fun seek(seconds: Double) { made?.seek(seconds) ?: run { at = seconds } }
    override fun mute(muted: Boolean) { made?.mute(muted) ?: run { this.muted = muted } }

    override fun release() {
        released = true
        made?.release()
    }
}

/** A player for [url], made when it is first needed, and released when it leaves the composition or the url changes. */
@Composable
internal fun rememberPlayer(url: String, options: PlayerOptions): LaterPlayer {
    val make = rememberPlayerMaker()
    val player = remember(url, make) { LaterPlayer(options) { make(url, it) } }
    DisposableEffect(player) { onDispose { player.release() } }
    return player
}

/** Where [player] draws its picture, with the platform's own controls if [controls], filling its box and cropping if [cover]. */
@Composable
internal expect fun PlayerSurface(player: Player, controls: Boolean, cover: Boolean, modifier: Modifier)

/** Whether this platform plays media; without it, a video shows its poster and a message. Finding out may take a while. */
internal expect val playsMedia: Boolean

/** [playsMedia], if it is known already; null where finding out takes a while and nothing has yet, as on desktop. */
internal expect val playsMediaIfKnown: Boolean?

/**
 * [playsMedia], found out off the thread that draws, and null until it is: on desktop, loading FFmpeg's libraries takes
 * half a second or more the first time, which would otherwise freeze the screen the first video or audio is on.
 */
@Composable
private fun mediaPlays(): Boolean? =
    produceState(playsMediaIfKnown) { if (value == null) value = withContext(Dispatchers.Default) { playsMedia } }.value

/** Draws a `video`. */
@Composable
internal fun Video(node: Map<*, *>) {
    val sized = node["height"] != null || node["aspect"] != null || node["fill"] == true || node["fill"] == "height"
    val modifier = (if (sized) node else node + ("aspect" to 16.0 / 9.0)).modifierFor()
    val url = node["url"]?.toString()
    // Until it is known whether media plays here, the poster alone.
    val plays = mediaPlays()
    if (url == null || plays != true) {
        Box(modifier) { Poster(node, null, unsupported = plays != null) }
        return
    }
    val held = Playing(node, url, whenSeen = true)
    val player = held.player as LaterPlayer
    val made = player.made
    var started by remember(player) { mutableStateOf(false) }
    LaunchedEffect(made) {
        while (made != null && !started) {
            val now = made.playback
            if (now.playing || now.position > 0) started = true
            delay(TICK)
        }
    }
    // Off the screen, scrolled away, or under a sheet or a dialog, it waits, and plays on when it is seen again. Until
    // it is placed it is off the screen: a lazy list makes the next item before it shows it. Its player is made when
    // it is first seen, so one that never is, as a list flung past it, opens nothing.
    var onScreen by remember(held) { mutableStateOf(false) }
    // Placed with no size of its own along an axis, as one with a height alone in a list that runs sideways, it can
    // never be seen as it is: its player is made, as it was, for what it plays on to give it one where it can.
    var unsized by remember(held) { mutableStateOf(false) }
    val seen = onScreen && !LocalCovered.current
    LaunchedEffect(held, seen, unsized) {
        if (seen || unsized) player.make()
        if (seen) held.letGo(Hold.Unseen) else held.hold(Hold.Unseen)
    }
    Box(modifier.onGloballyPositioned {
        val shown = it.boundsInWindow()
        onScreen = shown.width > 0f && shown.height > 0f
        unsized = it.size.width == 0 || it.size.height == 0
    }) {
        // Until its player is made, something else fills its box: sized along one axis only, as by a height alone, the
        // box takes the rest from what is inside it, and one with nothing inside is never on the screen to be seen.
        if (made != null) PlayerSurface(made, node["controls"] == true, node["fit"] == "cover", Modifier.fillMaxSize())
        else Spacer(Modifier.fillMaxSize())
        if (!started && node["poster"] != null) Poster(node, held)
    }
}

/** A video's poster, over it until it first plays, or with a message where nothing plays, if [unsupported]. A tap plays it. */
@Composable
private fun Poster(node: Map<*, *>, player: MediaController?, unsupported: Boolean = false) {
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
        if (unsupported) CompositionLocalProvider(LocalPending provides null, LocalCarried provides null, LocalSlot provides Slot.InBox(this)) {
            Render(mapOf("type" to "text", "text" to (node["unsupported"] ?: "Video plays on Android and iOS"), "style" to "caption", "align" to "center", "padding" to "m", "background" to "scrim", "corners" to 8))
        }
    }
}

/** Draws an `audio`: plays with no picture, drawing its `children`, if any. */
@Composable
internal fun Audio(node: Map<*, *>) {
    val url = node["url"]?.toString()
    if (url != null && mediaPlays() == true) Playing(node, url, whenSeen = false)
    Box(node.modifierFor()) {
        CompositionLocalProvider(LocalSlot provides Slot.InBox(this), LocalPending provides null, LocalCarried provides null) { Render(node["children"]) }
    }
}

/**
 * The player for [node], playing [url]: registered by its `id` for actions to control, or by a name of its own without
 * one, so that every player pauses with the app; and reporting what it does at its `state` and as events, every [TICK]
 * while it is drawn, and once more when it goes. Drawn again where it was, as when going back to its screen or
 * scrolling back to it in a list, it starts from where it got to. Its player is made once it is drawn, after the frame
 * that draws it, or with [whenSeen], by whoever sees it.
 */
@Composable
private fun Playing(node: Map<*, *>, url: String, whenSeen: Boolean): Held {
    val play = node["play"] as? Boolean
    val at = rememberSaveable(url) { doubleArrayOf(0.0) }
    val options = playerOptions(node).copy(start = at[0])
    val player = rememberPlayer(url, options)
    val held = remember(player) { Held(player) }
    if (!whenSeen) LaunchedEffect(player) { player.make() }
    if (play != null) LaunchedEffect(held, play) { if (play) held.play() else held.pause() }
    val spellbook = LocalSpellbook.current
    val emit = rememberEmit()
    val id = node["id"]?.toString()
    val name = id ?: remember(spellbook) { spellbook.media.unnamed() }
    val muted = options.muted
    LaunchedEffect(player, muted) { player.mute(muted) }
    val background = node["background"] == "play"
    DisposableEffect(name, held, background) {
        spellbook.media.register(name, held)
        spellbook.media.playsInBackground(name, background)
        onDispose {
            spellbook.media.unregister(name, held)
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
            val now = player.playback
            reporter.report(now)
            at[0] = if (now.ended) 0.0 else now.position
            delay(TICK)
        }
    }
    // Gone, it plays no more: said in the provider's scope, which outlives what is drawn.
    val scope = LocalActionScope.current
    DisposableEffect(reporter) { onDispose { scope?.launch { reporter.stop() } } }
    return held
}

/** How often a player's state is read, written and turned into events, in milliseconds. */
private const val TICK = 500L

package conjure

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import spellbook.Compute
import spellbook.reactive.Reactive
import spellbook.reactive.Route
import spellbook.reactive.Source
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

class MediaTest {
    private class FakeStore(initial: Map<String, Any?>) : Source {
        val root = MutableStateFlow(initial)
        override fun stream(route: Route): Flow<Any?> = root.map { at(route) }
        fun at(route: Route): Any? = route.fold<Any, Any?>(root.value) { value, key -> (value as? Map<*, *>)?.get(key) }
        @Suppress("UNCHECKED_CAST")
        fun set(route: Route, value: Any?) {
            fun into(map: Map<String, Any?>, rest: Route): Map<String, Any?> {
                val key = rest.first().toString()
                return if (rest.size == 1) map + (key to value) else map + (key to into((map[key] as? Map<String, Any?>).orEmpty(), rest.drop(1)))
            }
            root.value = into(root.value, route)
        }
    }

    /** A player that only remembers what it was told. */
    private class FakePlayer : MediaController {
        val told = mutableListOf<String>()
        override var playback = Playback()
        override fun play() { told += "play"; playback = playback.copy(playing = true) }
        override fun pause() { told += "pause"; playback = playback.copy(playing = false) }
        override fun seek(seconds: Double) { told += "seek $seconds" }
        override fun mute(muted: Boolean) { told += if (muted) "mute" else "unmute" }
    }

    private fun spellbook(store: FakeStore, scope: kotlinx.coroutines.CoroutineScope) = Spellbook(
        Reactive(store, settle = 10.milliseconds, scope = scope),
        stored = { store.stream(it) },
        write = { route, value -> store.set(route, value) },
        scope = scope,
    )

    @Test
    fun `media steps reach the player drawn with their id, computed, and others do nothing`() = runTest {
        val store = FakeStore(mapOf("session" to mapOf("player" to "trailer", "at" to 42)))
        val book = spellbook(store, backgroundScope)
        val player = FakePlayer()
        book.media.register("trailer", player)
        book.perform(mapOf("do" to listOf(
            mapOf("media" to "play", "id" to mapOf(Compute.RETURNS to mapOf("from" to listOf("session", "player")))),
            mapOf("media" to "seek", "id" to "trailer", "to" to mapOf(Compute.RETURNS to mapOf("from" to listOf("session", "at")))),
            mapOf("media" to "toggle", "id" to "trailer"),
            mapOf("media" to "mute", "id" to "trailer"),
            mapOf("media" to "play", "id" to "nobody"),
            mapOf("media" to "rewind", "id" to "trailer"),
        )))
        assertEquals(listOf("play", "seek 42.0", "pause", "mute"), player.told)
    }

    @Test
    fun `going into the background pauses players and closes sockets, and coming back undoes it`() = runTest {
        val store = FakeStore(emptyMap())
        val book = spellbook(store, backgroundScope)
        val playing = FakePlayer().apply { play() }
        val stopped = FakePlayer()
        val music = FakePlayer().apply { play() }
        book.media.register("trailer", playing)
        book.media.register("teaser", stopped)
        book.media.register("music", music)
        book.media.playsInBackground("music", true)
        book.appState(foreground = false)
        assertEquals(false, book.reactive.connected)
        assertEquals(listOf("play", "pause"), playing.told)
        assertEquals(emptyList(), stopped.told)
        assertEquals(listOf("play"), music.told, "a player that plays in the background plays on")
        book.appState(foreground = true)
        assertEquals(true, book.reactive.connected)
        assertEquals(listOf("play", "pause", "play"), playing.told)
        assertEquals(emptyList(), stopped.told, "one that wasn't playing stays paused")
    }

    @Test
    fun `a held player waits, keeps what it is asked, and goes back to it when nothing holds it`() {
        val player = FakePlayer().apply { play() }
        val held = Held(player)
        held.hold(Hold.Unseen)
        held.hold(Hold.Background)
        assertEquals(listOf("play", "pause"), player.told)
        held.letGo(Hold.Unseen)
        assertEquals(listOf("play", "pause"), player.told, "still held by the background")
        held.pause()
        held.play()
        held.letGo(Hold.Background)
        assertEquals(listOf("play", "pause", "play"), player.told, "asked last to play, it plays")

        val paused = FakePlayer()
        val other = Held(paused)
        other.hold(Hold.Unseen)
        other.letGo(Hold.Unseen)
        other.letGo(Hold.Unseen)
        assertEquals(emptyList(), paused.told, "one that wasn't playing stays paused")
        other.hold(Hold.Unseen)
        other.toggle()
        other.letGo(Hold.Unseen)
        assertEquals(listOf("play"), paused.told, "toggled while held, it plays when let go")
    }

    @Test
    fun `a player drawn in the background waits for the foreground, unless it plays in the background`() = runTest {
        val book = spellbook(FakeStore(emptyMap()), backgroundScope)
        book.appState(foreground = true)
        book.appState(foreground = false)
        val video = FakePlayer().apply { play() }
        val music = FakePlayer().apply { play() }
        book.media.register("video", video)
        book.media.register("music", music)
        book.media.playsInBackground("music", true)
        assertEquals(listOf("play", "pause"), video.told)
        assertEquals(listOf("play", "pause", "play"), music.told)
        book.appState(foreground = true)
        assertEquals(listOf("play", "pause", "play"), video.told)
    }

    @Test
    fun `a player gone is forgotten, but not one that took its id since`() {
        val controllers = MediaControllers()
        val old = FakePlayer()
        val new = FakePlayer()
        controllers.register("a", old)
        controllers.register("a", new)
        controllers.unregister("a", old)
        controllers["a"]?.play()
        assertEquals(listOf("play"), new.told)
        assertEquals(emptyList(), old.told)
        controllers.unregister("a", new)
        assertNull(controllers["a"])
    }

    @Test
    fun `a player that goes says it stopped, once, and only if it was playing`() = runTest {
        val r = Recorded()
        val reporter = r.reporter()
        reporter.report(Playback(playing = true, position = 12.0, duration = 100.0))
        reporter.stop()
        reporter.stop()
        assertEquals(listOf("media.play", "media.pause"), r.names())
        assertEquals(false, (r.writes.last() as Map<*, *>)["playing"])
        assertEquals(12.0, (r.writes.last() as Map<*, *>)["position"])

        val idle = Recorded()
        idle.reporter().apply { report(Playback(position = 3.0)); stop() }
        assertEquals(emptyList<String>(), idle.names())
        assertEquals(1, idle.writes.size)
    }

    @Test
    fun `a new state route is written at once`() = runTest {
        val r = Recorded()
        val reporter = r.reporter()
        reporter.report(Playback(position = 3.0))
        reporter.state = listOf("session", "other")
        reporter.report(Playback(position = 3.0))
        assertEquals(listOf<List<Any>>(listOf("session", "media"), listOf("session", "other")), r.routes)
    }

    @Test
    fun `a player without an id is registered all the same, and pauses with the app`() = runTest {
        val book = spellbook(FakeStore(emptyMap()), backgroundScope)
        val first = book.media.unnamed()
        assertTrue(first != book.media.unnamed(), "each has its own name")
        val playing = FakePlayer().apply { play() }
        book.media.register(first, playing)
        book.appState(foreground = false)
        assertEquals(listOf("play", "pause"), playing.told)
    }

    private class Recorded {
        val events = mutableListOf<Pair<String, Map<String, Any?>>>()
        val writes = mutableListOf<Any?>()
        val routes = mutableListOf<List<Any>>()
        fun reporter(state: List<Any>? = listOf("session", "media")) = PlaybackReporter(
            state, mapOf("id" to "trailer"),
            write = { route, value -> writes += value; routes += route },
            emit = { event, properties -> events += event to properties },
        )
        fun names() = events.map { e -> e.first + (e.second["quartile"]?.let { " $it" } ?: "") }
    }

    @Test
    fun `playing through emits play, each quartile once, pause and ended`() = runTest {
        val r = Recorded()
        val reporter = r.reporter()
        reporter.report(Playback(duration = 100.0))
        reporter.report(Playback(playing = true, position = 10.0, duration = 100.0))
        reporter.report(Playback(playing = true, position = 30.0, duration = 100.0))
        reporter.report(Playback(playing = true, position = 31.0, duration = 100.0))
        reporter.report(Playback(playing = false, position = 60.0, duration = 100.0))
        reporter.report(Playback(playing = true, position = 80.0, duration = 100.0))
        reporter.report(Playback(playing = false, ended = true, position = 100.0, duration = 100.0))
        assertEquals(
            listOf("media.play", "media.progress 25", "media.pause", "media.progress 50", "media.play", "media.progress 75", "media.progress 100", "media.ended"),
            r.names(),
        )
        assertEquals("trailer", r.events.first().second["id"])
        assertEquals(30.0, r.events[1].second["position"])
    }

    @Test
    fun `a loop counts as an end, and the quartiles come again`() = runTest {
        val r = Recorded()
        val reporter = r.reporter()
        reporter.report(Playback(playing = true, position = 1.0, duration = 10.0))
        reporter.report(Playback(playing = true, position = 9.5, duration = 10.0))
        reporter.report(Playback(playing = true, position = 0.5, duration = 10.0))
        reporter.report(Playback(playing = true, position = 3.0, duration = 10.0))
        assertEquals(
            listOf("media.play", "media.progress 25", "media.progress 50", "media.progress 75", "media.progress 100", "media.ended", "media.progress 25"),
            r.names(),
        )
    }

    @Test
    fun `the state is written only when it changes, with text for content to show`() = runTest {
        val r = Recorded()
        val reporter = r.reporter()
        reporter.report(Playback(playing = true, position = 65.04, duration = 3725.0))
        reporter.report(Playback(playing = true, position = 65.03, duration = 3725.0))
        reporter.report(Playback(playing = false, position = 65.03, duration = 3725.0))
        assertEquals(2, r.writes.size)
        val written = r.writes.first() as Map<*, *>
        assertEquals(true, written["playing"])
        assertEquals(65.0, written["position"])
        assertEquals("1:05", written["elapsed"])
        assertEquals("1:02:05", written["total"])
        assertEquals(0.017, written["progress"])
    }

    @Test
    fun `without a duration there is no progress and no quartile`() = runTest {
        val r = Recorded()
        r.reporter(state = null).report(Playback(playing = true, position = 50.0))
        assertEquals(listOf("media.play"), r.names())
        assertEquals(emptyList(), r.writes)
        val values = PlaybackReporter.values(Playback(position = 5.0))
        assertEquals(0.0, values["progress"])
        assertNull(values["total"])
    }

    /** A platform's player, which remembers how it was made and what it was told. */
    private class MadePlayer(val options: PlayerOptions) : Player {
        val told = mutableListOf<String>()
        override val playback get() = Playback(playing = "play" in told, position = 42.0)
        override fun play() { told += "play" }
        override fun pause() { told += "pause" }
        override fun seek(seconds: Double) { told += "seek $seconds" }
        override fun mute(muted: Boolean) { told += if (muted) "mute" else "unmute" }
        override fun release() { told += "release" }
    }

    @Test
    fun `a player is made only when it is needed, as it was last asked, and never once it has gone`() {
        val made = mutableListOf<MadePlayer>()
        val later = LaterPlayer(PlayerOptions(autoplay = true, loop = true, muted = false)) { MadePlayer(it).also(made::add) }
        assertEquals(Playback(playing = true), later.playback, "it would play")

        // Held off the screen, as a video drawn ahead in a list is, then asked to go somewhere and to be quiet.
        val held = Held(later)
        held.hold(Hold.Unseen)
        later.seek(7.0)
        later.mute(true)
        assertEquals(emptyList(), made, "nothing is opened for a video nobody has seen")
        assertEquals(Playback(playing = false, position = 7.0), later.playback)

        // Seen: made as it was left, and let go, it plays, as it would have.
        later.make()
        held.letGo(Hold.Unseen)
        later.make()
        val player = made.single()
        assertEquals(PlayerOptions(autoplay = false, loop = true, muted = true, start = 7.0), player.options)
        assertEquals(player, later.made)
        assertEquals(listOf("play"), player.told)
        assertEquals(42.0, later.playback.position, "what it says is now the player's")
        later.pause()
        later.release()
        assertEquals(listOf("play", "pause", "release"), player.told)

        // Gone before it was seen, as when a list is flung past it: it is never made.
        val unseen = LaterPlayer(PlayerOptions(autoplay = true, loop = false, muted = false)) { MadePlayer(it).also(made::add) }
        unseen.release()
        unseen.make()
        assertEquals(1, made.size)
        assertNull(unseen.made)
    }

    @Test
    fun `a player starts as its play says, whatever autoplay says, and as autoplay does without one`() {
        assertEquals(false, playerOptions(mapOf("play" to false, "autoplay" to true)).autoplay)
        assertEquals(true, playerOptions(mapOf("play" to true)).autoplay)
        assertEquals(true, playerOptions(mapOf("autoplay" to true)).autoplay)
        assertEquals(PlayerOptions(autoplay = false, loop = true, muted = true), playerOptions(mapOf("loop" to true, "muted" to true)))
    }
}

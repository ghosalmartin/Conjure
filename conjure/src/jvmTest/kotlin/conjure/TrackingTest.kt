package conjure

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import spellbook.reactive.Reactive
import spellbook.reactive.Route
import spellbook.reactive.Source
import java.util.Collections
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Components appear once they have stayed on screen and disappear when they leave it, when a rule asks to know. */
@OptIn(ExperimentalComposeUiApi::class)
class TrackingTest {
    private class Store : Source {
        val root = MutableStateFlow<Map<String, Any?>>(emptyMap())
        override fun stream(route: Route): Flow<Any?> = root.map { at(route) }.distinctUntilChanged { a, b -> a === b }
        fun at(route: Route): Any? = route.fold<Any, Any?>(root.value) { value, key -> (value as? Map<*, *>)?.get(key) }

        @Suppress("UNCHECKED_CAST")
        @Synchronized
        fun set(route: Route, value: Any?) {
            fun into(map: Map<String, Any?>, rest: Route): Map<String, Any?> {
                val key = rest.first().toString()
                return if (rest.size == 1) map + (key to value) else map + (key to into((map[key] as? Map<String, Any?>).orEmpty(), rest.drop(1)))
            }
            root.value = into(root.value, route)
        }
    }

    private fun returns(keyword: String, spec: Any?) = mapOf("{returns}" to mapOf(keyword to spec))

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val store = Store()
    private val tracked = Collections.synchronizedList(ArrayList<Pair<String, Map<String, Any?>>>())
    private var scene: ImageComposeScene? = null
    private var time = 0L
    private val thread = Executors.newSingleThreadExecutor()
    private val dispatcher = thread.asCoroutineDispatcher()
    private fun <T> main(block: () -> T): T = thread.submit(Callable { block() }).get()

    @AfterTest
    fun close() { main { scene?.close() }; scope.cancel(); thread.shutdown() }

    /** A hundred rows 100 high, 8 of them showing, with [events] at `events`. */
    private fun draw(events: Map<String, Any?>) {
        store.set(listOf("events"), events)
        store.set(listOf("ux", "common", "entry"), returns("object", mapOf("type" to "text", "height" to 100, "fill" to "width", "text" to returns("item", listOf("title")))))
        val book = Spellbook(Reactive(store, scope = scope), { store.stream(it) }, { route, value -> store.set(route, value) },
            analytics = { event, properties -> tracked += event to properties }, scope = scope)
        val items = List(100) { mapOf("type" to "entry", "id" to "r$it", "title" to "Row $it") }
        main {
            scene = ImageComposeScene(400, 800, Density(1f), coroutineContext = dispatcher) {
                SpellbookProvider(book, "desktop", false) { Render(mapOf("type" to "list", "fill" to true, "items" to items)) }
            }
        }
    }

    private fun frames(count: Int, before: () -> Unit = {}) = repeat(count) {
        Thread.sleep(16); time += 16_000_000
        main { before(); scene!!.render(time) }
    }

    private fun ids(event: String) = tracked.toList().filter { it.first == event }.map { it.second["id"] }

    private val tracking = mapOf("on" to "component.*", "do" to mapOf("track" to returns("item", emptyList<String>())))

    /** Draws frames until [done], or for ten seconds. */
    private fun until(done: () -> Boolean, before: () -> Unit = {}) {
        val end = System.nanoTime() + 10_000_000_000
        while (!done() && System.nanoTime() < end) frames(1, before)
    }

    @Test
    fun `what shows appears once it has stayed, and disappears when it is scrolled away`() {
        val started = System.nanoTime()
        draw(mapOf("on" to listOf(tracking), "appear" to mapOf("visible" to 0.5, "after" to 800)))
        until({ ids("component.appear").size >= 8 })
        assertTrue(System.nanoTime() - started >= 800_000_000, "only once they had stayed 800 ms, as events.appear says")
        frames(10)
        assertEquals((0..7).map { "r$it" }, ids("component.appear").sortedBy { it.toString() }, "the eight rows that show, once each")
        assertEquals(emptyList(), ids("component.disappear"))

        // Scrolled well past them, and come to rest.
        frames(20) { scene!!.sendPointerEvent(PointerEventType.Scroll, Offset(200f, 400f), scrollDelta = Offset(0f, 30f), type = PointerType.Mouse) }
        until({ ids("component.appear").size >= 16 })
        frames(10)
        assertEquals((0..7).map { "r$it" }.toSet(), ids("component.disappear").toSet(), "all eight went")
        assertTrue(tracked.toList().filter { it.first == "component.disappear" }.all { (it.second["shownFor"] as Number).toLong() > 0 }, "each says how long it showed")
        val resting = ids("component.appear").drop(8)
        assertEquals(8, resting.size, "the rows it came to rest on appeared, and none it only passed: $resting")
        assertTrue(resting.none { it in (0..7).map { n -> "r$n" } })
    }

    @Test
    fun `nothing is watched unless a rule or a count asks for it`() {
        assertFalse(appearRule(null).watched)
        assertFalse(appearRule(mapOf("on" to listOf(mapOf("on" to "screen.shown")), "remember" to listOf("screen.shown"))).watched)
        assertTrue(appearRule(mapOf("on" to listOf(mapOf("on" to listOf("tap", "component.disappear"))))).watched)
        assertTrue(appearRule(mapOf("on" to listOf(mapOf("on" to "*")))).watched)
        assertTrue(appearRule(mapOf("remember" to "component.*")).watched)
        assertEquals(AppearRule(0.25f, 1000, watched = false), appearRule(mapOf("appear" to mapOf("visible" to 0.25, "after" to 1000))))
    }
}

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
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * A long list draws the elements on screen and a few more, never the whole of it: not when it is first drawn, when no
 * element has anything to draw yet, and not when it is flung faster than elements are made ready ahead.
 */
@OptIn(ExperimentalComposeUiApi::class)
class LazyListTest {
    private class Store : Source {
        val root = MutableStateFlow<Map<String, Any?>>(emptyMap())
        override fun stream(route: Route): Flow<Any?> = root.map { at(route) }.distinctUntilChanged { a, b -> a === b }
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

    private fun returns(keyword: String, spec: Any?) = mapOf("{returns}" to mapOf(keyword to spec))
    private fun item(vararg path: String) = returns("item", path.toList())
    private fun component(vararg values: Pair<String, Any?>) = returns("object", mapOf(*values))
    private fun list(vararg elements: Any?) = returns("list", elements.toList())

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val store = Store()
    private var scene: ImageComposeScene? = null
    private var time = 0L

    // One thread draws and runs what is drawn's effects, as an app's main thread does.
    private val thread = Executors.newSingleThreadExecutor()
    private val dispatcher = thread.asCoroutineDispatcher()
    private fun <T> main(block: () -> T): T = thread.submit(Callable { block() }).get()

    @AfterTest
    fun close() { main { scene?.close() }; scope.cancel(); thread.shutdown() }

    /**
     * Rows of five components, three deep, 64 high, so 13 show in 800: an entry holds an avatar, which holds a label,
     * and a title and a caption. With [reading], the entry's template reads the store, so it is streamed.
     */
    private fun draw(rows: Int, reading: Boolean) {
        store.set(listOf("accent"), "#336699")
        store.set(listOf("ux", "common", "entry"), component("type" to "row", "padding" to 12, "spacing" to 8, "fill" to "width", "children" to list(
            component("type" to "avatar", "label" to item("initial"), "color" to if (reading) mapOf("{returns}" to mapOf("from" to listOf("accent"))) else "#336699"),
            component("type" to "column", "children" to list(component("type" to "title", "text" to item("title")), component("type" to "caption", "text" to item("sub")))),
        )))
        store.set(listOf("ux", "common", "avatar"), component("type" to "box", "width" to 40, "height" to 40, "background" to item("color"), "corners" to 20, "children" to list(component("type" to "label", "text" to item("label")))))
        for (type in listOf("label", "title", "caption")) store.set(listOf("ux", "common", type), component("type" to "text", "text" to item("text")))
        val book = Spellbook(Reactive(store, scope = scope), { store.stream(it) }, { route, value -> store.set(route, value) }, scope = scope)
        val items = List(rows) { mapOf("type" to "entry", "id" to "r$it", "initial" to "${it % 10}", "title" to "Row $it", "sub" to "The subtitle of row $it") }
        main {
            scene = ImageComposeScene(400, 800, Density(1f), coroutineContext = dispatcher) {
                SpellbookProvider(book, "desktop", false) { Render(mapOf("type" to "list", "fill" to true, "items" to items)) }
            }
        }
    }

    /** Draws [count] frames, [before] each doing what it likes, and says the most components drawn at once. */
    private fun frames(count: Int, before: () -> Unit = {}): Int = (1..count).maxOf {
        Thread.sleep(16); time += 16_000_000
        main { before(); scene!!.render(time); Metrics.live }
    }

    private fun fling() = scene!!.sendPointerEvent(PointerEventType.Scroll, Offset(200f, 400f), scrollDelta = Offset(0f, 15f), type = PointerType.Mouse)

    private fun check(reading: Boolean) {
        val before = main { Metrics.live }
        draw(3000, reading)
        val first = frames(30) - before
        val settled = main { Metrics.live } - before
        // A row and a half a frame, faster than rows are made ready ahead.
        val flung = frames(90, ::fling) - before
        assertTrue(settled in 60..90, "13 rows of 5 components show, and one or two ready ahead: $settled")
        assertTrue(first <= 3 * settled, "first drawn, it draws what shows, not all 3000 rows: $first at once, $settled once settled")
        assertTrue(flung <= 3 * settled, "flung, it draws what shows, not every row after: $flung at once, $settled once settled")
    }

    @Test
    fun `rows that compute at once`() = check(reading = false)

    @Test
    fun `rows that read the store`() = check(reading = true)
}

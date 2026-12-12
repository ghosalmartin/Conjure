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
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

class EventsTest {
    private class Store(initial: Map<String, Any?>) : Source {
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

    private fun item(vararg path: String) = mapOf(Compute.RETURNS to mapOf("item" to path.toList()))

    private val tracked = mutableListOf<Pair<String, Map<String, Any?>>>()

    private fun spellbook(store: Store, scope: kotlinx.coroutines.CoroutineScope) = Spellbook(
        Reactive(store, settle = 10.milliseconds, scope = scope),
        stored = { store.stream(it) },
        write = { route, value -> store.set(route, value) },
        analytics = { event, properties -> tracked += event to properties },
    )

    /** A rule that tracks every event matching [on] under its own name, with all its values. */
    private fun forward(on: Any, condition: Any? = null): Map<String, Any?> = buildMap {
        put("on", on)
        if (condition != null) put("if", condition)
        put("do", mapOf("track" to item()))
    }

    @Test
    fun `rules match names, prefixes, lists and everything, and conditions choose`() = runTest {
        val store = Store(mapOf("events" to mapOf("on" to listOf(
            forward("screen.shown"),
            forward("component.*"),
            forward(listOf("app.start", "app.background")),
            forward("component.tap", condition = mapOf(Compute.RETURNS to mapOf("comparison" to mapOf("equal" to mapOf("first_operand" to item("id"), "second_operand" to "play"))))),
        ))))
        val book = spellbook(store, backgroundScope)
        book.emit("screen.shown", mapOf("screen" to "home"))
        book.emit("component.tap", mapOf("id" to "play"))
        book.emit("component.tap", mapOf("id" to "other"))
        book.emit("app.background")
        book.emit("nobody.listens")
        assertEquals(listOf("screen.shown", "component.tap", "component.tap", "component.tap", "app.background"), tracked.map { it.first })
    }

    @Test
    fun `every event carries the install, the session, its order, where it happened and the context`() = runTest {
        val store = Store(mapOf(
            "session" to mapOf("tab" to "home", "screen" to "detail", "with" to mapOf("id" to "i7"), "stack" to listOf(mapOf("screen" to "detail"))),
            "events" to mapOf("on" to listOf(forward("*")), "context" to mapOf("tier" to "gold")),
        ))
        val book = spellbook(store, backgroundScope).apply { device = mapOf("os" to "test 1", "appVersion" to "1.2.3") }
        book.emit("one")
        book.emit("two", mapOf("extra" to true))
        val (first, second) = tracked.map { it.second }
        val install = assertNotNull(first["install"])
        assertEquals(install, second["install"], "the install is the same from one event to the next")
        assertEquals(install, store.at(listOf("events", "install")), "and is kept in the store, where content can persist it")
        assertEquals(book.session, first["session"])
        assertEquals(listOf(1L, 2L), listOf(first["sequence"], second["sequence"]))
        assertEquals("detail", first["screen"])
        assertEquals(mapOf("id" to "i7"), first["with"])
        assertEquals("home", first["tab"])
        assertEquals(1, first["depth"])
        assertEquals("gold", first["tier"])
        assertEquals("test 1", first["os"])
        assertEquals("1.2.3", first["appVersion"])
        assertEquals(true, second["extra"])
        assertTrue((first["at"] as Long) > 0)
    }

    @Test
    fun `navigating emits navigate with the step and where from`() = runTest {
        val store = Store(mapOf(
            "session" to mapOf("tab" to "home", "screen" to "home", "stack" to emptyList<Any>()),
            "events" to mapOf("on" to listOf(forward("navigate"))),
        ))
        val book = spellbook(store, backgroundScope)
        book.perform(mapOf("push" to "detail"), null)
        book.perform(mapOf("back" to true), null)
        assertEquals(listOf("push" to "home", "back" to "detail"), tracked.map { it.second["step"] to it.second["from"] })
        assertEquals(listOf("detail", "home"), tracked.map { it.second["screen"] })
    }

    @Test
    fun `an event's action can emit, but not without end`() = runTest {
        val store = Store(mapOf("events" to mapOf("on" to listOf(
            forward("loop"),
            mapOf("on" to "loop", "do" to mapOf("push" to "again")),
            mapOf("on" to "navigate", "do" to mapOf("back" to true)),
        ))))
        store.set(listOf("session"), mapOf("tab" to "home", "screen" to "home", "stack" to emptyList<Any>()))
        spellbook(store, backgroundScope).emit("loop")
        assertEquals(1, tracked.size)
    }
}

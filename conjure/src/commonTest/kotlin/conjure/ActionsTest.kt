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
import kotlin.time.Duration.Companion.milliseconds

class ActionsTest {

    /** A store of one map, read and written at routes into it. */
    private class FakeStore(initial: Map<String, Any?>) : Source {
        val root = MutableStateFlow<Map<String, Any?>>(initial)

        override fun stream(route: Route): Flow<Any?> = root.map { at(it, route) }

        fun at(map: Any?, route: Route): Any? = route.fold(map) { value, key -> (value as? Map<*, *>)?.get(key) }

        fun set(route: Route, value: Any?) {
            fun into(map: Map<String, Any?>, rest: Route): Map<String, Any?> {
                val key = rest.first().toString()
                return if (rest.size == 1) map + (key to value) else map + (key to into((map[key] as? Map<String, Any?>).orEmpty(), rest.drop(1)))
            }
            root.value = into(root.value, route)
        }
    }

    private fun item(vararg path: String) = mapOf(Compute.RETURNS to mapOf("item" to path.toList()))
    private fun from(vararg path: String) = mapOf(Compute.RETURNS to mapOf("from" to path.toList()))

    private fun spellbook(store: FakeStore, events: MutableList<Pair<String, Map<String, Any?>>>, scope: kotlinx.coroutines.CoroutineScope) = Spellbook(
        Reactive(store, settle = 10.milliseconds, scope = scope),
        stored = { store.stream(it) },
        write = { route, value -> store.set(route, value) },
        analytics = { event, properties -> events += event to properties },
    )

    @Test
    fun `a track step computes its properties with item and reaches the sink`() = runTest {
        val store = FakeStore(mapOf("user" to mapOf("tier" to "basic")))
        val events = mutableListOf<Pair<String, Map<String, Any?>>>()
        val tile = mapOf("id" to "i7", "title" to "Low Tide", "context" to mapOf("rail" to "Trending"))
        spellbook(store, events, backgroundScope).perform(
            mapOf("do" to listOf(
                mapOf("track" to mapOf("event" to "tile_tap", "id" to item("id"), "rail" to item("context", "rail"), "tier" to from("user", "tier"))),
                mapOf("set" to "session.selected", "to" to item("id")),
            )),
            tile,
        )
        assertEquals(listOf("tile_tap" to mapOf<String, Any?>("id" to "i7", "rail" to "Trending", "tier" to "basic")), events)
        assertEquals("i7", store.at(store.root.value, listOf("session", "selected")))
    }

    @Test
    fun `an event that fails to compute is dropped but its action still happens`() = runTest {
        val store = FakeStore(emptyMap())
        val events = mutableListOf<Pair<String, Map<String, Any?>>>()
        spellbook(store, events, backgroundScope).perform(
            mapOf("do" to listOf(
                mapOf("track" to mapOf("event" to "broken", "id" to item("missing"))),
                mapOf("track" to mapOf("event" to "fine")),
                mapOf("set" to "session.selected", "to" to item("id")),
            )),
            mapOf("id" to "i1"),
        )
        assertEquals(listOf("fine" to emptyMap<String, Any?>()), events)
        assertEquals("i1", store.at(store.root.value, listOf("session", "selected")))
    }
}

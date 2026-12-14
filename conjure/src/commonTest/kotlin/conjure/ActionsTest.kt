package conjure

import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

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
        scope = scope,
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
    fun `a track step can name its event and give its properties at with, as emit does`() = runTest {
        val events = mutableListOf<Pair<String, Map<String, Any?>>>()
        spellbook(FakeStore(emptyMap()), events, backgroundScope).perform(
            mapOf("do" to listOf(
                mapOf("track" to "tile_tap", "with" to mapOf("id" to item("id"))),
                mapOf("track" to "bare"),
            )),
            mapOf("id" to "i7"),
        )
        assertEquals(listOf("tile_tap" to mapOf<String, Any?>("id" to "i7"), "bare" to emptyMap()), events)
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

    private fun session(store: FakeStore, key: String) = store.at(store.root.value, listOf("session", key))

    @Test
    fun `a push carries its arguments computed with item and back returns`() = runTest {
        val store = FakeStore(mapOf("session" to mapOf("tab" to "home", "stack" to emptyList<Any>())))
        val book = spellbook(store, mutableListOf(), backgroundScope)
        book.perform(mapOf("push" to "detail", "with" to mapOf("id" to item("id")), "transition" to "slideUp"), mapOf("id" to "i9"))
        assertEquals(listOf(mapOf("link" to "detail?id=i9", "screen" to "detail", "with" to mapOf("id" to "i9"), "transition" to "slideUp")), session(store, "stack"))
        assertEquals("detail", session(store, "screen"))
        assertEquals(mapOf("id" to "i9"), session(store, "with"))
        book.perform(mapOf("back" to true))
        assertEquals(emptyList<Any>(), session(store, "stack"))
        assertEquals("home", session(store, "screen"))
    }

    @Test
    fun `a sheet leaves the screen under it showing`() = runTest {
        val store = FakeStore(mapOf("session" to mapOf("tab" to "home", "stack" to emptyList<Any>())))
        val book = spellbook(store, mutableListOf(), backgroundScope)
        book.perform(mapOf("do" to listOf(mapOf("push" to "detail"), mapOf("push" to "share", "present" to "sheet"))))
        assertEquals("detail", session(store, "screen"))
        book.perform(mapOf("dismiss" to true))
        assertEquals(listOf(mapOf("link" to "detail", "screen" to "detail")), session(store, "stack"))
    }

    @Test
    fun `popTo root and tab trim the stack`() = runTest {
        val store = FakeStore(mapOf("session" to mapOf("tab" to "home", "stack" to emptyList<Any>())))
        val book = spellbook(store, mutableListOf(), backgroundScope)
        book.perform(mapOf("do" to listOf(mapOf("push" to "a"), mapOf("push" to "b"), mapOf("push" to "c"), mapOf("popTo" to "a"))))
        assertEquals(listOf(mapOf("link" to "a", "screen" to "a")), session(store, "stack"))
        book.perform(mapOf("do" to listOf(mapOf("push" to "b"), mapOf("root" to true))))
        assertEquals(emptyList<Any>(), session(store, "stack"))
        book.perform(mapOf("do" to listOf(mapOf("push" to "b"), mapOf("tab" to "search"))))
        assertEquals(emptyList<Any>(), session(store, "stack"))
        assertEquals("search", session(store, "screen"))
    }

    @Test
    fun `open matches a link against nav links`() = runTest {
        val store = FakeStore(mapOf(
            "session" to mapOf("tab" to "home", "stack" to emptyList<Any>()),
            "nav" to mapOf("links" to listOf(mapOf("path" to "detail/{id}", "screen" to "detail", "present" to "sheet"))),
        ))
        val book = spellbook(store, mutableListOf(), backgroundScope)
        book.perform(mapOf("open" to "conjure://detail/42?from=mail"))
        assertEquals(listOf(mapOf("link" to "detail/42?from=mail", "pattern" to "detail/{id}", "screen" to "detail", "with" to mapOf("from" to "mail", "id" to "42"), "present" to "sheet")), session(store, "stack"))
        book.perform(mapOf("open" to "nowhere/at/all"))
        assertEquals(1, (session(store, "stack") as List<*>).size)
    }

    @Test
    fun `add and remove change lists, counting by a key, and every change counts`() = runTest {
        val store = FakeStore(emptyMap())
        val book = spellbook(store, mutableListOf(), backgroundScope)
        fun basket() = store.at(store.root.value, listOf("basket")) as List<*>
        val tea = mapOf("id" to 1, "title" to "Tea", "price" to 3.5)
        val add = mapOf("add" to "basket", "value" to tea, "key" to "id", "count" to "quantity")
        book.perform(add)
        book.perform(add)
        book.perform(add + ("value" to mapOf("id" to 2, "title" to "Cake")))
        assertEquals(listOf(tea + ("quantity" to 2L), mapOf("id" to 2, "title" to "Cake", "quantity" to 1L)), basket())
        book.perform(add + ("by" to -1))
        assertEquals(1L, (basket()[0] as Map<*, *>)["quantity"])
        book.perform(add + ("by" to -1))
        assertEquals(listOf(2), basket().map { (it as Map<*, *>)["id"] }, "counted down to nothing, it goes")
        book.perform(mapOf("remove" to "basket", "key" to "id", "value" to 2))
        assertEquals(emptyList<Any?>(), basket())

        // Without a key, it adds; with a limit, the oldest go.
        repeat(4) { i -> book.perform(mapOf("add" to listOf("seen"), "value" to i, "at" to "start", "limit" to 3)) }
        assertEquals(listOf(3, 2, 1), store.at(store.root.value, listOf("seen")))
        book.perform(mapOf("remove" to "seen", "at" to 0))
        assertEquals(listOf(2, 1), store.at(store.root.value, listOf("seen")))

        // Many at once, none lost.
        coroutineScope { repeat(20) { launch { book.perform(add) } } }
        assertEquals(20L, (basket().single() as Map<*, *>)["quantity"])
    }

    @Test
    fun `a tap is the component's whose template passed its onTap on, and no one else's`() {
        val open = mapOf("open" to mapOf(Compute.RETURNS to mapOf("item" to listOf("link"))))
        val button = mapOf("type" to "button", "label" to "Play", "link" to "a", "onTap" to open)
        val surface = mapOf("type" to "surface", "onTap" to open)
        val box = mapOf("type" to "box", "onTap" to open)
        assertEquals(button, tapOwner(surface, button), "a component its template draws, passing the same onTap on")
        assertEquals(button, tapOwner(box, tapOwner(surface, button)), "and so on, to the primitive drawn")
        val chip = mapOf("type" to "chip", "link" to "b", "onTap" to open)
        assertEquals(chip, tapOwner(chip, null), "a chip inside a card with the same onTap is its own, the card's having been taken")
        assertEquals(box, tapOwner(box, mapOf("type" to "card", "onTap" to mapOf("open" to "c"))), "a different onTap is the primitive's own")
        assertEquals(null, tapOwner(mapOf("type" to "box"), button))
    }
}

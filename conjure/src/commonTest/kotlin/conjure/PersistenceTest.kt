package conjure

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import spellbook.reactive.Reactive
import spellbook.reactive.Route
import spellbook.reactive.Source
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

class PersistenceTest {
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

    private class Memory(var text: String? = null) : Storage {
        var writes = 0
        override suspend fun read() = text
        override suspend fun write(text: String) { this.text = text; writes++ }
    }

    private fun spellbook(store: Store, scope: kotlinx.coroutines.CoroutineScope) =
        Spellbook(Reactive(store, settle = 10.milliseconds, scope = scope), { store.stream(it) }, { route, value -> store.set(route, value) }, scope = scope)

    @Test
    fun `restore puts kept routes back over the store`() = runTest {
        val store = Store(mapOf("persist" to listOf("session.tab", "settings"), "session" to mapOf("tab" to "home"), "other" to 1, "gone" to "content's"))
        val memory = Memory("""{"session.tab": "search", "settings": {"accent": "#FF0000"}, "gone": "kept once"}""")
        Persistence(spellbook(store, backgroundScope), memory).restore()
        assertEquals("search", store.at(listOf("session", "tab")))
        assertEquals(mapOf("accent" to "#FF0000"), store.at(listOf("settings")))
        assertEquals(1, store.at(listOf("other")))
        assertEquals("content's", store.at(listOf("gone")), "a route content no longer persists isn't put back")
    }

    @Test
    fun `keep saves the persisted routes after they change and only those`() = runTest {
        val store = Store(mapOf("persist" to listOf("session"), "session" to mapOf("tab" to "home"), "secret" to "no"))
        val memory = Memory()
        val persistence = Persistence(spellbook(store, backgroundScope), memory, quiet = 50)
        persistence.keep(backgroundScope)
        delay(100)
        assertEquals(0, memory.writes, "nothing changed yet, so nothing is written")
        store.set(listOf("session", "tab"), "search")
        delay(10)
        store.set(listOf("session", "tab"), "profile")
        delay(200)
        assertEquals(1, memory.writes, "changes in quick succession are written once")
        val kept = parseJson(memory.text!!) as Map<*, *>
        assertEquals(mapOf("session" to mapOf("tab" to "profile")), kept)
        assertTrue("secret" !in kept)
    }

    @Test
    fun `routes kept in memory go to memory, not disk, and come back over disk in a new spellbook`() = runTest {
        val persist = listOf("settings", mapOf("route" to "forms", "in" to "memory"))
        val disk = Memory()
        val memory = MemoryStorage()
        val first = Store(mapOf("persist" to persist, "settings" to 1, "forms" to mapOf("name" to "")))
        Persistence(spellbook(first, backgroundScope), disk, quiet = 20, memory = memory).keep(backgroundScope)
        delay(50)
        first.set(listOf("forms", "name"), "Ada")
        first.set(listOf("settings"), 2)
        delay(100)
        assertEquals("{settings=2}", parseJson(disk.text!!).toString(), "the form isn't written to disk")
        assertEquals(mapOf("forms" to mapOf("name" to "Ada")), parseJson(memory.read()!!))

        // A new Spellbook, as after a rotation: both come back.
        val second = Store(mapOf("persist" to persist))
        Persistence(spellbook(second, backgroundScope), disk, memory = memory).restore()
        assertEquals("Ada", second.at(listOf("forms", "name")))
        assertEquals("2", second.at(listOf("settings")).toString())
    }

    @Test
    fun `going to the background writes what is waiting at once`() = runTest {
        val store = Store(mapOf("persist" to listOf("basket"), "basket" to emptyList<Any?>()))
        val disk = Memory()
        Persistence(spellbook(store, backgroundScope), disk, quiet = 60_000).keep(backgroundScope)
        delay(50)
        store.set(listOf("basket"), listOf("tea"))
        delay(50)
        assertEquals(0, disk.writes, "still waiting for things to go quiet")
        store.set(listOf("app", "state"), "background")
        delay(50)
        assertEquals(mapOf("basket" to listOf("tea")), parseJson(disk.text!!))
    }

    @Test
    fun `what fails to be written is written again`() = runTest {
        val store = Store(mapOf("persist" to listOf("basket"), "basket" to emptyList<Any?>()))
        var failing = true
        val disk = object : Storage {
            var text: String? = null
            var failures = 0
            override suspend fun read() = text
            override suspend fun write(text: String) {
                if (failing) failures++
                check(!failing) { "disk full" }
                this.text = text
            }
        }
        Persistence(spellbook(store, backgroundScope), disk, quiet = 60_000).keep(backgroundScope)
        delay(50)
        store.set(listOf("basket"), listOf("tea"))
        delay(50)
        store.set(listOf("app", "state"), "background")
        delay(50)
        assertTrue(disk.failures > 0, "the first write failed")
        failing = false
        store.set(listOf("app", "state"), "foreground")
        delay(50)
        store.set(listOf("app", "state"), "background")
        delay(50)
        assertEquals(mapOf("basket" to listOf("tea")), parseJson(disk.text!!))
    }
}

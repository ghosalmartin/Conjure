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
        Spellbook(Reactive(store, settle = 10.milliseconds, scope = scope), { store.stream(it) }, { route, value -> store.set(route, value) })

    @Test
    fun `restore puts kept routes back over the store`() = runTest {
        val store = Store(mapOf("session" to mapOf("tab" to "home"), "other" to 1))
        val memory = Memory("""{"session.tab": "search", "settings": {"accent": "#FF0000"}}""")
        Persistence(spellbook(store, backgroundScope), memory).restore()
        assertEquals("search", store.at(listOf("session", "tab")))
        assertEquals(mapOf("accent" to "#FF0000"), store.at(listOf("settings")))
        assertEquals(1, store.at(listOf("other")))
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
}

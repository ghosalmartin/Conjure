package conjure

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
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
        scope = scope,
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
        // Rules' actions run on their own, so they are given a moment.
        delay(100)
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
        delay(100)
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
        delay(100)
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
        delay(100)
        assertEquals(1, tracked.size)
    }

    @Test
    fun `remembered events are counted at events seen, before the rules see them`() = runTest {
        val store = Store(mapOf("events" to mapOf(
            "remember" to listOf("paywall.*"),
            "on" to listOf(forward("paywall.shown", condition = mapOf(Compute.RETURNS to mapOf("comparison" to mapOf("less" to mapOf(
                "first_operand" to mapOf(Compute.RETURNS to mapOf("from" to listOf("events", "seen", "paywall.shown", "times"))),
                "second_operand" to 3))))))
        )))
        val book = spellbook(store, backgroundScope)
        repeat(4) { book.emit("paywall.shown") }
        book.emit("other")
        delay(100)
        val seen = store.at(listOf("events", "seen")) as Map<*, *>
        assertEquals(setOf("paywall.shown"), seen.keys)
        assertEquals(4L, (seen["paywall.shown"] as Map<*, *>)["times"])
        assertEquals(2, tracked.size, "shown at most so often: while it had been seen fewer than 3 times")
    }

    @Test
    fun `an action waits for when, is dropped by discard, skips steps whose if is false, and emits`() = runTest {
        val store = Store(mapOf(
            "ready" to false, "cancel" to false,
            "events" to mapOf("on" to listOf(forward("hello"))),
        ))
        val book = spellbook(store, backgroundScope)
        val first = backgroundScope.launch {
            book.perform(mapOf("when" to mapOf(Compute.RETURNS to mapOf("from" to listOf("ready"))), "do" to listOf(
                mapOf("set" to "done", "to" to true),
                mapOf("if" to false, "set" to "skipped", "to" to true),
                mapOf("emit" to "hello", "with" to mapOf("n" to 1)),
            )), null)
        }
        val second = backgroundScope.launch {
            book.perform(mapOf(
                "when" to mapOf(Compute.RETURNS to mapOf("from" to listOf("ready"))),
                "discard" to mapOf(Compute.RETURNS to mapOf("from" to listOf("cancel"))),
                "do" to listOf(mapOf("set" to "never", "to" to true)),
            ), null)
        }
        kotlinx.coroutines.delay(100)
        assertEquals(null, store.at(listOf("done")), "nothing happens until it is ready")
        store.set(listOf("cancel"), true)
        kotlinx.coroutines.delay(100)
        assertTrue(second.isCompleted, "discarded")
        store.set(listOf("ready"), true)
        kotlinx.coroutines.delay(100)
        assertTrue(first.isCompleted)
        assertEquals(true, store.at(listOf("done")))
        assertEquals(null, store.at(listOf("skipped")))
        assertEquals(null, store.at(listOf("never")))
        assertEquals(listOf("hello" to 1), tracked.map { it.first to it.second["n"] })
    }

    @Test
    fun `events emitted at once are each counted and numbered`() = runTest {
        val store = Store(mapOf("events" to mapOf("remember" to listOf("tick"), "on" to listOf(forward("tick")))))
        val book = spellbook(store, backgroundScope)
        (1..20).map { launch { book.emit("tick") } }.forEach { it.join() }
        delay(100)
        assertEquals(20L, ((store.at(listOf("events", "seen", "tick")) as Map<*, *>)["times"]))
        assertEquals((1L..20L).toList(), tracked.map { it.second["sequence"] as Long }.sorted())
        assertEquals(1, tracked.map { it.second["install"] }.toSet().size, "one install, made once")
    }

    @Test
    fun `a rule that waits holds up neither its event, nor the rules after it, nor the next event`() = runTest {
        val store = Store(mapOf("never" to false, "events" to mapOf("on" to listOf(
            mapOf("on" to "link.opened", "do" to mapOf("when" to mapOf(Compute.RETURNS to mapOf("from" to listOf("never"))), "do" to listOf(mapOf("set" to "waited", "to" to true)))),
            forward("link.opened"),
        ))))
        val book = spellbook(store, backgroundScope)
        book.emit("link.opened", mapOf("n" to 1))
        book.emit("link.opened", mapOf("n" to 2))
        delay(100)
        assertEquals(listOf(1, 2), tracked.map { it.second["n"] })
        assertEquals(null, store.at(listOf("waited")))
    }

    @Test
    fun `rules that loop through the screen they show are held back and say so`() = runTest {
        val store = Store(mapOf(
            "session" to mapOf("tab" to "home", "screen" to "home", "stack" to emptyList<Any>()),
            "events" to mapOf("on" to listOf(mapOf("on" to "screen.shown", "do" to mapOf("push" to "again")), forward("error"))),
        ))
        val book = spellbook(store, backgroundScope)
        // As the navigator does: each change of the stack shows a screen, from an effect of its own, not from the rule.
        backgroundScope.launch {
            store.root.map { (it["session"] as Map<*, *>)["stack"] }.collect { launch { book.emit("screen.shown") } }
        }
        delay(5_000)
        val pushed = ((store.at(listOf("session", "stack"))) as List<*>).size
        assertTrue(pushed in 1..MAX_RULE_RUNS, "the loop stopped, after $pushed pushes")
        assertEquals(listOf("screen.shown"), tracked.filter { it.first == "error" }.map { it.second["looping"] }, "said once")
    }

    @Test
    fun `a burst of events whose rules only track is tracked in full`() = runTest {
        val store = Store(mapOf("events" to mapOf("on" to listOf(forward("component.appear")))))
        val book = spellbook(store, backgroundScope)
        repeat(MAX_RULE_RUNS * 2) { book.emit("component.appear", mapOf("n" to it)) }
        delay(100)
        assertEquals(MAX_RULE_RUNS * 2, tracked.count { it.first == "component.appear" })
        assertTrue(tracked.none { it.first == "error" })
    }
}

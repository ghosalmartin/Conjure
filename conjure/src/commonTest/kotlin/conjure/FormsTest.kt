package conjure

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import spellbook.Compute
import spellbook.reactive.Reactive
import spellbook.reactive.Route
import spellbook.reactive.Source
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

class FormsTest {

    /** A store of one map, read and written at routes into it. */
    private class FakeStore(initial: Map<String, Any?>) : Source {
        val root = MutableStateFlow<Map<String, Any?>>(initial)

        override fun stream(route: Route): Flow<Any?> = root.map { at(route) }

        fun at(route: Route): Any? = route.fold<Any, Any?>(root.value) { value, key -> (value as? Map<*, *>)?.get(key) }

        fun at(path: String): Any? = at(route(path))

        fun set(route: Route, value: Any?) {
            fun into(map: Map<String, Any?>, rest: Route): Map<String, Any?> {
                val key = rest.first().toString()
                @Suppress("UNCHECKED_CAST")
                return if (rest.size == 1) map + (key to value) else map + (key to into((map[key] as? Map<String, Any?>).orEmpty(), rest.drop(1)))
            }
            root.value = into(root.value, route)
        }
    }

    private fun spellbook(store: FakeStore, scope: CoroutineScope) = Spellbook(
        Reactive(store, settle = 10.milliseconds, scope = scope),
        stored = { store.stream(it) },
        write = { route, value -> store.set(route, value) },
        scope = scope,
    )

    private fun item(vararg path: String) = mapOf(Compute.RETURNS to mapOf("item" to path.toList()))
    private fun returns(keyword: String, spec: Any?) = mapOf(Compute.RETURNS to mapOf(keyword to spec))
    private fun compare(kind: String, first: Any?, second: Any?) = returns("comparison", mapOf(kind to mapOf("first_operand" to first, "second_operand" to second)))

    /** A sign-up form's rules, as content writes them. */
    private val rules = listOf(
        mapOf("field" to "email", "valid" to compare("matching", item("value"), "^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$"), "message" to "Enter an email address"),
        mapOf("field" to "password", "valid" to compare("greater", returns("count", mapOf("of" to item("value"))), 7), "message" to "At least 8 characters"),
        mapOf("field" to "confirm", "valid" to compare("equal", item("value"), item("values", "password")), "message" to "Passwords don't match"),
        mapOf("field" to "terms", "valid" to compare("equal", item("value"), true), "message" to "Accept the terms"),
    )

    @Test
    fun `rules give each field its first broken rule's message, and fail on missing values`() = runTest {
        val book = spellbook(FakeStore(emptyMap()), backgroundScope)
        assertEquals(
            mapOf("email" to "Enter an email address", "password" to "At least 8 characters", "terms" to "Accept the terms"),
            book.errors(rules, mapOf("email" to "nope", "password" to "short", "confirm" to "short")),
        )
        assertEquals(emptyMap(), book.errors(rules, mapOf("email" to "a@b.co", "password" to "longenough", "confirm" to "longenough", "terms" to true)))
        val twoRules = listOf(
            mapOf("field" to "name", "valid" to returns("exists", mapOf("value" to item("value"))), "message" to "Required"),
            mapOf("field" to "name", "valid" to false, "message" to "Never seen"),
        )
        assertEquals(mapOf("name" to "Required"), book.errors(twoRules, emptyMap<String, Any?>()))
    }

    @Test
    fun `a message can be an expression of the value`() = runTest {
        val book = spellbook(FakeStore(emptyMap()), backgroundScope)
        val rule = mapOf("field" to "age", "valid" to compare("greater", item("value"), 17), "message" to returns("list", listOf(item("value"), " is too young")))
        assertEquals(mapOf("age" to listOf(12, " is too young")), book.errors(listOf(rule), mapOf("age" to 12)))
    }

    @Test
    fun `a form starts with its values and keeps errors and valid as they change`() = runTest {
        val store = FakeStore(emptyMap())
        val book = spellbook(store, backgroundScope)
        val spec = FormSpec(rules, null, mapOf("terms" to false))
        book.forms.declare("signup", spec)
        book.start("signup", spec)
        assertEquals(mapOf("terms" to false), store.at("forms.signup.values"))
        assertEquals(false, store.at("forms.signup.valid"))
        assertEquals(setOf("email", "password", "confirm", "terms"), (store.at("forms.signup.errors") as Map<*, *>).keys)
        store.set(route("forms.signup.values"), mapOf("email" to "a@b.co", "password" to "longenough", "confirm" to "longenough", "terms" to true))
        assertTrue(book.validate("signup"))
        assertEquals(true, store.at("forms.signup.valid"))
        assertEquals(emptyMap<String, Any?>(), store.at("forms.signup.errors"))
    }

    @Test
    fun `a submit step that finds errors touches every field, focuses the first in error and doesn't submit`() = runTest {
        val store = FakeStore(emptyMap())
        val book = spellbook(store, backgroundScope)
        val spec = FormSpec(rules, mapOf("set" to "sent", "to" to true), null)
        book.forms.declare("signup", spec)
        book.start("signup", spec)
        val focus = mutableListOf<String?>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { book.forms.focus.toList(focus) }
        store.set(route("forms.signup.values.email"), "a@b.co")
        book.perform(mapOf("submit" to "signup"))
        assertNull(store.at("sent"))
        assertEquals(true, store.at("forms.signup.attempted"))
        assertEquals(mapOf("email" to true, "password" to true, "confirm" to true, "terms" to true), store.at("forms.signup.touched"))
        assertEquals(listOf(null, "password"), focus, "the keyboard goes, then the first field in error takes focus")
    }

    @Test
    fun `a valid submit does onSubmit with the values as item, then reset puts the form back`() = runTest {
        val store = FakeStore(emptyMap())
        val book = spellbook(store, backgroundScope)
        val onSubmit = mapOf("do" to listOf(mapOf("set" to "account.email", "to" to item("values", "email"))))
        val spec = FormSpec(rules, onSubmit, mapOf("terms" to false))
        book.forms.declare("signup", spec)
        book.start("signup", spec)
        store.set(route("forms.signup.values"), mapOf("email" to "a@b.co", "password" to "longenough", "confirm" to "longenough", "terms" to true))
        book.perform(mapOf("do" to listOf(mapOf("submit" to "signup"))))
        assertEquals("a@b.co", store.at("account.email"))
        assertEquals(true, store.at("forms.signup.submitted"))
        assertEquals(false, store.at("forms.signup.submitting"))
        book.perform(mapOf("reset" to "signup"))
        assertEquals(mapOf("terms" to false), store.at("forms.signup.values"))
        assertEquals(emptyMap<String, Any?>(), store.at("forms.signup.touched"))
        assertEquals(false, store.at("forms.signup.submitted"))
        assertEquals(false, store.at("forms.signup.valid"))
    }

    @Test
    fun `submitting a form that isn't drawn does nothing, and a form drawn again isn't forgotten by the last`() = runTest {
        val store = FakeStore(emptyMap())
        val book = spellbook(store, backgroundScope)
        book.perform(mapOf("submit" to "nowhere"))
        assertNull(store.at("forms.nowhere"))
        val first = FormSpec(emptyList(), null, null)
        val second = FormSpec(emptyList(), null, null)
        book.forms.declare("f", first)
        book.forms.declare("f", second)
        book.forms.forget("f", first)
        assertTrue(book.forms.spec("f") === second)
    }

    @Test
    fun `focus and blur steps ask fields for focus, and aren't navigation`() = runTest {
        val store = FakeStore(mapOf("session" to mapOf("tab" to "home", "stack" to emptyList<Any>())))
        val book = spellbook(store, backgroundScope)
        val focus = mutableListOf<String?>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { book.forms.focus.toList(focus) }
        book.perform(mapOf("do" to listOf(mapOf("focus" to "email"), mapOf("blur" to true))))
        assertEquals(listOf("email", null), focus)
        assertEquals(emptyList<Any>(), store.at("session.stack"))
    }

    @Test
    fun `echoes tell the store catching up from someone else changing it`() {
        val echoes = Echoes()
        echoes.wrote("a")
        echoes.wrote("ab")
        echoes.wrote("abc")
        assertTrue(echoes.echo("a"), "the store showing what was typed first")
        assertTrue(echoes.echo("abc"), "skipping one it never showed")
        assertFalse(echoes.echo("abc"), "nothing is pending: this is someone else's")
        echoes.wrote("x")
        assertFalse(echoes.echo("reset"))
        assertFalse(echoes.echo("x"), "what was pending before someone else's change is forgotten")
    }

    @Test
    fun `dates and times are kept as ISO strings`() {
        assertEquals("1970-01-01", isoDate(0))
        assertEquals("1969-12-31", isoDate(-1))
        assertEquals("2000-02-29", isoDate(11_016))
        assertEquals(11_016L, epochDay("2000-02-29"))
        assertEquals(-1L, epochDay("1969-12-31T23:00:00Z"))
        for (day in listOf(-700_000L, -1L, 0L, 59L, 19_000L, 2_932_896L)) assertEquals(day, epochDay(isoDate(day)))
        assertNull(epochDay("2001-02-29"))
        assertNull(epochDay("soon"))
        assertEquals("09:05", isoTime(9, 5))
        assertEquals(13 to 45, clock("13:45:30"))
        assertNull(clock("25:00"))
    }

    @Test
    fun `a slider snaps to its steps`() {
        assertEquals(20f, snapped(22.4f, 0f, 100f, 5f))
        assertEquals(0.3f, snapped(0.31f, 0f, 1f, 0.1f))
        assertEquals(100f, snapped(140f, 0f, 100f, null))
    }

    @Test
    fun `a form submits once at a time, and isn't left submitting when what submitted it is cancelled`() = runTest {
        val store = FakeStore(emptyMap())
        var orders = 0
        val book = Spellbook(
            Reactive(store, settle = 10.milliseconds, scope = backgroundScope),
            stored = { store.stream(it) },
            write = { route, value -> store.set(route, value) },
            steps = mapOf("order" to StepHandler { _, _ -> orders++ }),
            scope = backgroundScope,
        )
        val spec = FormSpec(emptyList(), mapOf("do" to listOf(mapOf("wait" to 200), mapOf("order" to true))), mapOf("item" to "tea"))
        book.forms.declare("checkout", spec)
        book.start("checkout", spec)
        val taps = (1..2).map { launch { book.perform(mapOf("submit" to "checkout")) } }
        taps.forEach { it.join() }
        assertEquals(1, orders, "two taps, one order")
        val cancelled = launch { book.perform(mapOf("submit" to "checkout")) }
        kotlinx.coroutines.delay(100)
        assertEquals(true, store.at("forms.checkout.submitting"))
        cancelled.cancel()
        cancelled.join()
        assertEquals(false, store.at("forms.checkout.submitting"))
        book.perform(mapOf("submit" to "checkout"))
        assertEquals(2, orders, "and it can be submitted again")
    }
}

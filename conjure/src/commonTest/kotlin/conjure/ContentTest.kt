package conjure

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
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
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

class ContentTest {

    private class FakeStore(initial: Map<String, Any?>) : Source {
        val root = MutableStateFlow<Map<String, Any?>>(initial)
        val changes = mutableListOf<Int>()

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
        override suspend fun read() = text
        override suspend fun write(text: String) { this.text = text }
    }

    private val everything = mapOf("on" to listOf(mapOf("on" to "content.*", "do" to mapOf("track" to mapOf(Compute.RETURNS to mapOf("item" to emptyList<Any>()))))))

    private fun spellbook(store: FakeStore, events: MutableList<Pair<String, Map<String, Any?>>>, scope: CoroutineScope) = Spellbook(
        Reactive(store, settle = 10.milliseconds, scope = scope),
        stored = { store.stream(it) },
        write = { route, value -> store.set(route, value) },
        analytics = { event, properties -> events += event to properties },
        writeAll = { updates -> store.changes += updates.size; for ((r, v) in updates) store.set(r, v) },
        scope = scope,
    )

    private val validator = ContentValidator(Compute.standard, setOf("text", "column", "card"))

    @Test
    fun `versions compare by their numbers`() {
        assertTrue(compareVersions("1.10.0", "1.9.3") > 0)
        assertTrue(compareVersions("1.4", "1.4.0") == 0)
        assertTrue(compareVersions("v2.0.0-beta", "2.0.1") < 0)
    }

    @Test
    fun `values with a type of their own and actions are not taken for components`() {
        val content = mapOf("ux.common.card" to mapOf(Compute.RETURNS to mapOf("object" to mapOf(
            "type" to "column",
            "swap" to mapOf("type" to "slide"),
            "gradient" to mapOf("type" to "radial", "colors" to listOf("a", "b")),
            "onTap" to mapOf("pay" to mapOf("items" to listOf(mapOf("label" to "Tea", "type" to "final")))),
            "children" to listOf(mapOf("type" to "text", "enter" to mapOf("type" to "fade"))),
        ))))
        assertEquals(emptyList(), validator.check(content))
        val wrong = mapOf("ux.common.card" to mapOf("type" to "column", "children" to listOf(mapOf("type" to "nothing"))))
        assertEquals(1, validator.check(wrong).size, "components are still checked where they can be")
    }

    @Test
    fun `the validator accepts good content and says where bad content is wrong`() {
        val good = mapOf("ux.common.card" to mapOf(Compute.RETURNS to mapOf("object" to mapOf(
            "type" to "column",
            "children" to listOf(mapOf("type" to "text", "text" to mapOf(Compute.RETURNS to mapOf("item" to listOf("title")), Compute.DEFAULT to ""))),
        ))))
        assertEquals(emptyList(), validator.check(good))
        val bad = mapOf(
            "ux.common.card" to mapOf("type" to "column", "children" to listOf(
                mapOf("type" to "txet"),
                mapOf("type" to "text", "text" to mapOf(Compute.RETURNS to mapOf("shout" to "hi"))),
                mapOf("type" to "text", "shape" to mapOf("type" to "rounded")),
            )),
            "themes.common" to mapOf("x" to mapOf(Compute.RETURNS to mapOf("item" to listOf("a"), "from" to listOf("b")))),
        )
        val problems = validator.check(bad)
        assertEquals(3, problems.size, problems.toString())
        assertTrue(problems[0].startsWith("ux.common.card.children[0]: no component \"txet\""))
        assertTrue(problems[1].startsWith("ux.common.card.children[1].text: unknown keyword \"shout\""))
        assertTrue(problems[2].startsWith("themes.common.x: {returns} names exactly one keyword"))
    }

    @Test
    fun `a delivery that passes is applied as one change and said to be`() = runTest {
        val store = FakeStore(mapOf("events" to everything, "ux" to mapOf("common" to mapOf("card" to mapOf("type" to "text")))))
        val events = mutableListOf<Pair<String, Map<String, Any?>>>()
        val book = spellbook(store, events, backgroundScope)
        val loader = ContentLoader(book, "1.0.0", emptyList())
        val applied = loader.apply(Delivery(mapOf(
            "content" to mapOf("version" to "2.0.0", "minimumApp" to "1.0"),
            "ux.common.home" to mapOf("type" to "card"),
            "themes.common.colors.accent" to "#FF0000",
        ), "remote"))
        assertTrue(applied)
        assertEquals(3, store.changes.first(), "every route in one change")
        assertEquals("#FF0000", store.at(listOf("themes", "common", "colors", "accent")))
        assertEquals("2.0.0", store.at(listOf("app", "content", "version")))
        assertEquals("remote", store.at(listOf("app", "content", "source")))
        delay(100)
        val event = events.single { it.first == "content.applied" }.second
        assertEquals(listOf("content", "themes.common.colors.accent", "ux.common.home"), event["routes"])
    }

    @Test
    fun `a delivery that fails a check is not applied at all`() = runTest {
        val store = FakeStore(mapOf("events" to everything, "themes" to mapOf("common" to mapOf("colors" to mapOf("accent" to "#00FF00")))))
        val events = mutableListOf<Pair<String, Map<String, Any?>>>()
        val book = spellbook(store, events, backgroundScope)
        val loader = ContentLoader(book, "1.0.0", emptyList())
        assertFalse(loader.apply(Delivery(mapOf("themes.common.colors.accent" to "#FF0000", "ux.common.home" to mapOf("type" to "nothing")), "remote")))
        assertEquals("#00FF00", store.at(listOf("themes", "common", "colors", "accent")), "nothing of it applied")
        delay(100)
        val rejected = events.single { it.first == "content.rejected" }.second
        assertTrue((rejected["reasons"] as List<*>).single().toString().contains("no component \"nothing\""))

        assertFalse(loader.apply(Delivery(mapOf("content.minimumApp" to "1.2.0", "themes.common.colors.accent" to "#FF0000"), "remote")))
        assertEquals("#00FF00", store.at(listOf("themes", "common", "colors", "accent")))
        assertEquals(listOf("Needs app 1.2.0 or later; this is 1.0.0"), store.at(listOf("app", "content", "rejected", "reasons")))
    }

    @Test
    fun `sources layer the remote over the bundle and keep the last good`() = runTest {
        val store = FakeStore(emptyMap())
        val book = spellbook(store, mutableListOf(), backgroundScope)
        val cache = Memory()
        var answer: (ContentRequest) -> ContentResponse = { ContentResponse(200, """{"greeting": "remote", "content": {"version": "2"}}""", "e1") }
        val requests = mutableListOf<ContentRequest>()
        val remote = HttpContent("https://example.com/content.json", cache) { requests += it; answer(it) }
        val bundle = BundledContent(mapOf("greeting" to "\"bundled\"", "farewell" to "\"bye\""))
        assertEquals(listOf(true, true), ContentLoader(book, "1.0.0", listOf(bundle, remote)).load())
        assertEquals("remote", store.at(listOf("greeting")))
        assertEquals("bye", store.at(listOf("farewell")), "what the server doesn't deliver stays as bundled")
        assertNull(requests.single().etag)

        // Not modified: the cached content, asked for with its ETag.
        answer = { ContentResponse(304, null, "e1") }
        store.set(listOf("greeting"), "bundled")
        ContentLoader(book, "1.0.0", listOf(remote)).load()
        assertEquals("e1", requests.last().etag)
        assertEquals("remote", store.at(listOf("greeting")))

        // A bad delivery is rejected, and the last good one applied in its place, rather than leaving the bundle.
        answer = { ContentResponse(200, """{"ux.common.x": {"type": "nothing"}}""", "e2") }
        store.set(listOf("greeting"), "bundled")
        assertEquals(listOf(true), ContentLoader(book, "1.0.0", listOf(remote)).load())
        assertEquals("remote", store.at(listOf("greeting")))
        assertEquals("cache", store.at(listOf("app", "content", "source")))
        assertEquals("remote", (store.at(listOf("app", "content", "rejected")) as Map<*, *>)["source"])
        // Nor is it kept, so the last good one is what comes next, when the server can't be reached.
        answer = { error("offline") }
        store.set(listOf("greeting"), "bundled")
        assertEquals(listOf(true), ContentLoader(book, "1.0.0", listOf(remote)).load())
        assertEquals("remote", store.at(listOf("greeting")))
        assertEquals("cache", store.at(listOf("app", "content", "source")))
    }
}

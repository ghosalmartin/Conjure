package conjure

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import spellbook.reactive.Reactive
import spellbook.reactive.Route
import spellbook.reactive.Source
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.milliseconds

/** The gallery's content, as bundled: it passes the checks delivered content must pass, and its links go where they say. */
class GalleryContentTest {
    private val files = File("../gallery/content").listFiles { f -> f.extension == "json" }.orEmpty().associate { it.nameWithoutExtension to it.readText() }

    @Test
    fun `the gallery's content passes validation`() {
        val values = files.mapValues { parseJson(it.value) }
        val templates = values.keys.mapNotNull { k -> route(k).takeIf { it.size == 3 && it[0] == "ux" }?.get(2)?.toString() }
        val problems = ContentValidator(Reactive(Source { emptyFlow() }).vocabulary, builtInPrimitiveTypes + templates).check(values)
        assertEquals(emptyList(), problems, problems.joinToString("\n"))
    }

    private class Store : Source {
        val root = MutableStateFlow<Map<String, Any?>>(mapOf("session" to mapOf("tab" to "type")))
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

    @Test
    fun `the gallery's links open its screens`() = runTest {
        val store = Store()
        val book = Spellbook(Reactive(store, settle = 10.milliseconds, scope = backgroundScope), { store.stream(it) }, { r, v -> store.set(r, v) }, scope = backgroundScope)
        assertEquals(listOf(true), ContentLoader(book, "0.1.0", listOf(BundledContent(files))).load(), "the bundle passes its own checks")
        assertEquals("1.0.0", store.at(listOf("app", "content", "version")))
        fun session(key: String) = store.at(listOf("session", key))

        book.perform(mapOf("open" to "tab/navigate"))
        book.perform(mapOf("open" to "page/Slide%20up", "with" to mapOf("how" to "slideUp")))
        assertEquals(mapOf("title" to "Slide up", "how" to "slideUp"), session("with"))
        book.perform(mapOf("open" to "sheet"))
        assertEquals("page", session("screen"), "the sheet is over the page")
        book.open("conjure://colour/pink", LinkSource.EXTERNAL)
        assertEquals("colours", session("tab"))
        assertEquals("swatch", session("screen"))
        book.perform(mapOf("back" to true))
        assertEquals("colours", session("screen"))
        book.perform(mapOf("open" to "secret"))
        assertEquals(mapOf("title" to "Locked", "how" to "a guard"), session("with"))
        book.perform(mapOf("open" to "platform"))
        assertEquals("platform", session("screen"), "a screen with no pattern is its own link")
        book.perform(mapOf("open" to "nowhere/at/all"))
        assertEquals(mapOf("link" to "nowhere/at/all"), session("with"))
    }
}

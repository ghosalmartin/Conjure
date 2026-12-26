package conjure

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import spellbook.reactive.Reactive
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertTrue

/** What a component computed to is kept for when it is drawn again once it goes, not every time it computes. */
@OptIn(ExperimentalComposeUiApi::class)
class RecentUseTest {
    /** A component's values that count how often they are hashed, as keeping what it computed to hashes them. */
    private class Counted(private val held: Map<String, Any?>) : Map<String, Any?> by held {
        var hashed = 0
        override fun hashCode(): Int { hashed++; return held.hashCode() }
        override fun equals(other: Any?): Boolean = held == other
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var scene: ImageComposeScene? = null
    private val thread = Executors.newSingleThreadExecutor()
    private fun <T> main(block: () -> T): T = thread.submit(Callable { block() }).get()

    @AfterTest
    fun close() { main { scene?.close() }; scope.cancel(); thread.shutdown() }

    @Test
    fun `a component that computes again and again keeps what it computed to once, when it goes`() {
        val count = MutableStateFlow(0)
        // A counter's template reads the count from the store, so it computes again whenever the count changes.
        val template = mapOf("{returns}" to mapOf("object" to mapOf("type" to "text", "text" to mapOf("{returns}" to mapOf("from" to listOf("count"))))))
        val source = { route: List<Any> -> count.map { if (route == listOf("count")) it else if (route == listOf("ux", "common", "counter")) template else null } }
        val book = Spellbook(Reactive(source, scope = scope), source, { _, _ -> }, scope = scope)
        val node = Counted(mapOf("type" to "counter"))
        val shown = mutableStateOf(true)
        val computed = Metrics.computes
        main {
            scene = ImageComposeScene(100, 100, Density(1f), coroutineContext = thread.asCoroutineDispatcher()) {
                SpellbookProvider(book, "desktop", false) { if (shown.value) Render(node) }
            }
        }
        var time = 0L
        fun frames(n: Int) = repeat(n) { Thread.sleep(16); time += 16_000_000; main { scene!!.render(time) } }
        frames(10)
        repeat(20) { count.value++; frames(4) }
        assertTrue(Metrics.computes - computed >= 5, "it computed again as the count changed: ${Metrics.computes - computed} times")
        val drawn = node.hashed
        assertTrue(drawn <= 2, "its values are hashed to look for what it last computed to, not each time it computes: $drawn times")

        shown.value = false
        frames(3)
        assertTrue(node.hashed - drawn in 1..2, "and again only to keep what it computed to, as it goes: ${node.hashed - drawn} times")
    }

    @Test
    fun `a component given other values that never answer keeps nothing for them`() {
        val drawn = java.util.Collections.synchronizedList(ArrayList<String>())
        // A card shows its name, and reads the route it is given: "tick" answers, "slow" never does.
        val template = mapOf("{returns}" to mapOf("object" to mapOf(
            "type" to "probe",
            "text" to mapOf("{returns}" to mapOf("item" to listOf("name"))),
            "tick" to mapOf("{returns}" to mapOf("from" to mapOf("{returns}" to mapOf("item" to listOf("at"))))),
        )))
        val never = kotlinx.coroutines.flow.flow<Any?> { kotlinx.coroutines.awaitCancellation() }
        val source = { route: List<Any> ->
            when (route) {
                listOf("slow") -> never
                listOf("tick") -> MutableStateFlow<Any?>(1)
                listOf("ux", "common", "card") -> MutableStateFlow<Any?>(template)
                else -> MutableStateFlow<Any?>(null)
            }
        }
        val book = Spellbook(Reactive(source, scope = scope), source, { _, _ -> }, scope = scope,
            primitives = mapOf("probe" to Primitive { drawn += node["text"].toString(); androidx.compose.foundation.layout.Box(modifier) }))
        val b = mapOf("type" to "card", "name" to "B", "at" to listOf("tick"))
        val c = mapOf("type" to "card", "name" to "C", "at" to listOf("slow"))
        val shown = mutableStateOf<Any?>(b)
        main {
            scene = ImageComposeScene(100, 100, Density(1f), coroutineContext = thread.asCoroutineDispatcher()) {
                SpellbookProvider(book, "desktop", false) { Render(shown.value) }
            }
        }
        var time = 0L
        fun frames(n: Int) = repeat(n) { Thread.sleep(16); time += 16_000_000; main { scene!!.render(time) } }
        frames(20)
        assertTrue("B" in drawn, "B is drawn: $drawn")

        // Given C's values, which never answer, it goes on drawing what B computed to; then it goes.
        shown.value = c
        frames(20)
        shown.value = null
        frames(5)
        drawn.clear()

        // C drawn anew has nothing of its own to draw, and B is as it was.
        shown.value = c
        frames(20)
        assertTrue(drawn.isEmpty(), "nothing B computed to was kept as C's: $drawn")
        shown.value = null
        frames(5)
        shown.value = b
        frames(1)
        assertTrue(drawn.toList() == listOf("B"), "what B computed to was kept as B's, and drawn at once: $drawn")
    }
}

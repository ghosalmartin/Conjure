package conjure

import androidx.compose.ui.geometry.Offset
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import spellbook.reactive.Reactive
import spellbook.reactive.Route
import spellbook.reactive.Source
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

class GesturesTest {

    @Test
    fun `a swipe goes the way it moved furthest, past the threshold or flung`() {
        assertEquals("Left", swipeDirection(-80f, 10f, 0f, 0f, 56f))
        assertEquals("Down", swipeDirection(5f, 70f, 0f, 0f, 56f))
        assertNull(swipeDirection(30f, 0f, 100f, 0f, 56f), "too short and too slow")
        assertEquals("Right", swipeDirection(20f, 0f, 1200f, 0f, 56f), "a fling counts")
        assertNull(swipeDirection(20f, 0f, -1200f, 0f, 56f), "a fling against the drag doesn't")
        assertEquals("Up", swipeDirection(0f, -60f, 0f, 2000f, 56f), "past the threshold, the drag decides")
    }

    @Test
    fun `a draggable settles on the snap point nearest where it would come to rest`() {
        val points = snapPoints(listOf(0, 100, 200), "horizontal")
        assertEquals(listOf(Offset(0f, 0f), Offset(100f, 0f), Offset(200f, 0f)), points)
        assertEquals(1, nearest(points, Offset(60f, 0f), Offset.Zero))
        assertEquals(2, nearest(points, Offset(60f, 0f), Offset(1200f, 0f)), "a fling carries it further")
        assertEquals(-1, nearest(emptyList(), Offset.Zero, Offset.Zero))
        assertEquals(listOf(Offset(0f, 40f)), snapPoints(listOf(40), "vertical"))
        assertEquals(listOf(Offset(10f, 20f)), snapPoints(listOf(listOf(10, 20)), "both"))
        assertEquals(Offset(3f, 4f), position(mapOf("x" to 3, "y" to 4, "index" to 1), "both"))
        assertEquals(Offset(0f, 7f), position(7, "vertical"))
    }

    private class Store : Source {
        val root = MutableStateFlow<Map<String, Any?>>(emptyMap())
        override fun stream(route: Route): Flow<Any?> = root.map { r -> route.fold<Any, Any?>(r) { v, k -> (v as? Map<*, *>)?.get(k) } }
        fun set(route: Route, value: Any?) {
            root.value = root.value + (route.joinToString(".") to value)
        }
    }

    @Test
    fun `a haptic step reaches the app's haptics and a wait step waits`() = runTest {
        val store = Store()
        val felt = mutableListOf<Pair<String, Long>>()
        val spellbook = Spellbook(Reactive(store, settle = 10.milliseconds, scope = backgroundScope), { store.stream(it) }, { r, v -> store.set(r, v) }, scope = backgroundScope)
        spellbook.haptics = Haptics { felt += it to currentTime }
        spellbook.perform(mapOf("do" to listOf(mapOf("haptic" to "light"), mapOf("wait" to 500), mapOf("haptic" to "success"), mapOf("set" to "done", "to" to true))))
        assertEquals(listOf("light", "success"), felt.map { it.first })
        assertTrue(felt[1].second - felt[0].second >= 500, "the second comes after the wait")
        assertEquals(true, store.root.value["done"])
    }
}

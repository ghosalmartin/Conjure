package conjure

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AnimationTest {
    @Test
    fun `trim draws part of a path, held to the whole of it`() {
        assertNull(trimRange(null), "without trim, all of it")
        assertEquals(0f to 0.25f, trimRange(0.25))
        assertEquals(0.25f to 0.75f, trimRange(listOf(0.25, 0.75)))
        assertEquals(0f to 1f, trimRange(3))
        assertEquals(0.5f to 1f, trimRange(listOf(0.5)))
    }
}

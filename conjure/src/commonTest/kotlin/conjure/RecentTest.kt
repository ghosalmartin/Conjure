package conjure

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class RecentTest {
    private val template = mapOf("type" to "text")

    @Test
    fun `gives back what a component last computed to, by its type and values`() {
        val recent = Recent<String>(10)
        recent.put("card", mapOf("id" to 1), template, "one")
        recent.put("card", mapOf("id" to 2), template, "two")
        assertEquals("one", recent.get("card", mapOf("id" to 1), template))
        assertEquals("two", recent.get("card", mapOf("id" to 2), template))
        assertNull(recent.get("tile", mapOf("id" to 1), template))
        recent.put("card", mapOf("id" to 1), template, "one again")
        assertEquals("one again", recent.get("card", mapOf("id" to 1), template))
    }

    @Test
    fun `not once its template has changed`() {
        val recent = Recent<String>(10)
        recent.put("card", mapOf("id" to 1), template, "one")
        assertNull(recent.get("card", mapOf("id" to 1), mapOf("type" to "text")))
    }

    @Test
    fun `keeps the most recently used`() {
        val recent = Recent<String>(2)
        recent.put("card", 1, template, "one")
        recent.put("card", 2, template, "two")
        recent.get("card", 1, template)
        recent.put("card", 3, template, "three")
        assertEquals("one", recent.get("card", 1, template))
        assertNull(recent.get("card", 2, template))
        assertEquals("three", recent.get("card", 3, template))
    }
}

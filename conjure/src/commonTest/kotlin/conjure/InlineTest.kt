package conjure

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class InlineTest {
    private val look = Look(mapOf("components" to mapOf("section" to mapOf("inline" to mapOf("padding" to mapOf("horizontal" to "gutter"), "spacing" to "m")))))

    @Test
    fun `an inline component gives up its children to the list, spaced as it spaced them`() {
        val items = listOf(
            mapOf("type" to "header"),
            mapOf("type" to "section", "id" to "s", "title" to "Posters", "theme" to "dark", "analytics" to mapOf("rail" to "Posters"),
                "children" to listOf(mapOf("type" to "poster", "id" to 1), listOf(mapOf("type" to "poster", "id" to 2)))),
            mapOf("type" to "footer", "sticky" to true),
        )
        val laid = inlined(items, look, emptyList(), "xl")
        assertEquals("xl", laid.spaced)
        val out = laid.items.map { it as Map<*, *> }
        assertEquals(listOf("header", "box", "box", "box", "box"), out.map { it["type"] })
        // The section, without its children, then each child, each in a box with the section's padding and spacing.
        val head = (out[1]["children"] as List<*>).single() as Map<*, *>
        assertEquals(mapOf("type" to "section", "id" to "s", "title" to "Posters", "theme" to "dark", "analytics" to mapOf("rail" to "Posters"), "inline" to false), head, "the component keeps its own id")
        assertEquals("s", listKey(out[1]))
        assertEquals(mapOf("horizontal" to "gutter", "top" to "m"), out[2]["padding"])
        assertEquals(1, out[2]["id"])
        assertEquals("s/1", listKey(out[2]), "a child is known by the component's id and its own")
        assertEquals("poster", out[2]["recycle"])
        assertEquals("dark", out[2]["theme"], "a child keeps the component's theme")
        assertEquals(mapOf("type" to "section", "id" to "s", "index" to 1, "analytics" to mapOf("rail" to "Posters")), out[2][INLINED_FROM], "and is drawn as though inside it")
        assertEquals("s/2", listKey(out[3]), "nested lists of children are flattened")
        assertEquals(mapOf("top" to "xl"), out[4]["padding"], "everything else is spaced as the list spaces it")
        assertEquals(true, out[4]["sticky"], "and keeps what the list reads of it")
        assertNull(out[4][INLINED_FROM])
    }

    @Test
    fun `without inline components a list is left as it is`() {
        val items = listOf(mapOf("type" to "header"), mapOf("type" to "card", "children" to listOf(mapOf("type" to "text"))))
        val laid = inlined(items, look, emptyList(), "xl")
        assertNull(laid.spaced)
        assertEquals(items, laid.items)
        val own = listOf(mapOf("type" to "card", "inline" to true, "children" to listOf(mapOf("type" to "text"))))
        assertEquals(2, inlined(own, look, emptyList(), null).items.size, "a component can say it is inline itself")
    }
}

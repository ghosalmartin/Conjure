package conjure

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ListsTest {

    @Test
    fun `a list's place says which way it last scrolled`() {
        val first = report(null, 0, 0, back = false, forward = true)
        assertEquals(ScrollReport(0, 0, atTop = true, atEnd = false, direction = "none"), first)
        val down = report(first, 0, 40, back = true, forward = true)
        assertEquals("forward", down.direction)
        assertFalse(down.atTop)
        val further = report(down, 2, 10, back = true, forward = true)
        assertEquals("forward", further.direction)
        val up = report(further, 1, 300, back = true, forward = true)
        assertEquals("backward", up.direction)
        assertEquals("backward", report(up, 1, 300, back = true, forward = true).direction, "standing still keeps the last direction")
        assertTrue(report(up, 9, 0, back = true, forward = false).atEnd)
    }

    @Test
    fun `leaving the top, reaching the end and turning round are written at once`() {
        val top = report(null, 0, 0, back = false, forward = true)
        assertTrue(top.urgent(null))
        val moved = report(top, 0, 5, back = true, forward = true)
        assertTrue(moved.urgent(top), "it left the top")
        val more = report(moved, 0, 9, back = true, forward = true)
        assertFalse(more.urgent(moved), "only further along: it can wait")
        assertEquals(mapOf("index" to 0, "offset" to 4.5, "atTop" to false, "atEnd" to false, "direction" to "forward"), more.values(2f))
    }

    @Test
    fun `a pager says the page it settled on, at once when it changes`() {
        val resting = report(null, 0, 0, back = false, forward = true, settled = 0)
        val halfway = report(resting, 1, -40, back = true, forward = true, settled = 0)
        val landed = report(halfway, 1, -10, back = true, forward = true, settled = 1)
        assertFalse(report(landed, 1, -5, back = true, forward = true, settled = 1).urgent(landed), "only further along: it can wait")
        assertTrue(landed.urgent(report(halfway, 1, -20, back = true, forward = true, settled = 0)), "a new page settled on")
        assertEquals(1, landed.values(1f)["settled"])
        assertFalse("settled" in report(null, 0, 0, back = false, forward = true).values(1f), "a list doesn't say it")
    }

    @Test
    fun `the end is near within the threshold`() {
        assertFalse(nearEnd(5, 20, 3))
        assertTrue(nearEnd(16, 20, 3))
        assertFalse(nearEnd(-1, 0, 3), "an empty list has no end to reach")
    }

    @Test
    fun `a scroll step goes to an index kept in range, or to either end`() {
        assertEquals(3, scrollIndex(3, 10))
        assertEquals(9, scrollIndex(40, 10))
        assertEquals(0, scrollIndex(-2, 10))
        assertEquals(9, scrollIndex("end", 10))
        assertEquals(0, scrollIndex("start", 10))
        assertEquals(null, scrollIndex("middle", 10))
        assertEquals(null, scrollIndex(1, 0), "an empty list has nowhere to go")
    }
}

package conjure

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AccessibilityTest {

    @Test
    fun `a11y says what a screen reader does, its label falling back to the primitive's own`() {
        val a = Accessible.of(mapOf("label" to "Play", "a11y" to mapOf("hint" to "start the film", "role" to "button", "live" to "polite", "selected" to true, "stateDescription" to "2 of 5")))
        assertEquals("Play", a.label)
        assertEquals("start the film", a.hint)
        assertEquals("button", a.role)
        assertEquals("polite", a.live)
        assertEquals(true, a.selected)
        assertEquals("2 of 5", a.state)
        assertEquals("Own", Accessible.of(mapOf("label" to "Play", "a11y" to mapOf("label" to "Own"))).label)
        assertEquals("Part one", Accessible.of(mapOf("label" to listOf("Part ", "one"))).label, "a label in parts is joined")
    }

    @Test
    fun `a primitive that says nothing gets no semantics, and a heading role is a heading`() {
        assertFalse(Accessible.of(mapOf("type" to "box")).says)
        assertNull(Accessible.of(mapOf("label" to "  ")).label, "a blank label says nothing")
        assertTrue(Accessible.of(mapOf("a11y" to mapOf("role" to "heading"))).heading)
        assertTrue(Accessible.of(mapOf("a11y" to mapOf("hidden" to true))).hidden)
    }

    @Test
    fun `the system theme follows dark mode through themes system`() {
        val themes = Themes(mapOf("system" to mapOf("dark" to "midnight", "light" to "light")), "android")
        assertEquals("midnight", themes.named("system", dark = true))
        assertEquals("light", themes.named("system", dark = false))
        assertEquals("sunset", themes.named("sunset", dark = true), "any other name is itself")
        assertNull(themes.named(null, dark = true))
        assertNull(Themes(emptyMap<Any, Any>(), "ios").named("system", dark = true), "without themes.system, the platform's own")
    }
}

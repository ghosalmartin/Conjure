package conjure

import kotlin.test.Test
import kotlin.test.assertEquals

class ThemesTest {
    private val all = mapOf(
        "common" to mapOf("colors" to mapOf("text" to "#000000", "accent" to "#0000FF"), "spacing" to mapOf("m" to 12)),
        "android" to mapOf("colors" to mapOf("accent" to "#00FF00")),
        "dark" to mapOf("colors" to mapOf("text" to "#FFFFFF", "surface" to "#111111")),
        "midnight" to mapOf("extends" to "dark", "colors" to mapOf("surface" to "#000000")),
        "loop" to mapOf("extends" to "loop", "colors" to mapOf("text" to "#123456")),
        "overrides" to mapOf("colors" to mapOf("accent" to "#FF00FF")),
    )

    @Test
    fun `a theme goes over the platform's, after those it extends, and overrides over all`() {
        val themes = Themes(all, "android")
        assertEquals(mapOf("text" to "#000000", "accent" to "#FF00FF"), themes.theme(null)["colors"])
        assertEquals(mapOf("text" to "#FFFFFF", "accent" to "#FF00FF", "surface" to "#000000"), themes.theme("midnight")["colors"])
        assertEquals(mapOf("m" to 12), themes.theme("midnight")["spacing"], "what a theme doesn't say comes from below")
        assertEquals("#123456", (themes.theme("loop")["colors"] as Map<*, *>)["text"], "a theme extending itself stops")
        assertEquals("#000000", (themes.theme("missing")["colors"] as Map<*, *>)["text"])
    }

    @Test
    fun `component styles apply by selector, longer selectors winning and own values over all`() {
        val look = Look(mapOf("components" to mapOf(
            "button" to mapOf("variant" to "primary", "size" to "medium"),
            "hero button" to mapOf("variant" to "inverse"),
            "card hero button" to mapOf("size" to "large"),
            "rail" to mapOf("spacing" to "s"),
        )))
        val inHero = listOf(mapOf("type" to "screen"), mapOf("type" to "card"), mapOf("type" to "section"), mapOf("type" to "hero"))
        assertEquals(mapOf("variant" to "inverse", "size" to "large", "type" to "button"), look.styled("button", mapOf("type" to "button"), inHero))
        assertEquals(mapOf("variant" to "primary", "size" to "medium", "type" to "button"), look.styled("button", mapOf("type" to "button"), emptyList()))
        assertEquals("ghost", look.styled("button", mapOf("type" to "button", "variant" to "ghost"), inHero)["variant"])
        val notInOrder = listOf(mapOf("type" to "hero"), mapOf("type" to "card"))
        assertEquals("inverse", look.styled("button", mapOf("type" to "button"), notInOrder)["variant"])
        assertEquals("medium", look.styled("button", mapOf("type" to "button"), notInOrder)["size"], "card hero needs card outside hero")
        assertEquals(listOf(emptyList(), listOf("hero"), listOf("card", "hero")), look.styles.getValue("button").map { it.ancestors }, "read once, by type, shorter first")
        assertEquals(mapOf("type" to "text"), look.styled("text", mapOf("type" to "text"), inHero), "a type no selector ends in is left as it is")
    }

    @Test
    fun `a weight under 100 is a share of the row and leaves the style's boldness alone`() {
        val look = Look(mapOf("typography" to mapOf("title" to mapOf("size" to 20, "weight" to 700))))
        assertEquals(700, look.textValues(mapOf("style" to "title", "weight" to 1))["weight"])
        assertEquals(300, look.textValues(mapOf("style" to "title", "weight" to 300))["weight"])
    }

    @Test
    fun `a family the app names is used, and the generic ones still are`() {
        val brand = androidx.compose.ui.text.font.FontFamily.Cursive
        val look = Themes(mapOf("common" to mapOf("typography" to mapOf("title" to mapOf("family" to "brand")))), "android", mapOf("brand" to brand)).look(null)
        assertEquals(brand, look.textStyle(look.textValues(mapOf("style" to "title"))).fontFamily)
        assertEquals(androidx.compose.ui.text.font.FontFamily.Serif, look.textStyle(mapOf("family" to "serif")).fontFamily)
        assertEquals(androidx.compose.ui.text.font.FontFamily.Default, look.textStyle(mapOf("family" to "unknown")).fontFamily)
    }
}

package conjure

import kotlinx.coroutines.flow.emptyFlow
import spellbook.reactive.Reactive
import spellbook.reactive.Source
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/** The gallery's content, as bundled, passes the checks a delivery must pass before it is applied. */
class GalleryContentTest {
    @Test
    fun `the gallery's content passes validation`() {
        val files = File("../gallery/content").listFiles { f -> f.extension == "json" }.orEmpty()
        val values = files.associate { it.nameWithoutExtension to parseJson(it.readText()) }
        val templates = values.keys.mapNotNull { k -> route(k).takeIf { it.size == 3 && it[0] == "ux" }?.get(2)?.toString() }
        val problems = ContentValidator(Reactive(Source { emptyFlow() }).vocabulary, builtInPrimitiveTypes + templates).check(values)
        assertEquals(emptyList(), problems, problems.joinToString("\n"))
    }
}

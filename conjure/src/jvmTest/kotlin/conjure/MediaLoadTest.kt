package conjure

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import spellbook.reactive.Reactive
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/** On desktop, a video is drawn before FFmpeg has loaded, as its poster, and plays once it has. */
@OptIn(ExperimentalComposeUiApi::class)
class MediaLoadTest {
    private var scene: ImageComposeScene? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val book = Spellbook(Reactive({ MutableStateFlow(null) }, scope = scope), { MutableStateFlow(null) }, { _, _ -> }, scope = scope)

    @AfterTest
    fun close() { scene?.close(); scope.cancel() }

    @Test
    fun `a video has its player once FFmpeg has loaded`() {
        scene = ImageComposeScene(200, 200, Density(1f)) {
            SpellbookProvider(book, "desktop", false) { Video(mapOf("type" to "video", "id" to "clip", "url" to "missing-${System.nanoTime()}.mp4", "fill" to true)) }
        }
        var time = 0L
        val end = System.currentTimeMillis() + 30_000
        while (book.media["clip"] == null && System.currentTimeMillis() < end) {
            Thread.sleep(16); time += 16_000_000
            scene!!.render(time)
            // Whatever is drawn before it is known whether media plays is drawn without a player.
            if (playsMediaIfKnown == null) assertEquals(null, book.media["clip"])
        }
        assertEquals(true, playsMediaIfKnown, "FFmpeg loaded, off the thread that draws")
        assertNotNull(book.media["clip"], "and the video has its player")
    }

    @Test
    fun `a video sized along one axis alone is seen, and has its player made`() {
        fun made(id: String) = ((book.media[id] as? Held)?.player as? LaterPlayer)?.made != null
        // Neither has a width of its own, a poster or an aspect: its box is as wide as what is inside it.
        scene = ImageComposeScene(400, 800, Density(1f)) {
            SpellbookProvider(book, "desktop", false) {
                Render(mapOf("type" to "column", "fill" to true, "children" to listOf(
                    mapOf("type" to "row", "children" to listOf(mapOf("type" to "video", "id" to "high", "url" to "missing-${System.nanoTime()}.mp4", "height" to 200))),
                    mapOf("type" to "row", "height" to 200, "children" to listOf(mapOf("type" to "video", "id" to "filling", "url" to "missing-${System.nanoTime()}.mp4", "fill" to "height"))),
                    mapOf("type" to "list", "direction" to "row", "height" to 200, "items" to listOf(mapOf("type" to "video", "id" to "sideways", "url" to "missing-${System.nanoTime()}.mp4", "height" to 200))),
                )))
            }
        }
        var time = 0L
        val end = System.currentTimeMillis() + 30_000
        while (!(made("high") && made("filling") && made("sideways")) && System.currentTimeMillis() < end) {
            Thread.sleep(16); time += 16_000_000
            scene!!.render(time)
        }
        assertEquals(true to true, made("high") to made("filling"), "one with a height alone, and one that fills the height")
        assertEquals(true, made("sideways"), "one with a height alone in a list that runs sideways, with no width to be seen by")
    }
}

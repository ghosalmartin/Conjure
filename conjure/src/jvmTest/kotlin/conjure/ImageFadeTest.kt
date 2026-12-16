package conjure

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.asImage
import coil3.decode.DataSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.request.Options
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.Color
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import spellbook.reactive.Reactive
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertTrue

/** A picture fades in once downloaded, and shows at once when it was already on the device. */
@OptIn(ExperimentalComposeUiApi::class)
class ImageFadeTest {
    private var scene: ImageComposeScene? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val book = Spellbook(Reactive({ MutableStateFlow(null) }, scope = scope), { MutableStateFlow(null) }, { _, _ -> }, scope = scope)

    @AfterTest
    fun close() { scene?.close(); scope.cancel(); loader = null }

    /** The alpha of the middle of the picture, frame by frame, as one from [source] loads. */
    private fun alphas(source: DataSource): List<Int> {
        loader = ImageLoader.Builder(PlatformContext.INSTANCE)
            .components { add(Fetcher.Factory<coil3.Uri> { _, _, _ -> Fetcher { red(source) } }) }
            .memoryCache(null).diskCache(null).build()
        scene = ImageComposeScene(100, 100, Density(1f)) {
            SpellbookProvider(book, "desktop", false) { ContentImage(mapOf("type" to "image", "url" to "test://picture", "fill" to true, "crossfade" to 400)) }
        }
        var time = 0L
        return List(60) {
            Thread.sleep(16); time += 16_000_000
            val pixels = Bitmap.makeFromImage(scene!!.render(time))
            Color.getA(pixels.getColor(50, 50))
        }
    }

    private fun red(source: DataSource): FetchResult {
        val bitmap = Bitmap().apply { allocN32Pixels(10, 10) }
        Canvas(bitmap).clear(Color.RED)
        return ImageFetchResult(bitmap.asImage(), false, source)
    }

    @Test
    fun `one from the disk shows at once`() {
        val seen = alphas(DataSource.DISK)
        assertTrue(seen.last() == 255, "it shows: $seen")
        assertTrue(seen.all { it == 0 || it == 255 }, "nothing in between, as a fade would be: $seen")
    }

    @Test
    fun `one downloaded fades in`() {
        val seen = alphas(DataSource.NETWORK)
        assertTrue(seen.last() == 255, "it shows: $seen")
        assertTrue(seen.any { it in 1..254 }, "it fades: $seen")
    }
}

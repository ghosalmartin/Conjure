package conjure

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter
import coil3.compose.LocalPlatformContext
import coil3.decode.DataSource
import coil3.memory.MemoryCache
import coil3.network.ktor3.KtorNetworkFetcherFactory
import coil3.request.ImageRequest
import kotlinx.coroutines.delay

/*
 * The `image` primitive draws a picture from `url`: https, a file, or anything else the platform's loader takes. Or
 * `resource`, the name of a picture the app bundles, given in [LocalImageResources]. It takes:
 *
 * - `fit`: "cover" (the default), "contain", "fill", "fitWidth", "fitHeight" or "none";
 * - `placeholder`: a colour token or a gradient, shown behind it until it loads, and around it when it doesn't fill;
 * - `thumbnail`: the url of a small version, shown blurred while the full one loads;
 * - `crossfade`: milliseconds to fade it in over the placeholder once downloaded, or true for 200; one already on the
 *   device shows at once, so that pictures don't fade in again each time they scroll back into view;
 * - `blur`: a radius in dp, to blur it (on Android, from Android 12);
 * - `tint`: a colour to draw it in, as for an icon;
 * - `alt`: what it shows, for accessibility; without one, it is decoration and screen readers skip it;
 * - `error`: a component drawn over it if it fails to load.
 *
 * And every value every primitive takes; give it a size, such as a `width` and an `aspect`, for the placeholder to show
 * before the picture's own size is known. Pictures are kept in memory and on disk, so each is fetched once.
 */

/**
 * Pictures the app bundles, by name, for an `image`'s `resource`: from Compose resources, the platform's own, or
 * drawn in code.
 */
public val LocalImageResources: androidx.compose.runtime.ProvidableCompositionLocal<Map<String, @Composable () -> Painter>> =
    staticCompositionLocalOf { emptyMap() }

/** Draws an `image`. */
@Composable
internal fun ContentImage(node: Map<*, *>) {
    val look = LocalLook.current
    val fit = fit(node["fit"])
    val tint = look.colour(node["tint"])?.let { ColorFilter.tint(it) }
    val alt = node["alt"]?.toString()
    val blur = look.dp(node["blur"])?.takeIf { it.value > 0 }
    val placeholder = look.gradient(node["placeholder"]) ?: look.colour(node["placeholder"])?.let(::SolidColor)
    val picture = if (blur != null) Modifier.blur(blur) else Modifier
    // The box takes the image's size, and passes it on to the picture as its least, so a picture fills what it is given.
    Box(node.modifierFor(), propagateMinConstraints = true) {
        if (placeholder != null) Box(Modifier.matchParentSize().background(placeholder))
        val resource = node["resource"]?.toString()?.let { LocalImageResources.current[it] }
        if (resource != null) {
            Image(resource(), alt, picture, contentScale = fit, colorFilter = tint)
            return@Box
        }
        val url = node["url"]?.toString()
        var state by remember(url) { mutableStateOf<AsyncImagePainter.State>(AsyncImagePainter.State.Empty) }
        val context = LocalPlatformContext.current
        val loader = imageLoader(context)
        val fade = when (val c = node["crossfade"]) {
            true -> 200
            is Number -> c.toInt()
            else -> 0
        }
        val thumbnail = node["thumbnail"]?.toString()
        // The thumbnail stays until the full picture has faded in over it.
        var showThumbnail by remember(url, thumbnail) { mutableStateOf(thumbnail != null) }
        val loaded = state is AsyncImagePainter.State.Success
        LaunchedEffect(loaded, fade) {
            if (!loaded) return@LaunchedEffect
            delay(fade.toLong())
            showThumbnail = false
        }
        if (showThumbnail && thumbnail != null) {
            AsyncImage(thumbnail, null, loader, Modifier.matchParentSize().blur(THUMBNAIL_BLUR), contentScale = fit, colorFilter = tint)
        }
        val request = remember(url, fade, context) { ImageRequest.Builder(context).data(url).build() }
        // A picture fades in only once it has been downloaded: one already on the device, in memory or on the disk,
        // shows at once, rather than fading in each time a list scrolls it back into view.
        var fading by remember(url) { mutableStateOf<Animatable<Float, AnimationVector1D>?>(null) }
        LaunchedEffect(fading) { fading?.animateTo(1f, tween(fade, easing = LinearEasing)) }
        AsyncImage(request, alt, loader, picture.graphicsLayer { alpha = fading?.value ?: 1f }, onState = {
            if (fade > 0 && it is AsyncImagePainter.State.Success && it.result.dataSource == DataSource.NETWORK && state !is AsyncImagePainter.State.Success) fading = Animatable(0f)
            state = it
        }, contentScale = fit, colorFilter = tint)
        val error = node["error"]
        if (error != null && state is AsyncImagePainter.State.Error) Box(Modifier.matchParentSize()) {
            CompositionLocalProvider(LocalSlot provides Slot.InBox(this), LocalPending provides null, LocalCarried provides null) { Render(error) }
        }
    }
}

private fun fit(value: Any?): ContentScale = when (value) {
    "contain" -> ContentScale.Fit
    "fill" -> ContentScale.FillBounds
    "fitWidth" -> ContentScale.FillWidth
    "fitHeight" -> ContentScale.FillHeight
    "none" -> ContentScale.None
    else -> ContentScale.Crop
}

private val THUMBNAIL_BLUR = 12.dp


/** One loader for every image, so they share one memory cache and one disk cache. */
internal var loader: ImageLoader? = null

private fun imageLoader(context: PlatformContext): ImageLoader = loader ?: ImageLoader.Builder(context)
    .components { add(KtorNetworkFetcherFactory()) }
    .memoryCache { MemoryCache.Builder().maxSizePercent(context, 0.25).build() }
    // The disk cache is Coil's own, in the platform's caches directory.
    .build()
    .also { loader = it }

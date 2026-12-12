package conjure

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Image
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import io.github.alexzhirkevich.compottie.Compottie
import io.github.alexzhirkevich.compottie.LottieCompositionSpec
import io.github.alexzhirkevich.compottie.rememberLottieComposition
import io.github.alexzhirkevich.compottie.rememberLottiePainter

/*
 * The `animation` primitive plays a Lottie animation: `source`, the animation's JSON, as content or as text, which
 * content can keep anywhere in the store and read with an expression. It plays while `play` is true (true unless
 * given), forever with `loop` true, or `loop` times, at `speed`. With `progress`, a number from 0 to 1, it shows that
 * frame instead, so content can drive it from the store; with `scrollProgress`, {from, to} in dp, it follows how far
 * the nearest scrolling container has scrolled between them. Only animations that carry their images inline play;
 * animations aren't fetched from URLs.
 *
 * A canvas command with `animate` moves its numbers when they change, timed as `animate` is anywhere, and from
 * `animate.from`, {key: value}, when first drawn: `sweep`, `start`, `rotate`, `scale`, `scaleX`, `scaleY`, `alpha`,
 * `radius`, `corners`, `x`, `y`, `width`, `height` and `trim`. `trim` on a path, points or a line draws only part of
 * it, from 0 to 1, or [from, to], so a stroke can draw itself: a check mark, a progress ring.
 */

/** The `animation` primitive. */
@Composable
internal fun LottieAnimation(node: Map<*, *>) {
    val source = node["source"]
    val json = remember(source) {
        when (source) {
            is String -> source
            is Map<*, *>, is List<*> -> source.pretty()
            else -> null
        }
    }
    if (json == null) return Problem("An animation with no source")
    val composition by rememberLottieComposition(LottieCompositionSpec.JsonString(json))
    // Its label is said once, from the semantics every primitive has, not from the image's own as well, which could
    // say another: as an image, unless it says otherwise.
    val a11y = node["a11y"] as? Map<*, *>
    val described = if (node["label"] != null && a11y?.get("role") == null) node + ("a11y" to a11y.orEmpty() + ("role" to "image")) else node
    val modifier = described.modifierFor()
    val progress = (node["progress"] as? Number)?.toFloat()
    val linked = node["scrollProgress"] as? Map<*, *>
    val scroll = LocalScrollPosition.current
    val reduced = reducedMotion()
    val painter = if (progress != null || (linked != null && scroll != null)) {
        val from = (linked?.get("from") as? Number)?.toFloat() ?: 0f
        val to = (linked?.get("to") as? Number)?.toFloat() ?: 300f
        val density = androidx.compose.ui.platform.LocalDensity.current.density
        rememberLottiePainter(composition, progress = {
            progress?.coerceIn(0f, 1f) ?: between(scroll!!.px() / density, from, to)
        })
    } else {
        val loop = node["loop"]
        rememberLottiePainter(
            composition,
            isPlaying = node["play"] != false && !reduced,
            iterations = when (loop) {
                true -> Compottie.IterateForever
                is Number -> loop.toInt().coerceAtLeast(1)
                else -> 1
            },
            speed = (node["speed"] as? Number)?.toFloat() ?: 1f,
        )
    }
    Image(painter, contentDescription = null, modifier = modifier)
}

private val MOVING = listOf("sweep", "start", "rotate", "scale", "scaleX", "scaleY", "alpha", "radius", "corners", "x", "y", "width", "height", "trim")

/** [commands] as drawn now: those with `animate` with their numbers moving. */
@Composable
internal fun moving(commands: List<Map<*, *>>): List<Map<*, *>> {
    if (commands.none { "animate" in it }) return commands
    val look = LocalLook.current
    val reduced = reducedMotion()
    return commands.mapIndexed { i, c ->
        val spec = c["animate"] ?: return@mapIndexed c
        key(i) {
            val motion = look.motion(spec, reduced) ?: Motion.Standard
            val from = (spec as? Map<*, *>)?.get("from") as? Map<*, *>
            var out: Map<*, *> = c
            for (k in MOVING) {
                val target = (c[k] as? Number)?.toFloat() ?: continue
                key(k) {
                    val a = remember { Animatable((from?.get(k) as? Number)?.toFloat() ?: target) }
                    LaunchedEffect(target) { a.animateTo(target, motion.spec()) }
                    out = out + (k to a.value)
                }
            }
            out
        }
    }
}

/** [path], or with [trim], only the part of it from one fraction of its length to another. */
internal fun trimmed(path: Path, trim: Any?): Path {
    val (from, to) = trimRange(trim) ?: return path
    val measure = PathMeasure()
    measure.setPath(path, false)
    val length = measure.length
    val out = Path()
    measure.getSegment(from * length, to * length, out, true)
    return out
}

/** The fractions of its length a `trim` draws, from and to, held between 0 and 1; null for all of it. */
internal fun trimRange(trim: Any?): Pair<Float, Float>? = when (trim) {
    is Number -> 0f to trim.toFloat().coerceIn(0f, 1f)
    is List<*> -> ((trim.getOrNull(0) as? Number)?.toFloat() ?: 0f).coerceIn(0f, 1f) to ((trim.getOrNull(1) as? Number)?.toFloat() ?: 1f).coerceIn(0f, 1f)
    else -> null
}

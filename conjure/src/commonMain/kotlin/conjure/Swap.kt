package conjure

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToLong

/*
 * Swaps: a component or primitive with a `swap` animates from what it drew to what it draws now, whenever that
 * changes, such as when an `either` picks another branch or a text changes. `swap` is a type, "fade", "slide",
 * "scale", "flip" or "none", or {type, direction: "up", "down", "start" or "end" for slides, and timing as for
 * `animate`}. What it draws is told apart by its `key`, if it has one, or by all its values.
 *
 * A text with `count` true moves through the numbers between the one it showed and the one it shows, timed by its
 * `animate`; with `roll` true, each digit rolls to its new one, up when the number grows and down when it shrinks.
 */

/** Draws [node] with [draw], animating from what it drew before whenever its key, or its values, change. */
@Composable
internal fun Swapping(node: Map<*, *>, draw: @Composable (Map<*, *>) -> Unit) {
    val look = LocalLook.current
    val reduced = reducedMotion()
    val spec = node["swap"]
    val values = spec as? Map<*, *> ?: mapOf("type" to spec?.toString())
    val type = if (reduced) "fade" else values["type"]?.toString() ?: "fade"
    val motion = look.motion(values.filterKeys { it in setOf("duration", "delay", "easing", "spring", "base") }.ifEmpty { true }) ?: Motion.Standard
    val duration = if (reduced) 150 else motion.duration
    val direction = values["direction"]?.toString() ?: "up"
    val key = node["key"] ?: (node - "swap")
    // What is drawn for each key, so the one going out keeps drawing what it drew.
    val drawn = remember { LinkedHashMap<Any?, Map<*, *>>() }
    drawn.remove(key)
    drawn[key] = node
    while (drawn.size > 4) drawn.remove(drawn.keys.first())
    val slot = LocalSlot.current
    AnimatedContent(
        key,
        modifier = with(slot) { Modifier.place(node) },
        contentAlignment = Alignment.Center,
        transitionSpec = { swap(type, direction, duration, motion) },
    ) { k ->
        val flip = if (type == "flip") transition.animateFloat({ tween(duration) }) { state ->
            when (state) {
                EnterExitState.PreEnter -> -90f
                EnterExitState.Visible -> 0f
                EnterExitState.PostExit -> 90f
            }
        } else null
        Box(if (flip != null) Modifier.graphicsLayer { rotationY = flip.value; cameraDistance = 12f * density } else Modifier) {
            CompositionLocalProvider(LocalSlot provides Slot.InBox(this)) { drawn[k]?.let { draw(it) } }
        }
    }
}

private fun AnimatedContentTransitionScope<*>.swap(type: String, direction: String, duration: Int, motion: Motion): ContentTransform {
    val time: FiniteAnimationSpec<Float> = if (motion.springy) motion.spec() else tween(duration, easing = motion.easing)
    val move: FiniteAnimationSpec<IntOffset> = if (motion.springy) motion.spec() else tween(duration, easing = motion.easing)
    val size: FiniteAnimationSpec<IntSize> = if (motion.springy) motion.spec() else tween(duration, easing = motion.easing)
    val transform = when (type) {
        "none" -> EnterTransition.None togetherWith ExitTransition.None
        "scale" -> (scaleIn(time, 0.8f) + fadeIn(time)) togetherWith (scaleOut(time, 1.1f) + fadeOut(time))
        "flip" -> fadeIn(tween(duration / 2, duration / 2)) togetherWith fadeOut(tween(duration / 2))
        "slide" -> when (direction) {
            "down" -> (slideInVertically(move) { -it } + fadeIn(time)) togetherWith (slideOutVertically(move) { it } + fadeOut(time))
            "start" -> (slideInHorizontally(move) { it } + fadeIn(time)) togetherWith (slideOutHorizontally(move) { -it } + fadeOut(time))
            "end" -> (slideInHorizontally(move) { -it } + fadeIn(time)) togetherWith (slideOutHorizontally(move) { it } + fadeOut(time))
            else -> (slideInVertically(move) { it } + fadeIn(time)) togetherWith (slideOutVertically(move) { -it } + fadeOut(time))
        }
        else -> fadeIn(time) togetherWith fadeOut(time)
    }
    return transform using SizeTransform(clip = type == "slide") { _, _ -> size }
}

/** [text] as a `count`ing text shows it now: moving through the numbers to the one it is. */
@Composable
internal fun counted(node: Map<*, *>, text: String): String {
    if (node["count"] != true) return text
    val target = (node["text"] as? Number)?.toDouble() ?: text.toDoubleOrNull() ?: return text
    val look = LocalLook.current
    val motion = look.motion(node["animate"] ?: mapOf("duration" to 800, "easing" to "decelerate"), reducedMotion()) ?: Motion.Standard
    val shown by animateFloatAsState(target.toFloat(), motion.spec(0.001f))
    return counting(shown, target, text)
}

/**
 * What a `count`ing text shows at [shown] on its way to [target]: the numbers between, then, once there, [text] itself,
 * exactly as content gave it, as a float can't hold every digit of a large number.
 */
internal fun counting(shown: Float, target: Double, text: String): String =
    if (shown == target.toFloat()) text else number(shown.toDouble(), decimals(text))

/** How many digits [text] has after its decimal point. */
internal fun decimals(text: String): Int = text.substringAfter('.', "").takeWhile { it.isDigit() }.length

/** [value] written with [decimals] digits after the point. */
internal fun number(value: Double, decimals: Int): String {
    if (decimals <= 0) return value.roundToLong().toString()
    val scale = 10.0.pow(decimals)
    val scaled = (abs(value) * scale).roundToLong()
    val whole = scaled / scale.toLong()
    val fraction = (scaled % scale.toLong()).toString().padStart(decimals, '0')
    return (if (value < 0 && scaled != 0L) "-" else "") + "$whole.$fraction"
}

/** [text] drawn a character at a time, each digit rolling to its new one, up when the number grows. */
@Composable
internal fun Rolling(text: String, modifier: Modifier, style: TextStyle) {
    val look = LocalLook.current
    val reduced = reducedMotion()
    val previous = remember { arrayOf(text) }
    val up = (text.filter { it.isDigit() || it == '.' || it == '-' }.toDoubleOrNull() ?: 0.0) >=
        (previous[0].filter { it.isDigit() || it == '.' || it == '-' }.toDoubleOrNull() ?: 0.0)
    previous[0] = text
    val motion = look.motion(true, reduced) ?: Motion.Standard
    Row(modifier) {
        // Keyed from the end, so units stay units as the number grows.
        for ((i, c) in text.withIndex()) androidx.compose.runtime.key(text.length - i) {
            AnimatedContent(c, transitionSpec = {
                val move = tween<IntOffset>(motion.duration, easing = motion.easing)
                val fade = tween<Float>(motion.duration)
                if (up) (slideInVertically(move) { it } + fadeIn(fade)) togetherWith (slideOutVertically(move) { -it } + fadeOut(fade))
                else (slideInVertically(move) { -it } + fadeIn(fade)) togetherWith (slideOutVertically(move) { it } + fadeOut(fade))
            }) { char -> Text(char.toString(), style = style) }
        }
    }
}

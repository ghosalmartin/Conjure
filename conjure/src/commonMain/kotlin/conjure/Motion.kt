package conjure

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/*
 * Motion, as data. Any primitive, or any component, which hands what it is given here to the outermost primitive its
 * template draws, takes:
 *
 * - `animate`: how its values move when they change, instead of jumping: `alpha`, `scale`, `scaleX`, `scaleY`,
 *   `rotate`, `translate` {x, y}, `width`, `height`, `background`, `corners` and `shadow`. It is `true`, a duration in
 *   milliseconds, the name of a token in the theme's `motion`, or a spec: {duration, delay, easing, spring: {damping,
 *   stiffness}, base}, where `easing` is "standard", "emphasized", "decelerate", "accelerate", "linear", "easeIn",
 *   "easeOut", "easeInOut", the name of one in the theme's `easings` (or `motion.easings`), or a cubic bezier [x1, y1, x2, y2], and `base`
 *   names a token to start from. A spring takes no duration; damping 1 doesn't bounce, 0.5 bounces, and stiffness is
 *   a number or "high", "medium", "low" or "veryLow".
 * - `pressed`, `hovered`, `focused`, `selected` and `disabled`: values put over its own while that holds, moving
 *   with its `animate`, or a quick spring: `{"pressed": {"scale": 0.96}}`. A value it has none of its own for moves
 *   from where it would rest: scales and alpha from 1, turns, moves, corners and shadows from 0, a size from the size
 *   it has without one, and a background from none. The first three hold while it is pressed,
 *   hovered by a pointer or focused, and each may say `if`, a condition, to hold only when that is also true;
 *   `selected` and `disabled` hold while their `if` is true, or always without one, so content computes them. While
 *   `disabled` holds, taps and gestures do nothing. A theme's `components` can give them, so every button squishes.
 * - `enter` and `exit`: how it arrives when first drawn and goes when it stops being drawn. A spec is {fade: true or
 *   the alpha to start from, slide: an edge, "bottom", "top", "start" or "end", or {from, distance}, scale: the scale
 *   to start from, expand: "vertical" or "horizontal", stagger, and timing as for `animate`}; a token's name in the
 *   theme's `motion`; or shorthand: "fade", "scale", "pop", "rise", "expand", "slideUp", "slideDown", "slideStart"
 *   or "slideEnd", joined with "+". Slides are by `distance`, in dp or a percentage of its own size, all of it unless
 *   given. Inside a list or among children, `stagger` delays each by that many milliseconds more than the one before,
 *   for those drawn together. A child of a box, column or row that goes plays its `exit` first, if it has an `id` or
 *   `key` to know it by; `"exit": false` goes at once. One that comes back while it is going returns from there.
 * - `loop`: values that repeat for as long as it is drawn, for pulses, spinners and shimmers: {property, from, to,
 *   duration, delay, easing, reverse}, or a list of them. The property is "alpha", "scale", "scaleX", "scaleY",
 *   "rotate", "rotateX", "rotateY", "translateX" or "translateY"; translations are dp or percentages of its own size.
 * - `timeline`: steps played in order when it is first drawn, and again whenever its `trigger` changes: each
 *   {at: ms, values: {property: value}, duration, easing}, for the same properties as `loop`. `repeat` plays it
 *   again and again, or that many times.
 * - `parallax`: inside a scrolling column, row or list, it moves by this much of how far that has scrolled.
 * - `onScroll`: a property that follows how far the nearest scrolling container has scrolled, {property, from:
 *   {offset, value}, to: {offset, value}}, offsets in dp, held at the ends, or a list of them. It is read as each frame
 *   is drawn, never through the store.
 *
 * When `device.reducedMotion` is true, in the store or the device the app gives, or the theme's `motion.reduced` is,
 * values move at once, entrances and exits only fade, briefly, and loops and timelines don't play.
 */

/** What a component gives the outermost primitive it draws, and a primitive takes itself: see the notes above. */
internal val CARRIED = setOf(
    "animate", "enter", "exit", "loop", "timeline", "trigger", "repeat", "parallax", "onScroll",
    "pressed", "hovered", "focused", "selected", "disabled",
    "onLongPress", "onDoubleTap", "swipe", "draggable", "shared",
)

private val INTERACTIONS = listOf("pressed", "hovered", "focused")

/** The values a component carries to the primitive it draws outermost, and its entrance, if it has one. */
internal data class Carried(val values: Map<*, *>, val entrance: EntranceState?)

/**
 * What the next primitive drawn takes on. As with [LocalPending], only that primitive is meant to: anything that draws
 * components inside itself provides null for them, or an entrance, a swipe or a long press would reach every one.
 */
internal val LocalCarried = compositionLocalOf<Carried?> { null }

/** Whether motion is reduced, as the device or the store says. */
internal val LocalReducedMotion = staticCompositionLocalOf { false }

/** Gives everything below whether the device asks for less motion: at `device.reducedMotion`, or in [Spellbook.device]. */
@Composable
internal fun MotionPreferences(spellbook: Spellbook, content: @Composable () -> Unit) {
    val reduced = valueAt("device.reducedMotion") == true || spellbook.device["reducedMotion"] == true
    CompositionLocalProvider(LocalReducedMotion provides reduced) { content() }
}

/** Whether motion is reduced here, by the device or the theme. */
@Composable
internal fun reducedMotion(): Boolean = LocalReducedMotion.current || (LocalLook.current.theme["motion"] as? Map<*, *>)?.get("reduced") == true

// Timing.

/** How a value moves to a new one: a tween of [duration] milliseconds after [delay], with [easing], or a spring. */
internal class Motion(val duration: Int, val delay: Int, val easing: Easing, val damping: Float?, val stiffness: Float?) {
    val springy: Boolean get() = damping != null || stiffness != null

    fun <T> spec(threshold: T? = null, delayed: Boolean = true): FiniteAnimationSpec<T> =
        if (springy) spring(damping ?: Spring.DampingRatioNoBouncy, stiffness ?: Spring.StiffnessMedium, threshold)
        else tween(duration, if (delayed) delay else 0, easing)

    companion object {
        val Instant = Motion(0, 0, LinearEasing, null, null)
        val Standard = Motion(300, 0, FastOutSlowInEasing, null, null)
        /** For values that follow a press or a pointer, when content doesn't say. */
        val Quick = Motion(0, 0, LinearEasing, 0.7f, 800f)
    }
}

/** Tokens the theme's `motion` doesn't define for itself. */
private val BUILT_IN_MOTION: Map<String, Map<String, Any?>> = mapOf(
    "default" to mapOf("duration" to 300, "easing" to "standard"),
    "quick" to mapOf("duration" to 150, "easing" to "standard"),
    "standard" to mapOf("duration" to 300, "easing" to "standard"),
    "gentle" to mapOf("duration" to 600, "easing" to "emphasized"),
    "bouncy" to mapOf("spring" to mapOf("damping" to 0.5, "stiffness" to 400)),
    "snappy" to mapOf("spring" to mapOf("damping" to 0.8, "stiffness" to 1500)),
)

private val TIMING = setOf("duration", "delay", "easing", "spring", "base")

/** The motion [value] describes, from the theme's `motion` tokens; null for none. [reduced] makes it instant. */
internal fun Look.motion(value: Any?, reduced: Boolean = false): Motion? {
    val spec = motionSpec(value, 0) ?: return null
    if (reduced) return Motion.Instant
    val spring = spec["spring"]
    val springSpec = spring as? Map<*, *>
    return Motion(
        duration = (spec["duration"] as? Number)?.toInt()?.coerceAtLeast(0) ?: 300,
        delay = (spec["delay"] as? Number)?.toInt()?.coerceAtLeast(0) ?: 0,
        easing = easing(spec["easing"]),
        damping = if (spring == true) Spring.DampingRatioMediumBouncy else springSpec?.let { damping(it["damping"]) },
        stiffness = if (spring == true) Spring.StiffnessMedium else springSpec?.let { stiffness(it["stiffness"]) },
    )
}

private fun Look.motionSpec(value: Any?, depth: Int): Map<*, *>? {
    if (depth > 8) return null
    val tokens = theme["motion"] as? Map<*, *>
    return when (value) {
        null, false -> null
        true -> motionSpec("default", depth + 1) ?: emptyMap<Any, Any>()
        is Number -> mapOf("duration" to value)
        is String -> (tokens?.get(value) as? Map<*, *>)?.let { resolveBase(it, depth) } ?: BUILT_IN_MOTION[value]
        is Map<*, *> -> resolveBase(value, depth)
        else -> null
    }
}

private fun Look.resolveBase(spec: Map<*, *>, depth: Int): Map<*, *> {
    val base = spec["base"] ?: return spec
    return (motionSpec(base, depth + 1) ?: emptyMap<Any, Any>()) + (spec - "base")
}

/** An easing: a name, one of the theme's `easings`, or a cubic bezier [x1, y1, x2, y2]. */
internal fun Look.easing(value: Any?): Easing {
    if (value is List<*>) {
        val p = value.mapNotNull { (it as? Number)?.toFloat() }
        return if (p.size == 4) CubicBezierEasing(p[0], p[1], p[2], p[3]) else FastOutSlowInEasing
    }
    val own = ((theme["easings"] ?: (theme["motion"] as? Map<*, *>)?.get("easings")) as? Map<*, *>)?.get(value)
    if (own is List<*>) return easing(own)
    return when (value) {
        "linear" -> LinearEasing
        "emphasized" -> CubicBezierEasing(0.2f, 0f, 0f, 1f)
        "decelerate" -> LinearOutSlowInEasing
        "accelerate" -> FastOutLinearInEasing
        "easeIn" -> CubicBezierEasing(0.42f, 0f, 1f, 1f)
        "easeOut" -> CubicBezierEasing(0f, 0f, 0.58f, 1f)
        "easeInOut" -> CubicBezierEasing(0.42f, 0f, 0.58f, 1f)
        else -> FastOutSlowInEasing
    }
}

private fun damping(value: Any?): Float = when (value) {
    is Number -> value.toFloat().coerceAtLeast(0.01f)
    "none" -> Spring.DampingRatioNoBouncy
    "low" -> Spring.DampingRatioLowBouncy
    "medium" -> Spring.DampingRatioMediumBouncy
    "high" -> Spring.DampingRatioHighBouncy
    else -> Spring.DampingRatioNoBouncy
}

private fun stiffness(value: Any?): Float = when (value) {
    is Number -> value.toFloat().coerceAtLeast(1f)
    "high" -> Spring.StiffnessHigh
    "mediumLow" -> Spring.StiffnessMediumLow
    "low" -> Spring.StiffnessLow
    "veryLow" -> Spring.StiffnessVeryLow
    else -> Spring.StiffnessMedium
}

// Lengths.

/** A length along an axis: dp, or with [percent], a percentage of the size it belongs to. */
internal class Length(val amount: Float, val percent: Boolean) {
    fun px(density: Float, size: Float): Float = if (percent) amount / 100f * size else amount * density

    companion object {
        val Whole = Length(100f, true)
    }
}

internal fun length(value: Any?): Length? = when (value) {
    is Number -> Length(value.toFloat(), false)
    is String -> if (value.endsWith("%")) value.removeSuffix("%").toFloatOrNull()?.let { Length(it, true) } else value.toFloatOrNull()?.let { Length(it, false) }
    else -> null
}

// Entrances and exits.

/** How something arrives or goes: from [fade]'s alpha, from its [edge] by [distance], from [scale], [expand]ing. */
internal class Entrance(
    val fade: Float?,
    val edge: String?,
    val distance: Length,
    val scale: Float?,
    val expand: String?,
    val motion: Motion,
    val stagger: Int,
)

/** The entrance, or with [entering] false the exit, that [value] describes; null for none. */
internal fun Look.entrance(value: Any?, entering: Boolean, reduced: Boolean = false): Entrance? {
    val spec = entranceSpec(value, entering, 0) ?: return null
    if (reduced) return Entrance(0f, null, Length.Whole, null, null, Motion(150, 0, LinearEasing, null, null), 0)
    val slide = spec["slide"]
    val edge = (if (slide is Map<*, *>) slide["from"] ?: slide["to"] else slide)?.toString()
    val distance = length((slide as? Map<*, *>)?.get("distance") ?: spec["distance"]) ?: Length.Whole
    val fade = when (val f = spec["fade"]) {
        true -> 0f
        is Number -> f.toFloat()
        else -> null
    }
    val scale = when (val s = spec["scale"]) {
        true -> 0.8f
        is Number -> s.toFloat()
        else -> null
    }
    val expand = when (val e = spec["expand"]) {
        true -> "vertical"
        "vertical", "horizontal" -> e.toString()
        else -> null
    }
    val nothing = fade == null && edge == null && scale == null && expand == null
    return Entrance(
        fade = if (nothing) 0f else fade,
        edge = edge,
        distance = distance,
        scale = scale,
        expand = expand,
        motion = motion(spec.filterKeys { it in TIMING }) ?: Motion.Standard,
        stagger = (spec["stagger"] as? Number)?.toInt()?.coerceAtLeast(0) ?: 0,
    )
}

private fun Look.entranceSpec(value: Any?, entering: Boolean, depth: Int): Map<*, *>? {
    if (depth > 8) return null
    return when (value) {
        null, false -> null
        true -> mapOf("fade" to true)
        is List<*> -> value.mapNotNull { entranceSpec(it, entering, depth + 1) }.fold(emptyMap<Any?, Any?>()) { a, b -> a + b }.ifEmpty { null }
        is Map<*, *> -> {
            val base = value["base"]?.let { entranceSpec(it, entering, depth + 1) }.orEmpty()
            base + (value - "base")
        }
        is String -> ((theme["motion"] as? Map<*, *>)?.get(value) as? Map<*, *>)?.let { entranceSpec(it, entering, depth + 1) }
            ?: value.split('+').map { it.trim() }.mapNotNull { shorthand(it, entering) }.fold(emptyMap<Any?, Any?>()) { a, b -> a + b }.ifEmpty { null }
        else -> null
    }
}

private fun shorthand(name: String, entering: Boolean): Map<String, Any?>? = when (name) {
    "fade" -> mapOf("fade" to true)
    "scale" -> mapOf("scale" to 0.85)
    "pop" -> mapOf("fade" to true, "scale" to 0.6, "spring" to mapOf("damping" to 0.55, "stiffness" to 400))
    "rise" -> mapOf("fade" to true, "slide" to if (entering) "bottom" else "top", "distance" to 24)
    "expand" -> mapOf("expand" to "vertical")
    "slide", "slideUp" -> mapOf("slide" to if (entering) "bottom" else "top")
    "slideDown" -> mapOf("slide" to if (entering) "top" else "bottom")
    "slideStart" -> mapOf("slide" to if (entering) "end" else "start")
    "slideEnd" -> mapOf("slide" to if (entering) "start" else "end")
    else -> null
}

/** How far something has arrived, from 0 to 1, and whether it is going. */
internal class EntranceState(val enter: Entrance?, val exit: Entrance?, initial: Float) {
    val progress = Animatable(initial)
    var leaving by mutableStateOf(false)

    /** The entrance or exit shaping it now. */
    val shaping: Entrance? get() = if (leaving) exit ?: enter else enter ?: exit
}

/** When the children drawn together were first drawn, and which of them this is, for staggering. */
internal data class Stagger(val start: TimeMark, val index: Int)

internal val LocalStagger = compositionLocalOf<Stagger?> { null }

/** Set for a child that is going: call it once its exit has played. */
internal val LocalLeaving = compositionLocalOf<(() -> Unit)?> { null }

/**
 * Draws [node] with [draw], giving the values in [CARRIED] it has, with those its component gave it, to the primitive
 * it draws outermost, and playing its entrance and exit.
 */
@Composable
internal fun Moving(node: Map<*, *>, draw: @Composable (Map<*, *>) -> Unit) {
    if (CARRIED.none { it in node } && "swap" !in node) {
        // A child kept while it goes that has no exit to play, after all, goes at once rather than staying for ever.
        val leaving = LocalLeaving.current ?: return draw(node)
        LaunchedEffect(Unit) { leaving() }
        return CompositionLocalProvider(LocalLeaving provides null) { draw(node) }
    }
    if ("swap" in node) return Swapping(node) { Moving(it - "swap", draw) }
    val own = node.filterKeys { it in CARRIED }
    val outer = LocalCarried.current
    val look = LocalLook.current
    val reduced = reducedMotion()
    val enter = look.entrance(own["enter"], true, reduced)
    val exit = look.entrance(own["exit"], false, reduced)
    val entrance = if (enter != null || exit != null) rememberEntrance(enter, exit) else null
    if (entrance == null) LocalLeaving.current?.let { leaving -> LaunchedEffect(Unit) { leaving() } }
    CompositionLocalProvider(
        LocalCarried provides Carried(outer?.values.orEmpty() + own, entrance ?: outer?.entrance),
        LocalLeaving provides null,
        LocalStagger provides null,
    ) { draw(node) }
}

@Composable
private fun rememberEntrance(enter: Entrance?, exit: Entrance?): EntranceState {
    val stagger = LocalStagger.current
    var entered by rememberSaveable { mutableStateOf(false) }
    val state = remember(enter == null, exit == null) { EntranceState(enter, exit, if (enter == null || entered) 1f else 0f) }
    if (enter != null) LaunchedEffect(state) {
        if (state.progress.value >= 1f) return@LaunchedEffect
        entered = true
        val wait = enter.motion.delay + enter.stagger.toLong() * (stagger?.index ?: 0) - (stagger?.start?.elapsedNow()?.inWholeMilliseconds ?: 0)
        if (wait > 0) delay(wait)
        state.progress.animateTo(1f, enter.motion.spec(delayed = false))
    }
    val leaving = LocalLeaving.current
    if (leaving != null) LaunchedEffect(state) {
        state.leaving = true
        val spec = exit ?: enter
        if (spec != null) {
            if (spec.motion.delay > 0) delay(spec.motion.delay.toLong())
            state.progress.animateTo(0f, spec.motion.spec(delayed = false))
        }
        leaving()
    } else if (state.leaving) LaunchedEffect(state) {
        // Back before it had gone: it comes back from as far as it went, rather than staying half gone.
        state.leaving = false
        val spec = enter ?: exit
        state.progress.animateTo(1f, spec?.motion?.spec(delayed = false) ?: Motion.Standard.spec(delayed = false))
    }
    return state
}

/** A child as drawn among its siblings: known by [key], if it has one, and [leaving] once it has gone. */
internal class Child(val key: Any?, val node: Any?, val leaving: Boolean)

internal fun childKey(node: Any?): Any? = (node as? Map<*, *>)?.let { it["key"] ?: it["id"] }

/**
 * Whether [node], drawn inside [lineage], has an exit to play when it goes: one with a key, and an `exit` of its own or
 * from the theme that means something. `"exit": false`, or a name that is no exit, is none, so it goes at once.
 */
internal fun Look.exits(node: Any?, lineage: List<Map<String, Any?>>): Boolean {
    val map = node as? Map<*, *> ?: return false
    if (childKey(map) == null) return false
    val type = map["type"]?.toString() ?: return false
    return entrance(styled(type, map, lineage)["exit"], entering = false) != null
}

/**
 * [current] with the children of [previous] that have gone kept among them, where they were, while their exits play:
 * those with a key that [exits]. A child that comes back is no longer going.
 */
internal fun withLeaving(previous: List<Child>, current: List<Any?>, exits: (Any?) -> Boolean): List<Child> {
    val out = current.map { Child(childKey(it), it, false) }.toMutableList()
    val keys = out.mapNotNull { it.key }.toSet()
    var at = 0
    for (p in previous) {
        val k = p.key ?: continue
        if (k in keys) {
            at = out.indexOfFirst { it.key == k } + 1
        } else if (p.leaving || exits(p.node)) {
            out.add(at, Child(k, p.node, true))
            at++
        }
    }
    return out
}

private class Children {
    var shown: List<Child> = emptyList()
    val gone = mutableIntStateOf(0)
    val start: TimeMark = TimeSource.Monotonic.markNow()
}

/** Draws [children] with [draw], those with a key by it, keeping those that go while their exits play. */
@Composable
internal fun MovingChildren(children: List<Any?>, draw: @Composable (Any?) -> Unit) {
    val state = remember { Children() }
    state.gone.intValue
    val look = LocalLook.current
    val lineage = LocalLineage.current
    val exits = { node: Any? -> look.exits(node, lineage) }
    val shown = if (state.shown.isEmpty() && children.none(exits)) children.map { Child(childKey(it), it, false) }
    else withLeaving(state.shown, children, exits)
    state.shown = if (shown.any { it.leaving } || children.any(exits)) shown else emptyList()
    for ((i, child) in shown.withIndex()) key(child.key ?: Positional(i)) {
        val done: (() -> Unit)? = if (child.leaving) {
            {
                state.shown = state.shown.filterNot { it.key == child.key && it.leaving }
                state.gone.intValue++
            }
        } else null
        CompositionLocalProvider(LocalLeaving provides done, LocalStagger provides Stagger(state.start, i)) { draw(child.node) }
    }
}

private data class Positional(val index: Int)

// Values.

/** A layer property, read as each frame is drawn, and whether it is a percentage of the size. */
internal class Prop(val percent: Boolean, val read: () -> Float)

/**
 * A size along one axis as drawn. One that moves is read as it is laid out, not as it is composed, so a primitive
 * whose size moves is laid out again each frame and what it draws inside isn't composed again.
 */
internal sealed interface Extent {
    class Fixed(val dp: Dp) : Extent

    class Moving(val state: State<Dp>) : Extent

    /** Moving between the size it has of itself, without one, and the size a state gives it, as [towards] goes to 1. */
    class FromNatural(val towards: State<Float>, val sizes: NaturalSize) : Extent
}

/** The size a state gives, and the size it had of itself when last laid out with none, in px. */
internal class NaturalSize {
    var target: Dp = 0.dp
    var natural: Int = 0
}

/**
 * A primitive's values as drawn now: [node] with its states over it, and those that move, moved: sizes, corners,
 * background, shadow, and the layer's properties. A [movingBackground] or [movingElevation] is read only as it is drawn.
 */
internal class Visual(
    val node: Map<*, *>,
    val width: Extent?,
    val height: Extent?,
    val corners: Dp?,
    val background: Color?,
    val movingBackground: State<Color>?,
    val elevation: Dp?,
    val movingElevation: State<Dp>?,
    val props: Map<String, Prop>,
    val disabled: Boolean,
)

private val LAYER = listOf("alpha", "scale", "scaleX", "scaleY", "rotate", "rotateX", "rotateY")

private val STATES = listOf("selected", "hovered", "focused", "pressed", "disabled")

/**
 * Where a layer property rests when nothing gives it a value: scales and alpha at 1, turns and moves at 0. A state that
 * gives one moves it from here and back, as it would from a value of its own.
 */
internal fun resting(property: String): Float = if (property.startsWith("scale") || property == "alpha") 1f else 0f

/** The values any of the states in [carried] give, whether they hold now or not, those put over the others winning. */
internal fun stated(carried: Map<*, *>): Map<Any?, Any?> {
    val out = HashMap<Any?, Any?>()
    for (state in STATES) (carried[state] as? Map<*, *>)?.forEach { (k, v) -> if (k != "if") out[k] = v }
    return out
}

/** The states that hold for [node], given what [interactions] says, and their values over its own. */
@Composable
internal fun Map<*, *>.visual(look: Look, carried: Map<*, *>, interactions: MutableInteractionSource?): Visual {
    val pressed = interactions?.collectIsPressedAsState()?.value == true
    val hovered = interactions?.collectIsHoveredAsState()?.value == true
    val focused = interactions?.collectIsFocusedAsState()?.value == true
    var node: Map<*, *> = this
    var disabled = false
    for (state in STATES) {
        val spec = carried[state]
        val on = when (state) {
            "pressed" -> pressed
            "hovered" -> hovered
            "focused" -> focused
            else -> spec == true || spec is Map<*, *>
        }
        if (!on || (spec is Map<*, *> && "if" in spec && spec["if"] != true)) continue
        if (state == "disabled") disabled = true
        if (spec is Map<*, *>) node = node + (spec - "if")
    }
    val reduced = reducedMotion()
    val stateful = INTERACTIONS.any { carried[it] is Map<*, *> } || carried["selected"] is Map<*, *> || carried["disabled"] is Map<*, *>
    val motion = look.motion(carried["animate"], reduced) ?: if (stateful) (if (reduced) Motion.Instant else Motion.Quick) else null

    val width = look.dp(node["width"])
    val height = look.dp(node["height"])
    val shaped = node["shape"] != null
    val corners = if (shaped) null else look.dp(node["corners"])
    val background = look.colour(node["background"])
    val shadow = node["shadow"]
    val elevation = look.dp(if (shadow is Map<*, *>) shadow["elevation"] else shadow)
    val translate = node["translate"]
    val tx = length(if (translate is List<*>) translate.getOrNull(0) else (translate as? Map<*, *>)?.get("x"))
    val ty = length(if (translate is List<*>) translate.getOrNull(1) else (translate as? Map<*, *>)?.get("y"))

    if (motion == null) {
        val props = HashMap<String, Prop>()
        for (p in LAYER) (node[p] as? Number)?.toFloat()?.let { v -> props[p] = Prop(false) { v } }
        tx?.let { props["translateX"] = Prop(it.percent) { it.amount } }
        ty?.let { props["translateY"] = Prop(it.percent) { it.amount } }
        return Visual(node, width?.let { Extent.Fixed(it) }, height?.let { Extent.Fixed(it) }, corners, background, null, elevation, null, props, disabled)
    }
    // Whatever a state gives moves to and from where it rests, even with no value of its own to rest at.
    val given = if (stateful) remember(carried) { stated(carried) } else emptyMap()
    val dp = motion.spec<Dp>(0.5.dp)
    val props = HashMap<String, Prop>()
    for (p in LAYER) {
        val v = (node[p] as? Number)?.toFloat() ?: if (p in given) resting(p) else continue
        key(p) {
            val s = animateFloatAsState(v, motion.spec(0.001f))
            props[p] = Prop(false) { s.value }
        }
    }
    if (tx != null || ty != null || "translate" in given) {
        val (gx, gy) = given["translate"].let { t -> length(if (t is List<*>) t.getOrNull(0) else (t as? Map<*, *>)?.get("x")) to length(if (t is List<*>) t.getOrNull(1) else (t as? Map<*, *>)?.get("y")) }
        val x = animateFloatAsState(tx?.amount ?: 0f, motion.spec(0.01f))
        val y = animateFloatAsState(ty?.amount ?: 0f, motion.spec(0.01f))
        props["translateX"] = Prop(tx?.percent ?: gx?.percent ?: false) { x.value }
        props["translateY"] = Prop(ty?.percent ?: gy?.percent ?: false) { y.value }
    }

    @Composable
    fun extent(now: Dp?, key: String): Extent? = when {
        look.dp(this[key]) == null && key in given -> {
            val sizes = remember { NaturalSize() }
            if (now != null) sizes.target = now
            Extent.FromNatural(animateFloatAsState(if (now != null) 1f else 0f, motion.spec(0.001f)), sizes)
        }
        now != null -> Extent.Moving(animateDpAsState(now, dp))
        else -> null
    }

    val restingColour = if (background == null && "background" in given) look.colour(given["background"])?.copy(alpha = 0f) else null
    val colour = background ?: restingColour
    return Visual(
        node = node,
        width = extent(width, "width"),
        height = extent(height, "height"),
        // The shape is clipped to, shadowed and filled together, so corners that move are read as it is composed.
        corners = (corners ?: if (!shaped && "corners" in given) 0.dp else null)?.let { animateDpAsState(it, dp).value },
        background = null,
        movingBackground = colour?.let { animateColorAsState(it, motion.spec()) },
        elevation = null,
        movingElevation = (elevation ?: if ("shadow" in given) 0.dp else null)?.let { animateDpAsState(it, dp) },
        props = props,
        disabled = disabled,
    )
}

/** Lays out [extent] along the width, or with [horizontal] false the height, as `width` and `height` do. */
internal fun Modifier.extent(extent: Extent?, horizontal: Boolean): Modifier = when (extent) {
    null -> this
    is Extent.Fixed -> if (horizontal) width(extent.dp) else height(extent.dp)
    is Extent.Moving -> layout { measurable, constraints -> exactly(measurable, constraints, extent.state.value.roundToPx(), horizontal) }
    is Extent.FromNatural -> layout { measurable, constraints ->
        val f = extent.towards.value
        if (f <= 0f) {
            val placeable = measurable.measure(constraints)
            extent.sizes.natural = if (horizontal) placeable.width else placeable.height
            layout(placeable.width, placeable.height) { placeable.place(0, 0) }
        } else {
            val natural = extent.sizes.natural
            exactly(measurable, constraints, natural + ((extent.sizes.target.roundToPx() - natural) * f).roundToInt(), horizontal)
        }
    }
}

private fun MeasureScope.exactly(measurable: Measurable, constraints: Constraints, px: Int, horizontal: Boolean): MeasureResult {
    val placeable = measurable.measure(
        if (horizontal) px.coerceIn(constraints.minWidth, constraints.maxWidth).let { constraints.copy(minWidth = it, maxWidth = it) }
        else px.coerceIn(constraints.minHeight, constraints.maxHeight).let { constraints.copy(minHeight = it, maxHeight = it) },
    )
    return layout(placeable.width, placeable.height) { placeable.place(0, 0) }
}

/** Whether a node has interaction states, which need a source of interactions. */
internal fun interactive(carried: Map<*, *>): Boolean = INTERACTIONS.any { carried[it] is Map<*, *> }

// The layer.

/** The nearest scrolling container: which way it scrolls, and how far it has, in px, read as each frame is drawn. */
internal class ScrollPosition(val vertical: Boolean, val px: () -> Float)

internal val LocalScrollPosition = compositionLocalOf<ScrollPosition?> { null }

private class Linked(val property: String, val fromOffset: Float, val fromValue: Length, val toOffset: Float, val toValue: Length)

private fun linked(value: Any?): List<Linked> = when (value) {
    is List<*> -> value.flatMap { linked(it) }
    is Map<*, *> -> {
        val from = value["from"] as? Map<*, *>
        val to = value["to"] as? Map<*, *>
        val property = value["property"]?.toString()
        if (from == null || to == null || property == null) emptyList()
        else listOf(Linked(
            property,
            (from["offset"] as? Number)?.toFloat() ?: 0f, length(from["value"]) ?: Length(0f, false),
            (to["offset"] as? Number)?.toFloat() ?: 0f, length(to["value"]) ?: Length(0f, false),
        ))
    }
    else -> emptyList()
}

/** Where [offset] falls between [from] and [to], from 0 to 1, held at the ends. */
internal fun between(offset: Float, from: Float, to: Float): Float = if (to == from) (if (offset >= to) 1f else 0f) else ((offset - from) / (to - from)).coerceIn(0f, 1f)

/**
 * The layer that draws [v]: its properties, moved by loops, timelines and scrolling, and its entrance or exit; or,
 * with only an alpha, as before, or nothing.
 */
@Composable
internal fun Modifier.moving(v: Visual, carried: Carried?): Modifier {
    val values = carried?.values.orEmpty()
    val reduced = reducedMotion()
    val loops = if (values["loop"] != null && !reduced) loops(values["loop"]) else emptyMap()
    val timeline = if (values["timeline"] != null) timeline(values, v.node, reduced) else emptyMap()
    val scroll = LocalScrollPosition.current
    val links = if (scroll != null) remember(values["onScroll"]) { linked(values["onScroll"]) } else emptyList()
    val parallax = (values["parallax"] as? Number)?.toFloat()?.takeIf { scroll != null }
    val entrance = carried?.entrance
    val pivot = (v.node["pivot"] as? List<*>)?.let { p -> TransformOrigin((p.getOrNull(0) as? Number)?.toFloat() ?: 0.5f, (p.getOrNull(1) as? Number)?.toFloat() ?: 0.5f) }
    val props = v.props
    if (loops.isEmpty() && timeline.isEmpty() && links.isEmpty() && parallax == null && entrance == null && pivot == null) {
        if (props.isEmpty()) return this
        if (props.size == 1 && "alpha" in props) return alpha(props.getValue("alpha").read())
    }
    var m = this
    if (entrance != null && entrance.shaping?.expand != null) m = m.layout { measurable, constraints ->
        val placeable = measurable.measure(constraints)
        val f = entrance.progress.value.coerceIn(0f, 1f)
        val horizontal = entrance.shaping?.expand == "horizontal"
        layout(if (horizontal) (placeable.width * f).roundToInt() else placeable.width, if (horizontal) placeable.height else (placeable.height * f).roundToInt()) { placeable.place(0, 0) }
    }.clipToBounds()
    return m.graphicsLayer {
        fun prop(name: String, along: Float): Float? {
            for (l in links) if (l.property == name) {
                val f = between(scroll!!.px() / density, l.fromOffset, l.toOffset)
                val a = l.fromValue.px(if (name.startsWith("translate")) density else 1f, along)
                val b = l.toValue.px(if (name.startsWith("translate")) density else 1f, along)
                return a + (b - a) * f
            }
            val p = loops[name] ?: timeline[name] ?: props[name] ?: return null
            val raw = p.read()
            return if (name.startsWith("translate")) Length(raw, p.percent).px(density, along) else raw
        }
        val scale = prop("scale", 1f)
        var a = prop("alpha", 1f) ?: 1f
        var sx = prop("scaleX", 1f) ?: scale ?: 1f
        var sy = prop("scaleY", 1f) ?: scale ?: 1f
        var x = prop("translateX", size.width) ?: 0f
        var y = prop("translateY", size.height) ?: 0f
        if (parallax != null) {
            val shift = scroll!!.px() * parallax
            if (scroll.vertical) y += shift else x += shift
        }
        entrance?.shaping?.let { e ->
            val p = entrance.progress.value
            val q = 1f - p
            e.fade?.let { a *= it + (1f - it) * p }
            e.scale?.let { s -> (s + (1f - s) * p).let { sx *= it; sy *= it } }
            when (e.edge) {
                "bottom" -> y += e.distance.px(density, size.height) * q
                "top" -> y -= e.distance.px(density, size.height) * q
                "end" -> x += e.distance.px(density, size.width) * q
                "start" -> x -= e.distance.px(density, size.width) * q
            }
        }
        alpha = a.coerceIn(0f, 1f)
        scaleX = sx
        scaleY = sy
        translationX = x
        translationY = y
        rotationZ = prop("rotate", 1f) ?: 0f
        rotationX = prop("rotateX", 1f) ?: 0f
        rotationY = prop("rotateY", 1f) ?: 0f
        if (rotationX != 0f || rotationY != 0f) cameraDistance = 12f * density
        pivot?.let { transformOrigin = it }
    }
}

/** The properties [value]'s loops move: each {property, from, to, duration, delay, easing, reverse}. */
@Composable
private fun loops(value: Any?): Map<String, Prop> {
    val specs = (if (value is List<*>) value else listOf(value)).filterIsInstance<Map<*, *>>().filter { it["property"] != null }
    if (specs.isEmpty()) return emptyMap()
    val look = LocalLook.current
    val transition = rememberInfiniteTransition()
    val out = HashMap<String, Prop>()
    for ((i, spec) in specs.withIndex()) key(i) {
        val property = spec["property"]?.toString() ?: "alpha"
        val from = length(spec["from"]) ?: Length(0f, false)
        val to = length(spec["to"]) ?: Length(if (property == "rotate") 360f else 1f, false)
        val reverse = spec["reverse"] == true
        val easing = if (spec["easing"] != null) look.easing(spec["easing"]) else if (reverse) FastOutSlowInEasing else LinearEasing
        val duration = (spec["duration"] as? Number)?.toInt()?.coerceAtLeast(1) ?: 1000
        val s = transition.animateFloat(
            from.amount, to.amount,
            infiniteRepeatable(tween(duration, easing = easing), if (reverse) RepeatMode.Reverse else RepeatMode.Restart, StartOffset((spec["delay"] as? Number)?.toInt() ?: 0)),
        )
        out[property] = Prop(to.percent || from.percent) { s.value }
    }
    return out
}

/** A timeline's step: at [at] milliseconds, move to [values] over [duration] with [easing]. */
internal class Step(val at: Long, val values: Map<String, Length>, val duration: Int, val easing: Any?)

internal fun steps(value: Any?): List<Step> = (value as? List<*>).orEmpty().filterIsInstance<Map<*, *>>().map { s ->
    Step(
        at = (s["at"] as? Number)?.toLong()?.coerceAtLeast(0) ?: 0,
        values = (s["values"] as? Map<*, *>).orEmpty().mapNotNull { (k, v) -> length(v)?.let { k.toString() to it } }.toMap(),
        duration = (s["duration"] as? Number)?.toInt()?.coerceAtLeast(0) ?: 300,
        easing = s["easing"],
    )
}.sortedBy { it.at }

/** The properties [values]' `timeline` moves, played when first drawn and whenever its `trigger` changes. */
@Composable
private fun timeline(values: Map<*, *>, node: Map<*, *>, reduced: Boolean): Map<String, Prop> {
    val look = LocalLook.current
    val steps = remember(values["timeline"]) { steps(values["timeline"]) }
    if (steps.isEmpty()) return emptyMap()
    val properties = remember(steps) { steps.flatMap { it.values.keys }.distinct() }
    fun start(p: String): Float = (node[p] as? Number)?.toFloat() ?: if (p.startsWith("scale") || p == "alpha") 1f else 0f
    val anims = remember(properties) { properties.associateWith { Animatable(start(it)) } }
    val percent = remember(steps) { properties.associateWith { p -> steps.any { it.values[p]?.percent == true } } }
    val repeat = when (val r = values["repeat"]) {
        true -> Int.MAX_VALUE
        is Number -> r.toInt().coerceAtLeast(1)
        else -> 1
    }
    LaunchedEffect(steps, values["trigger"], reduced) {
        if (reduced) {
            for (s in steps) for ((p, v) in s.values) anims[p]?.snapTo(v.amount)
            return@LaunchedEffect
        }
        repeat(repeat) {
            for ((p, a) in anims) a.snapTo(start(p))
            coroutineScope {
                for (s in steps) launch {
                    delay(s.at)
                    for ((p, v) in s.values) launch { anims[p]?.animateTo(v.amount, tween(s.duration, easing = look.easing(s.easing))) }
                }
            }
        }
    }
    return anims.mapValues { (p, a) -> Prop(percent[p] == true) { a.value } }
}

/** What a scrolling container gives the [LocalScrollPosition] below it. */
@Composable
internal fun Scrolled(position: ScrollPosition?, content: @Composable () -> Unit) {
    if (position == null) content() else CompositionLocalProvider(LocalScrollPosition provides position) { content() }
}

/** Reports presses to [interactions] for something that isn't otherwise tappable, when [enabled], so `pressed` holds. */
internal fun Modifier.pressable(interactions: MutableInteractionSource, enabled: Boolean): Modifier =
    if (!enabled) this else pointerInput(interactions) {
        detectTapGestures(onPress = { at ->
            val press = PressInteraction.Press(at)
            interactions.emit(press)
            interactions.emit(if (tryAwaitRelease()) PressInteraction.Release(press) else PressInteraction.Cancel(press))
        })
    }

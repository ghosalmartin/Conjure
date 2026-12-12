package conjure

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/*
 * Gestures, as data, on any primitive, or any component, for the outermost primitive it draws:
 *
 * - `onLongPress` and `onDoubleTap`: actions, as `onTap` is, with what was pressed as `item`.
 * - `swipe`: {onSwipeLeft, onSwipeRight, onSwipeUp, onSwipeDown, threshold, follow, away, tilt}. A drag further than
 *   `threshold` dp (56), or a fling, performs the action for its direction. It drags only along the axes it has actions
 *   for, so a list still scrolls. It follows the finger unless `follow` is false, and springs back, or with `away`
 *   true, flies off the way it went first; `tilt` turns it by up to that many degrees as it goes.
 * - `draggable`: {axis: "horizontal", "vertical" or "both", route, snap, onRelease}. It moves with the finger; let go,
 *   it settles on the nearest of the `snap` points, taking the fling into account, numbers in dp along its axis, or
 *   [x, y] for both. Its position, {x, y, index}, index being the snap point's, is written at `route`, and `onRelease`
 *   is performed with the component and its `position` as `item`. Whatever the store holds at `route` moves it there.
 *
 * An action may make the device respond with a `haptic` step, "light", "medium", "heavy", "selection", "success" or
 * "warning", through the app's [Spellbook.haptics], or the platform's haptic feedback.
 */

/** Makes the device respond to touch: [perform] a `haptic` step's kind. */
public fun interface Haptics {
    public fun perform(kind: String)

    public companion object {
        public val None: Haptics = Haptics { }
    }
}

/** Gives [spellbook] the platform's haptic feedback, for `haptic` steps when the app gives none of its own. */
@Composable
internal fun PlatformHaptics(spellbook: Spellbook) {
    val feedback = LocalHapticFeedback.current
    spellbook.feedback = remember(feedback) {
        Haptics { kind ->
            feedback.performHapticFeedback(
                when (kind) {
                    "light" -> HapticFeedbackType.SegmentFrequentTick
                    "heavy" -> HapticFeedbackType.LongPress
                    "selection" -> HapticFeedbackType.SegmentTick
                    "success" -> HapticFeedbackType.Confirm
                    "warning", "error" -> HapticFeedbackType.Reject
                    else -> HapticFeedbackType.ContextClick
                },
            )
        }
    }
}

/**
 * Which way a swipe went, "Left", "Right", "Up" or "Down", from how far it moved, [dx] and [dy] in dp, and how fast,
 * [vx] and [vy] in dp a second; null if it went less than [threshold] and wasn't a fling of at least [fling].
 */
internal fun swipeDirection(dx: Float, dy: Float, vx: Float, vy: Float, threshold: Float, fling: Float = 800f): String? {
    val horizontal = abs(dx) >= abs(dy)
    val d = if (horizontal) dx else dy
    val v = if (horizontal) vx else vy
    val sign = when {
        abs(d) >= threshold -> d
        abs(v) >= fling && d * v >= 0 -> v
        else -> return null
    }
    return if (horizontal) (if (sign < 0) "Left" else "Right") else (if (sign < 0) "Up" else "Down")
}

/** The index of the point in [points] nearest where [position] would come to rest, flung at [velocity] a second. */
internal fun nearest(points: List<Offset>, position: Offset, velocity: Offset, projection: Float = 0.12f): Int {
    if (points.isEmpty()) return -1
    val rest = position + velocity * projection
    return points.indices.minBy { i -> hypot(points[i].x - rest.x, points[i].y - rest.y) }
}

/** The snap points of a draggable along [axis], in dp. */
internal fun snapPoints(value: Any?, axis: String): List<Offset> = (value as? List<*>).orEmpty().mapNotNull { p ->
    when {
        p is Number && axis == "vertical" -> Offset(0f, p.toFloat())
        p is Number -> Offset(p.toFloat(), 0f)
        p is List<*> -> Offset((p.getOrNull(0) as? Number)?.toFloat() ?: 0f, (p.getOrNull(1) as? Number)?.toFloat() ?: 0f)
        p is Map<*, *> -> Offset((p["x"] as? Number)?.toFloat() ?: 0f, (p["y"] as? Number)?.toFloat() ?: 0f)
        else -> null
    }
}

/** A position written by a draggable, or given to it, as an offset in dp. */
internal fun position(value: Any?, axis: String): Offset? = when (value) {
    is Number -> if (axis == "vertical") Offset(0f, value.toFloat()) else Offset(value.toFloat(), 0f)
    is Map<*, *> -> Offset((value["x"] as? Number)?.toFloat() ?: 0f, (value["y"] as? Number)?.toFloat() ?: 0f)
    else -> null
}

/** The gestures [carried] asks for: a swipe and dragging, with [element] as `item` for their actions. */
@Composable
internal fun Modifier.gestures(carried: Map<*, *>, element: Any?, disabled: Boolean): Modifier {
    if (disabled) return this
    var m = this
    (carried["draggable"] as? Map<*, *>)?.let { m = m.draggable(it, element) }
    (carried["swipe"] as? Map<*, *>)?.let { m = m.swipe(it, element) }
    return m
}

private suspend fun androidx.compose.ui.input.pointer.PointerInputScope.drag(
    axis: String,
    start: () -> Unit,
    end: () -> Unit,
    moved: (PointerInputChange, Offset) -> Unit,
) = when (axis) {
    "horizontal" -> detectHorizontalDragGestures(onDragStart = { start() }, onDragEnd = end, onDragCancel = end) { c, d -> c.consume(); moved(c, Offset(d, 0f)) }
    "vertical" -> detectVerticalDragGestures(onDragStart = { start() }, onDragEnd = end, onDragCancel = end) { c, d -> c.consume(); moved(c, Offset(0f, d)) }
    else -> detectDragGestures(onDragStart = { start() }, onDragEnd = end, onDragCancel = end) { c, d -> c.consume(); moved(c, d) }
}

@Composable
private fun Modifier.swipe(spec: Map<*, *>, element: Any?): Modifier {
    val perform = rememberPerform()
    val look = LocalLook.current
    val scope = rememberCoroutineScope()
    // Read when a drag ends, not when it began: the gesture outlives compositions with newer values.
    val current by rememberUpdatedState(spec)
    val item by rememberUpdatedState(element)
    val threshold by rememberUpdatedState((look.dp(spec["threshold"]) ?: 56.dp).value)
    val follow by rememberUpdatedState(spec["follow"] != false)
    val tilt = (spec["tilt"] as? Number)?.toFloat() ?: 0f
    val sideways = "onSwipeLeft" in spec || "onSwipeRight" in spec
    val upright = "onSwipeUp" in spec || "onSwipeDown" in spec
    val axis = if (sideways && !upright) "horizontal" else if (upright && !sideways) "vertical" else "both"
    val offset = remember { Animatable(Offset.Zero, Offset.VectorConverter) }
    val total = remember { arrayOf(Offset.Zero) }
    val tracker = remember { VelocityTracker() }
    val back = spring<Offset>(Spring.DampingRatioMediumBouncy, Spring.StiffnessMediumLow)
    return pointerInput(axis) {
        drag(
            axis,
            start = { tracker.resetTracking(); total[0] = Offset.Zero },
            end = {
                val v = tracker.calculateVelocity()
                val d = total[0]
                val direction = swipeDirection(d.x / density, d.y / density, v.x / density, v.y / density, threshold)
                val action = direction?.let { current["onSwipe$it"] }
                if (action != null) perform(action, item)
                scope.launch {
                    if (action != null && current["away"] == true) {
                        val far = when (direction) {
                            "Left" -> Offset(-size.width * 1.5f, offset.value.y)
                            "Right" -> Offset(size.width * 1.5f, offset.value.y)
                            "Up" -> Offset(offset.value.x, -size.height * 1.5f)
                            else -> Offset(offset.value.x, size.height * 1.5f)
                        }
                        offset.animateTo(far, spring(stiffness = Spring.StiffnessMediumLow))
                        offset.snapTo(Offset.Zero)
                    } else offset.animateTo(Offset.Zero, back)
                }
            },
        ) { change, amount ->
            tracker.addPosition(change.uptimeMillis, change.position)
            total[0] += amount
            if (follow) scope.launch { offset.snapTo(offset.value + amount) }
        }
    }.graphicsLayer {
        translationX = offset.value.x
        translationY = offset.value.y
        if (tilt != 0f && size.width > 0) rotationZ = (offset.value.x / size.width).coerceIn(-1f, 1f) * tilt
    }
}

@Composable
private fun Modifier.draggable(spec: Map<*, *>, element: Any?): Modifier {
    val perform = rememberPerform()
    val spellbook = LocalSpellbook.current
    val scope = rememberCoroutineScope()
    val current by rememberUpdatedState(spec)
    val item by rememberUpdatedState(element)
    val axis = spec["axis"]?.toString() ?: "both"
    val path = spec["route"]?.toString()
    val stored = if (path != null) valueAt(path) else null
    val offset = remember { Animatable(Offset.Zero, Offset.VectorConverter) }
    val scale = LocalDensity.current.density
    var dragging by remember { mutableStateOf(false) }
    val tracker = remember { VelocityTracker() }
    // How far it has been dragged: positions inside it move with it, so its speed is tracked from this instead.
    val dragged = remember { arrayOf(Offset.Zero) }
    val settle = spring<Offset>(Spring.DampingRatioMediumBouncy, Spring.StiffnessMediumLow)
    // Whatever the store says, it goes to, when not being dragged.
    LaunchedEffect(stored) {
        val at = position(stored, axis) ?: return@LaunchedEffect
        if (!dragging) offset.animateTo(at * scale, settle)
    }
    return offset { IntOffset(offset.value.x.roundToInt(), offset.value.y.roundToInt()) }.pointerInput(axis) {
        drag(
            axis,
            start = { tracker.resetTracking(); dragged[0] = Offset.Zero; dragging = true },
            end = {
                dragging = false
                val v = tracker.calculateVelocity()
                val points = snapPoints(current["snap"], axis)
                val here = offset.value / density
                val index = nearest(points, here, Offset(v.x, v.y) / density)
                val rest = if (index >= 0) points[index] else here
                scope.launch { offset.animateTo(rest * density, settle) }
                val position = mapOf("x" to rest.x.toDouble(), "y" to rest.y.toDouble(), "index" to index.takeIf { it >= 0 })
                current["route"]?.toString()?.let { scope.launch { spellbook.set(route(it), position) } }
                current["onRelease"]?.let { perform(it, ((item as? Map<*, *>).orEmpty()) + ("position" to position)) }
            },
        ) { change, amount ->
            dragged[0] += amount
            tracker.addPosition(change.uptimeMillis, dragged[0])
            scope.launch { offset.snapTo(offset.value + amount) }
        }
    }
}

/** A sheet that follows a drag down, and goes back with [dismiss] if let go far or fast enough. */
@Composable
internal fun Modifier.dragToDismiss(dismiss: () -> Unit): Modifier {
    val offset = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val tracker = remember { VelocityTracker() }
    return pointerInput(Unit) {
        detectVerticalDragGestures(
            onDragStart = { tracker.resetTracking() },
            onDragEnd = {
                val v = tracker.calculateVelocity().y
                if (offset.value > size.height / 3f || v > 1200f) {
                    scope.launch { offset.animateTo(size.height.toFloat()); dismiss() }
                } else scope.launch { offset.animateTo(0f, spring(Spring.DampingRatioMediumBouncy)) }
            },
            onDragCancel = { scope.launch { offset.animateTo(0f) } },
        ) { change, amount ->
            change.consume()
            tracker.addPosition(change.uptimeMillis, change.position)
            scope.launch { offset.snapTo((offset.value + amount).coerceAtLeast(0f)) }
        }
    }.graphicsLayer { translationY = offset.value }
}

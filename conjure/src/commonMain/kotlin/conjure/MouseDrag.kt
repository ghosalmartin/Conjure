package conjure

import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.gestures.FlingBehavior
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.ScrollableDefaults
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Whether a mouse drags lists, pagers and scrolling rows and columns, as a finger does. Compose leaves dragging to
 * touch, and a mouse to its wheel; on desktop, where there's no touch, that leaves nothing to drag with.
 */
internal expect val scrollsByMouseDrag: Boolean

/**
 * Scrolls [state] along [orientation] as a mouse drags it, where [scrollsByMouseDrag], and flings it with [fling] when
 * let go, so that a pager snaps to a page as it does after a swipe. A drag takes the axis it moves along most once it
 * passes the touch slop: one along the other axis is left to whatever scrolls that way, so a row inside a column
 * scrolls one way and the column the other. What a drag scrolls isn't tapped when it is let go.
 */
@Composable
internal fun Modifier.mouseDrag(state: ScrollableState, orientation: Orientation, fling: FlingBehavior = ScrollableDefaults.flingBehavior()): Modifier =
    if (!scrollsByMouseDrag) this else mouseDragging(state, orientation, fling)

internal fun Modifier.mouseDragging(state: ScrollableState, orientation: Orientation, fling: FlingBehavior): Modifier =
    pointerInput(state, orientation, fling) {
        coroutineScope {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                if (down.type != PointerType.Mouse) return@awaitEachGesture
                val tracker = VelocityTracker()
                tracker.addPosition(down.uptimeMillis, down.position)
                var dragging = false
                var x = 0f
                var y = 0f
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Main)
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (!change.pressed) break
                    // Something inside took it, as a row inside this column does for a drag along the row.
                    if (change.isConsumed) { if (dragging) break else return@awaitEachGesture }
                    val moved = change.position - change.previousPosition
                    tracker.addPosition(change.uptimeMillis, change.position)
                    if (!dragging) {
                        x += moved.x
                        y += moved.y
                        if (abs(x) + abs(y) < viewConfiguration.touchSlop) continue
                        val along = if (orientation == Orientation.Vertical) abs(y) > abs(x) else abs(x) > abs(y)
                        if (!along) return@awaitEachGesture
                        dragging = true
                        // Holding the state stops a fling still under way.
                        launch { state.scroll(MutatePriority.UserInput) {} }
                    }
                    state.dispatchRawDelta(-(if (orientation == Orientation.Vertical) moved.y else moved.x))
                    change.consume()
                }
                if (!dragging) return@awaitEachGesture
                val velocity = tracker.calculateVelocity().let { if (orientation == Orientation.Vertical) it.y else it.x }
                launch { state.scroll { with(fling) { performFling(-velocity) } } }
            }
        }
    }

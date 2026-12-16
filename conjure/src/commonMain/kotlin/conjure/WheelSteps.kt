package conjure

import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

/**
 * Where a list that snaps is, and how to move it, for [wheelSteps]: [position] in items, 2.25 a quarter of the way past
 * the third; [step] to settle on an item; [follow] to move by pixels as the wheel turns.
 */
internal class Stepping(val position: () -> Float, val count: () -> Int, val step: suspend (Int) -> Unit, val follow: (Float) -> Float)

internal fun LazyListState.stepping(): Stepping = Stepping(
    position = {
        val first = layoutInfo.visibleItemsInfo.firstOrNull()
        if (first == null) firstVisibleItemIndex.toFloat()
        else first.index + (-first.offset).toFloat() / (first.size + layoutInfo.mainAxisItemSpacing).coerceAtLeast(1)
    },
    count = { layoutInfo.totalItemsCount },
    step = { animateScrollToItem(it) },
    follow = { dispatchRawDelta(it) },
)

internal fun PagerState.stepping(): Stepping = Stepping(
    position = { currentPage + currentPageOffsetFraction },
    count = { pageCount },
    step = { animateScrollToPage(it) },
    follow = { dispatchRawDelta(it) },
)

/**
 * A list that snaps, scrolled with a wheel or a trackpad, where [scrollsByMouseDrag]: it follows the wheel as it turns,
 * and once it stops, settles on the next item the way it turned, as a swipe would. Left to Compose, each notch moves
 * it less than half an item and it snaps back to where it was, so a wheel turned slowly never gets past the first.
 */
@Composable
internal fun Modifier.wheelSteps(stepping: Stepping, orientation: Orientation): Modifier =
    if (!scrollsByMouseDrag) this else wheelStepping(stepping, orientation)

internal fun Modifier.wheelStepping(stepping: Stepping, orientation: Orientation): Modifier =
    pointerInput(stepping, orientation) {
        val notch = WHEEL_NOTCH.toPx()
        coroutineScope {
            var turned = 0f
            var settling: Job? = null
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    if (event.type != PointerEventType.Scroll) continue
                    val change = event.changes.firstOrNull() ?: continue
                    val delta = if (orientation == Orientation.Vertical) change.scrollDelta.y else change.scrollDelta.x
                    if (delta == 0f) continue
                    change.consume()
                    settling?.cancel()
                    stepping.follow(delta * notch)
                    turned += delta
                    settling = launch {
                        delay(SETTLE_AFTER)
                        val at = stepping.position()
                        val target = if (turned > 0) floor(at).toInt() + 1 else ceil(at).toInt() - 1
                        turned = 0f
                        stepping.step(target.coerceIn(0, (stepping.count() - 1).coerceAtLeast(0)))
                    }
                }
            }
        }
    }

/** [wheelSteps] for a list that snaps, as its `snap` says; one that doesn't scrolls freely, as Compose scrolls it. */
@Composable
internal fun Modifier.snapSteps(node: Map<*, *>, state: LazyListState, orientation: Orientation): Modifier =
    if (node["snap"] != true) this else wheelSteps(androidx.compose.runtime.remember(state) { state.stepping() }, orientation)

/** How far one notch of a wheel moves a list before it settles. */
private val WHEEL_NOTCH = 48.dp

/** How long after the wheel last turned a list settles, in milliseconds: long enough to tell a turn has ended. */
private const val SETTLE_AFTER = 120L

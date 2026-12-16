package conjure

import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.snapping.SnapPosition
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** A wheel turned slowly, a notch at a time, steps through a list that snaps one item a notch. */
@OptIn(ExperimentalComposeUiApi::class)
class WheelStepsTest {
    private var time = 0L
    private var scene: ImageComposeScene? = null

    @AfterTest
    fun close() { scene?.close() }

    private fun frames(n: Int) = repeat(n) { time += 16_000_000; scene!!.render(time); Thread.sleep(16) }

    private fun notch(delta: Float) {
        scene!!.sendPointerEvent(PointerEventType.Scroll, Offset(200f, 150f), scrollDelta = Offset(delta, 0f), type = PointerType.Mouse)
        frames(60)
    }

    @Test
    fun `a list that snaps`() {
        val state = LazyListState()
        scene = ImageComposeScene(412, 300, Density(1f)) {
            LazyRow(Modifier.wheelStepping(state.stepping(), Orientation.Horizontal), state, horizontalArrangement = Arrangement.spacedBy(16.dp),
                flingBehavior = rememberSnapFlingBehavior(state, SnapPosition.Start)) { items(4) { Box(Modifier.size(240.dp, 300.dp)) } }
        }
        frames(2)
        val seen = ArrayList<Int>()
        repeat(4) { notch(1f); seen += state.firstVisibleItemIndex }
        repeat(2) { notch(-1f); seen += state.firstVisibleItemIndex }
        // Forward to the end, where it stays, past the start of the third; then back, to the start of the third, and
        // the second.
        assertEquals(listOf(1, 2, 2, 2, 2, 1), seen)
        assertEquals(0, state.firstVisibleItemScrollOffset)
    }

    @Test
    fun `a pager`() {
        val state = PagerState { 5 }
        scene = ImageComposeScene(400, 300, Density(1f)) {
            HorizontalPager(state, Modifier.wheelStepping(state.stepping(), Orientation.Horizontal)) { Box(Modifier.size(400.dp, 300.dp)) }
        }
        frames(2)
        val seen = ArrayList<Int>()
        repeat(3) { notch(1f); seen += state.currentPage }
        notch(-1f); seen += state.currentPage
        assertEquals(listOf(1, 2, 3, 2), seen)
        assertEquals(0f, state.currentPageOffsetFraction, 0.01f)
    }
}

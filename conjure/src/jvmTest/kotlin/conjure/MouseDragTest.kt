package conjure

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.ScrollableDefaults
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A mouse drags lists as a finger does: a column of rows, 400 by 400, each row 100 high. */
@OptIn(ExperimentalComposeUiApi::class)
class MouseDragTest {

    private val column = LazyListState()
    private val row = LazyListState()
    private val tapped = ArrayList<Int>()
    private var time = 0L
    private val scene = ImageComposeScene(400, 400, Density(1f)) {
        val fling = ScrollableDefaults.flingBehavior()
        LazyColumn(Modifier.mouseDragging(column, Orientation.Vertical, fling), column) {
            item {
                LazyRow(Modifier.fillMaxWidth().height(100.dp).mouseDragging(row, Orientation.Horizontal, fling), row) {
                    items(20) { Box(Modifier.size(100.dp)) }
                }
            }
            items(50) { i -> Box(Modifier.fillMaxWidth().height(100.dp).clickable { tapped += i }) }
        }
    }

    @AfterTest
    fun close() = scene.close()

    private fun frame() { time += 16_000_000; scene.render(time) }

    private fun drag(from: Offset, by: Offset, steps: Int = 10) {
        scene.sendPointerEvent(PointerEventType.Press, from, type = PointerType.Mouse, buttons = PointerButtons(isPrimaryPressed = true), timeMillis = time / 1_000_000)
        for (i in 1..steps) {
            frame()
            scene.sendPointerEvent(PointerEventType.Move, from + by * (i / steps.toFloat()), type = PointerType.Mouse, buttons = PointerButtons(isPrimaryPressed = true), timeMillis = time / 1_000_000)
        }
        frame()
        scene.sendPointerEvent(PointerEventType.Release, from + by, type = PointerType.Mouse, buttons = PointerButtons(), timeMillis = time / 1_000_000)
        repeat(60) { frame() }
    }

    @Test
    fun `a drag up scrolls the column down, and taps nothing`() {
        frame()
        drag(Offset(200f, 350f), Offset(0f, -250f))
        assertTrue(column.firstVisibleItemIndex >= 2, "scrolled to ${column.firstVisibleItemIndex}")
        assertEquals(emptyList(), tapped)
        assertEquals(0, row.firstVisibleItemIndex)
    }

    @Test
    fun `a drag along the row scrolls the row, not the column`() {
        frame()
        drag(Offset(350f, 50f), Offset(-250f, 10f))
        assertTrue(row.firstVisibleItemIndex >= 2, "row scrolled to ${row.firstVisibleItemIndex}")
        assertEquals(0, column.firstVisibleItemIndex)
        assertEquals(0, column.firstVisibleItemScrollOffset)
    }

    @Test
    fun `a click still taps`() {
        frame()
        drag(Offset(200f, 250f), Offset.Zero, steps = 1)
        assertEquals(listOf(1), tapped)
    }
}

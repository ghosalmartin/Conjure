package conjure

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.time.Duration

/** How the framework is doing, counted on the main thread, where components are drawn. */
public object Metrics {
    /** Components drawn from templates now. */
    public var live: Int = 0
        internal set

    /** Results computed for components, since the start. */
    public var computes: Long = 0
        internal set

    private var firstTotal = 0L
    private var firstCount = 0
    private var firstWorst = 0L

    internal fun firstValue(took: Duration) {
        val ms = took.inWholeMilliseconds
        firstTotal += ms
        firstCount++
        if (ms > firstWorst) firstWorst = ms
    }

    /** The mean and worst time, in milliseconds, from a component appearing to its first result, since the last call. */
    internal fun takeFirst(): Pair<Long, Long> {
        val result = (if (firstCount == 0) 0L else firstTotal / firstCount) to firstWorst
        firstTotal = 0; firstCount = 0; firstWorst = 0
        return result
    }
}

/** Frames a second, components drawn from templates, results a second, and how long new components wait for theirs. */
@Composable
public fun PerformanceOverlay(modifier: Modifier = Modifier) {
    var frames by remember { mutableStateOf(0) }
    var text by remember { mutableStateOf("") }
    var small by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { while (isActive) withFrameNanos { frames++ } }
    LaunchedEffect(Unit) {
        var computes = Metrics.computes
        var seen = 0
        while (isActive) {
            delay(1_000)
            val (mean, worst) = Metrics.takeFirst()
            text = "${frames - seen} fps\n${Metrics.live} live\n${Metrics.computes - computes}/s computed\nfirst ${mean}ms, worst ${worst}ms"
            seen = frames
            computes = Metrics.computes
        }
    }
    Column(modifier.padding(6.dp).background(Color(0xCC000000), RoundedCornerShape(6.dp)).clickable { small = !small }.padding(6.dp)) {
        Text(if (small) text.substringBefore('\n') else text, color = Color(0xFF7CFFB2), fontSize = 10.sp, fontFamily = FontFamily.Monospace, lineHeight = 12.sp)
    }
}

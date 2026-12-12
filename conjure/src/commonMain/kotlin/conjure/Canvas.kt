package conjure

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.DrawStyle
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer

/*
 * The `canvas` primitive: `draw`, a list of commands, drawn in order, each a map with a `shape`:
 *
 * - {shape: "rect", x, y, width, height, corners}
 * - {shape: "circle", x, y, radius}: x and y are its centre
 * - {shape: "oval", x, y, width, height}
 * - {shape: "line", from: [x, y], to: [x, y]}
 * - {shape: "points", points: [[x, y], …], closed}: a polyline, or a polygon when closed
 * - {shape: "arc", x, y, width, height, start, sweep, center}: angles in degrees, clockwise from three o'clock
 * - {shape: "path", d: "M0 0 L24 24 Z", viewBox: [24, 24]}: SVG path data, scaled from its viewBox to the canvas
 * - {shape: "text", x, y, text, style, and any value of a text style}
 * - {shape: "group", translate: [x, y], rotate, scale, scaleX, scaleY, pivot: [x, y], draw: [...]}: commands drawn moved,
 *   turned or sized, about the pivot, the canvas's centre unless given
 * - {shape: "repeat", count, translate: [x, y], rotate, pivot, draw: [...]}: commands drawn `count` times, each time
 *   moved and turned one step further, for ticks, patterns and dials
 *
 * Positions and sizes are dp, or strings such as "50%": of the canvas's width for x and widths, its height for y and
 * heights, and the smaller of the two for radii. Every command takes `fill`, a colour or {colors, direction}, or
 * `stroke`, {width, color, cap: "round", "square" or "butt", dash: [on, off]}, and `alpha`. Lists in `draw` are
 * flattened and nulls dropped, so commands can be put together with expressions. Commands can `animate`, and paths,
 * points and lines can be `trim`med; see Animation.
 */
@Composable
internal fun ContentCanvas(node: Map<*, *>, modifier: Modifier) {
    val look = LocalLook.current
    val measurer = rememberTextMeasurer()
    // Commands with `animate` move their numbers; see Animation.
    val commands = moving(remember(node["draw"]) { flattened(node["draw"]) })
    Canvas(modifier) { for (command in commands) draw(command, look, measurer) }
}

private fun flattened(value: Any?): List<Map<*, *>> = when (value) {
    is List<*> -> value.flatMap { flattened(it) }
    is Map<*, *> -> listOf(value)
    else -> emptyList()
}

private fun DrawScope.draw(c: Map<*, *>, look: Look, measurer: TextMeasurer) {
    fun x(v: Any?) = length(v, size.width)
    fun y(v: Any?) = length(v, size.height)
    fun r(v: Any?) = length(v, size.minDimension)
    fun point(v: Any?) = (v as? List<*>)?.let { Offset(x(it.getOrNull(0)), y(it.getOrNull(1))) } ?: Offset.Zero
    val alpha = (c["alpha"] as? Number)?.toFloat() ?: 1f
    val stroke = c["stroke"] as? Map<*, *>
    val style: DrawStyle = if (stroke != null) Stroke(
        width = length(stroke["width"] ?: 1, size.minDimension),
        cap = when (stroke["cap"]) { "round" -> StrokeCap.Round; "square" -> StrokeCap.Square; else -> StrokeCap.Butt },
        join = if (stroke["cap"] == "round") StrokeJoin.Round else StrokeJoin.Miter,
        pathEffect = (stroke["dash"] as? List<*>)?.mapNotNull { (it as? Number)?.toFloat()?.times(density) }?.takeIf { it.size >= 2 }
            ?.let { PathEffect.dashPathEffect(it.toFloatArray()) },
    ) else Fill
    val paint = stroke?.get("color") ?: c["fill"]
    val brush: Brush = look.gradient(paint) ?: androidx.compose.ui.graphics.SolidColor(look.colour(paint) ?: Color.White)

    when (c["shape"]) {
        "rect" -> {
            val corners = r(c["corners"] ?: 0)
            drawRoundRect(brush, Offset(x(c["x"]), y(c["y"])), Size(x(c["width"] ?: "100%"), y(c["height"] ?: "100%")), CornerRadius(corners, corners), alpha = alpha, style = style)
        }
        "circle" -> drawCircle(brush, r(c["radius"] ?: "50%"), Offset(x(c["x"] ?: "50%"), y(c["y"] ?: "50%")), alpha = alpha, style = style)
        "oval" -> drawOval(brush, Offset(x(c["x"]), y(c["y"])), Size(x(c["width"] ?: "100%"), y(c["height"] ?: "100%")), alpha = alpha, style = style)
        "line" -> drawLine(brush, point(c["from"]), point(c["to"]).let { end -> (c["trim"] as? Number)?.toFloat()?.let { t -> point(c["from"]) + (end - point(c["from"])) * t.coerceIn(0f, 1f) } ?: end }, (style as? Stroke)?.width ?: density, (style as? Stroke)?.cap ?: StrokeCap.Butt, (style as? Stroke)?.pathEffect, alpha)
        "points" -> {
            val points = (c["points"] as? List<*>).orEmpty().map { point(it) }
            if (points.size >= 2) drawPath(trimmed(Path().apply {
                moveTo(points[0].x, points[0].y)
                for (p in points.drop(1)) lineTo(p.x, p.y)
                if (c["closed"] == true) close()
            }, c["trim"]), brush, alpha, style)
        }
        "arc" -> drawArc(
            brush, (c["start"] as? Number)?.toFloat() ?: 0f, (c["sweep"] as? Number)?.toFloat() ?: 360f, c["center"] == true,
            Offset(x(c["x"]), y(c["y"])), Size(x(c["width"] ?: "100%"), y(c["height"] ?: "100%")), alpha, style,
        )
        "path" -> {
            val path = runCatching { PathParser().parsePathString(c["d"]?.toString().orEmpty()).toPath() }.getOrNull()?.let { trimmed(it, c["trim"]) } ?: return
            val box = c["viewBox"] as? List<*>
            val bw = (box?.getOrNull(0) as? Number)?.toFloat()
            val bh = (box?.getOrNull(1) as? Number)?.toFloat()
            if (bw != null && bh != null) scale(size.width / bw, size.height / bh, Offset.Zero) { drawPath(path, brush, alpha, scaled(style, size.width / bw)) }
            else scale(density, density, Offset.Zero) { drawPath(path, brush, alpha, scaled(style, density)) }
        }
        "text" -> {
            val values = look.textValues(c)
            val text = c["text"]?.toString().orEmpty().let { if (values["uppercase"] == true) it.uppercase() else it }
            val styled = look.textStyle(values).let { if (paint != null && stroke == null) it.copy(color = look.colour(paint) ?: it.color) else it }
            drawText(measurer, text, Offset(x(c["x"]), y(c["y"])), styled)
        }
        "group" -> {
            val shift = point(c["translate"])
            val pivot = (c["pivot"] as? List<*>)?.let { point(it) } ?: center
            translate(shift.x, shift.y) {
                rotate((c["rotate"] as? Number)?.toFloat() ?: 0f, pivot) {
                    val s = (c["scale"] as? Number)?.toFloat() ?: 1f
                    val sx = (c["scaleX"] as? Number)?.toFloat() ?: s
                    val sy = (c["scaleY"] as? Number)?.toFloat() ?: s
                    scale(sx, sy, pivot) { for (child in flattened(c["draw"])) draw(child, look, measurer) }
                }
            }
        }
        "repeat" -> {
            val count = (c["count"] as? Number)?.toInt()?.coerceIn(0, 10_000) ?: 0
            val step = point(c["translate"])
            val turn = (c["rotate"] as? Number)?.toFloat() ?: 0f
            val pivot = (c["pivot"] as? List<*>)?.let { point(it) } ?: center
            val children = flattened(c["draw"])
            for (i in 0 until count) translate(step.x * i, step.y * i) {
                rotate(turn * i, pivot) { for (child in children) draw(child, look, measurer) }
            }
        }
    }
}

/** A stroke drawn inside a scaled path keeps its width on screen. */
private fun scaled(style: DrawStyle, by: Float): DrawStyle = if (style is Stroke) Stroke(style.width / by, style.miter, style.cap, style.join, style.pathEffect) else style

private fun DrawScope.length(value: Any?, of: Float): Float = when (value) {
    is Number -> value.toFloat() * density
    is String -> if (value.endsWith("%")) (value.removeSuffix("%").toFloatOrNull() ?: 0f) / 100f * of else (value.toFloatOrNull() ?: 0f) * density
    else -> 0f
}

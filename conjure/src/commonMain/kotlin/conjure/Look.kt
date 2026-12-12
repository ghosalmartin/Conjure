package conjure

import kotlin.math.sin
import kotlin.math.cos
import kotlin.math.abs
import kotlin.math.PI
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.Shader
import androidx.compose.ui.graphics.LinearGradientShader
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Offset
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

/**
 * The design tokens content defines at `themes.common`, with `themes.<platform>` over them, and how primitives read values with them. Wherever a primitive takes a
 * colour, a size, a shape or a text style, it takes either the value itself or the name of a token:
 *
 * - `colors`: names to colours, `"#RRGGBB"` or `"#AARRGGBB"`, or to other names. `"accent/40"` is accent at 40% opacity.
 * - `spacing`: names to sizes in dp, for padding, margins, spacing, widths and heights.
 * - `shapes`: names to shapes: `{"type": "rounded", "corners": 12}`, with corners as a number or
 *   `{topStart, topEnd, bottomEnd, bottomStart}`; `{"type": "cut", "corners": 8}`; `{"type": "circle"}`; `{"type": "pill"}`;
 *   `{"type": "rectangle"}`.
 * - `typography`: names to text styles: `size`, `weight` (100 to 900, or a name), `lineHeight`, `spacing` (letter spacing,
 *   in em), `family` ("sans", "serif", "mono", "cursive", or a family the app names in [LocalFonts]), `italic`, `decoration` ("underline", "lineThrough"),
 *   `uppercase` and `color`. A style may name another as `base`, and take its values for any it doesn't give.
 * - `transitions`: names to transitions, `push` and `tab` among them, for navigation to use by default.
 */
@Immutable
public class Look(internal val theme: Map<*, *>, private val fonts: Map<String, FontFamily> = emptyMap()) {
    private val colors = theme["colors"] as? Map<*, *> ?: emptyMap<Any, Any>()
    private val spacing = theme["spacing"] as? Map<*, *> ?: emptyMap<Any, Any>()
    private val shapes = theme["shapes"] as? Map<*, *> ?: emptyMap<Any, Any>()
    private val typography = theme["typography"] as? Map<*, *> ?: emptyMap<Any, Any>()
    private val transitions = theme["transitions"] as? Map<*, *> ?: emptyMap<Any, Any>()

    /** The theme's `components`, by type, for [styled]. */
    internal val styles: Map<String, List<Style>> by lazy { styles(theme["components"]) }

    /** Named transitions, for navigation: see [Navigator]. */
    internal fun transitions(): Map<*, *> = transitions

    /** A colour, from hex or a token's name, with an opacity after a slash. */
    public fun colour(value: Any?): Color? = colour(value, 0)

    private fun colour(value: Any?, depth: Int): Color? {
        val text = value as? String ?: return null
        if (depth > 8) return null
        val name = text.substringBefore('/')
        val alpha = text.substringAfter('/', "").toFloatOrNull()?.let { it / 100f }
        val base = if (name.startsWith("#")) hex(name) else colour(colors[name], depth + 1)
        return if (base != null && alpha != null) base.copy(alpha = alpha) else base
    }

    /** A size in dp, as a number or a spacing token's name. */
    public fun dp(value: Any?): Dp? = when (value) {
        is Number -> value.toDouble().dp
        is String -> (spacing[value] as? Number)?.toDouble()?.dp
        else -> null
    }

    /** Padding, as one size for every side, or {horizontal, vertical, start, top, end, bottom}, each a size. */
    public fun padding(value: Any?): PaddingValues = when (value) {
        is Map<*, *> -> {
            fun side(key: String, axis: String) = dp(value[key] ?: value[axis] ?: value["all"]) ?: 0.dp
            PaddingValues(side("start", "horizontal"), side("top", "vertical"), side("end", "horizontal"), side("bottom", "vertical"))
        }
        else -> dp(value)?.let { PaddingValues(it) } ?: PaddingValues(0.dp)
    }

    /** A shape, as a token's name or a spec; with neither, `corners` alone rounds a rectangle. Null for none. */
    public fun shape(value: Any?, corners: Any? = null): Shape? {
        val spec = when (value) {
            is String -> shapes[value] as? Map<*, *>
            is Map<*, *> -> value
            else -> null
        } ?: return dp(corners)?.let { RoundedCornerShape(it) }
        val radius = spec["corners"]
        return when (spec["type"]) {
            "circle" -> CircleShape
            "pill" -> RoundedCornerShape(50)
            "rectangle" -> RectangleShape
            "cut" -> corners(radius, ::CutCornerShape)
            else -> corners(radius, ::RoundedCornerShape)
        }
    }

    private fun <S : Shape> corners(value: Any?, make: (Dp, Dp, Dp, Dp) -> S): S = when (value) {
        is Map<*, *> -> make(dp(value["topStart"]) ?: 0.dp, dp(value["topEnd"]) ?: 0.dp, dp(value["bottomEnd"]) ?: 0.dp, dp(value["bottomStart"]) ?: 0.dp)
        else -> (dp(value) ?: 0.dp).let { make(it, it, it, it) }
    }

    /** A gradient: {colors, direction: "vertical" or "horizontal"}. */
    public fun gradient(value: Any?): Brush? {
        // A name is one of the theme's `gradients`.
        val spec = (if (value is String) (theme["gradients"] as? Map<*, *>)?.get(value) else value) as? Map<*, *> ?: return null
        val colours = (spec["colors"] as? List<*>).orEmpty().mapNotNull { colour(it) }
        if (colours.size < 2) return null
        // Where each colour sits, from 0 to 1; evenly spaced if not given.
        val at = (spec["stops"] as? List<*>)?.mapNotNull { (it as? Number)?.toFloat() }?.takeIf { it.size == colours.size }
        val stops = colours.indices.map { i -> (at?.get(i) ?: (i.toFloat() / (colours.size - 1))) to colours[i] }.toTypedArray()
        if (spec["type"] == "radial") return Brush.radialGradient(*stops)
        // An angle as CSS has it: 0 towards the top, 90 towards the end, 180, the default, towards the bottom.
        val angle = (spec["angle"] as? Number)?.toDouble() ?: when (spec["direction"]) {
            "horizontal" -> 90.0
            else -> 180.0
        }
        return angled(angle, stops)
    }

    private fun angled(degrees: Double, stops: Array<Pair<Float, Color>>): Brush = object : ShaderBrush() {
        override fun createShader(size: Size): Shader {
            val radians = degrees * PI / 180
            val dx = sin(radians).toFloat()
            val dy = -cos(radians).toFloat()
            // As CSS does, the line is long enough that the corners get the first and last colours.
            val half = (abs(size.width * dx) + abs(size.height * dy)) / 2
            val centre = Offset(size.width / 2, size.height / 2)
            return LinearGradientShader(
                from = centre - Offset(dx * half, dy * half),
                to = centre + Offset(dx * half, dy * half),
                colors = stops.map { it.second },
                colorStops = stops.map { it.first },
            )
        }
    }

    /** A text's values: its own, and for any it doesn't give, those of its `style`, and the style's `base`, in turn. */
    public fun textValues(node: Map<*, *>): Map<*, *> {
        // A `weight` under 100 is the share of a row or column it takes, not how bold it is: font weights run 100 to 900.
        val layout = (node["weight"] as? Number)?.let { it.toDouble() < 100 } == true
        var merged: Map<Any?, Any?> = if (layout) node.toMap() - "weight" else node.toMap()
        var style: Any? = node["style"] ?: "body"
        var depth = 0
        while (style is String && depth++ < 8) {
            val values = typography[style] as? Map<*, *> ?: break
            merged = values.toMap() + merged
            style = values["base"]
        }
        return merged
    }

    /** The text style that [textValues] describes. */
    public fun textStyle(values: Map<*, *>): TextStyle = TextStyle(
        color = colour(values["color"]) ?: colour("text") ?: Color.White,
        fontSize = (values["size"] as? Number)?.toDouble()?.sp ?: 14.sp,
        fontWeight = weight(values["weight"]),
        fontStyle = if (values["italic"] == true) FontStyle.Italic else FontStyle.Normal,
        fontFamily = when (val family = values["family"]) {
            in fonts -> fonts[family]
            "serif" -> FontFamily.Serif
            "mono" -> FontFamily.Monospace
            "cursive" -> FontFamily.Cursive
            "sans" -> FontFamily.SansSerif
            else -> FontFamily.Default
        },
        letterSpacing = (values["spacing"] as? Number)?.toDouble()?.em ?: TextUnit.Unspecified,
        lineHeight = (values["lineHeight"] as? Number)?.toDouble()?.sp ?: TextUnit.Unspecified,
        textDecoration = when (values["decoration"]) {
            "underline" -> TextDecoration.Underline
            "lineThrough" -> TextDecoration.LineThrough
            else -> null
        },
        textAlign = when (values["textAlign"]) {
            "center" -> TextAlign.Center
            "end" -> TextAlign.End
            else -> TextAlign.Unspecified
        },
    )

    private fun weight(value: Any?): FontWeight = when (value) {
        is Number -> FontWeight(value.toInt().coerceIn(1, 1000))
        "thin" -> FontWeight.Thin
        "light" -> FontWeight.Light
        "medium" -> FontWeight.Medium
        "semibold" -> FontWeight.SemiBold
        "bold" -> FontWeight.Bold
        "black" -> FontWeight.Black
        else -> FontWeight.Normal
    }

    private fun hex(text: String): Color? {
        val hex = text.removePrefix("#")
        val argb = when (hex.length) {
            6 -> "FF$hex"
            8 -> hex
            else -> return null
        }.toLongOrNull(16) ?: return null
        return Color(argb.toInt())
    }
}

/**
 * Font families the app bundles, by name, for a text style's `family`: its brand's typefaces, say, from Compose
 * resources or the platform's own. Give them around [SpellbookProvider] or [Conjure].
 */
public val LocalFonts: androidx.compose.runtime.ProvidableCompositionLocal<Map<String, FontFamily>> =
    androidx.compose.runtime.staticCompositionLocalOf { emptyMap() }

/** The look of everything below: the theme's tokens, read by every primitive. */
public val LocalLook = compositionLocalOf { Look(emptyMap<Any, Any>()) }

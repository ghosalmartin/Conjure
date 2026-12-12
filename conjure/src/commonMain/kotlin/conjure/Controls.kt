package conjure

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.distinctUntilChanged

/*
 * Controls bound to the store, as every input is (see Binding), and forms. Each draws its `label`, and below it its
 * `error` (inside a form, the form's error for it once touched) or `helper`, and takes `disabled`. Colours are the
 * theme's: `accent` for what is on or chosen, through Material where Material draws the control (see [Material]).
 *
 * - `toggle`, a switch, and `checkbox`: true or false.
 * - `radio`: one of its `options`, a list of {label, value}, or of values that are their own labels, one under another.
 * - `segmented`: one of its `options`, side by side in a track, `color` (accent) behind the chosen one.
 * - `picker`: one of its `options`, from a menu under it, showing `placeholder` until one is chosen.
 * - `slider`: a number from `min` to `max` (0 to 1), in steps of `step` if given, showing the value unless `showValue`
 *   is false; `suffix` follows it.
 * - `stepper`: a number from `min` to `max`, in steps of `step` (1), with buttons to lower and raise it.
 * - `datePicker`: a date, as an ISO 8601 date such as "1990-05-14", from a calendar in a dialog, between `min` and
 *   `max`, each such a date; `timePicker`: a time, as "13:45", from a clock in a dialog, `is24Hour` unless false.
 *   `confirm` and `cancel` are the dialog's buttons' words.
 */

/** The primitives for input, by type. */
internal val inputs: Map<String, Renderer> = mapOf(
    "field" to { node -> Field(node) },
    "form" to { node -> Form(node) },
    "toggle" to { node -> Check(node, "toggle") },
    "checkbox" to { node -> Check(node, "checkbox") },
    "radio" to { node -> Radio(node) },
    "segmented" to { node -> Segmented(node) },
    "picker" to { node -> Picker(node) },
    "slider" to { node -> SliderInput(node) },
    "stepper" to { node -> Stepper(node) },
    "datePicker" to { node -> DateInput(node) },
    "timePicker" to { node -> TimeInput(node) },
)

/**
 * A form: `{"type": "form", "id": "signup", "fields": [...], "rules": [...], "onSubmit": action, "values": {...}}`.
 * It draws `fields` (or `children`) in a column, with `spacing`, and keeps its state at `forms.<id>`; see Forms.
 * `values` are what it starts with, and what a reset puts back.
 */
@Composable
private fun Form(node: Map<*, *>) {
    val id = node["id"]?.toString() ?: return Problem("A form needs an id")
    val spellbook = LocalSpellbook.current
    val look = LocalLook.current
    val rules = (node["rules"] as? List<*>).orEmpty().filterIsInstance<Map<*, *>>()
    val spec = remember(rules, node["onSubmit"], node["values"]) { FormSpec(rules, node["onSubmit"], node["values"] as? Map<*, *>) }
    DisposableEffect(spellbook, id, spec) {
        spellbook.forms.declare(id, spec)
        onDispose { spellbook.forms.forget(id, spec) }
    }
    LaunchedEffect(spellbook, id, spec) {
        spellbook.start(id, spec)
        spellbook.stored(formRoute(id, "values")).distinctUntilChanged().collect { spellbook.validate(id) }
    }
    CompositionLocalProvider(LocalForm provides FormScope(id)) {
        Column(node.modifierFor(), verticalArrangement = Arrangement.spacedBy(look.dp(node["spacing"]) ?: 0.dp)) {
            CompositionLocalProvider(LocalSlot provides Slot.InColumn(this), LocalPending provides null, LocalCarried provides null) {
                Render(node["fields"] ?: node["children"])
            }
        }
    }
}

/** An input's label, its control, and the error or helper under it. */
@Composable
private fun Labelled(node: Map<*, *>, content: @Composable () -> Unit) {
    val look = LocalLook.current
    val error = errorOf(node)
    val helper = error ?: (node["helper"] as? String)?.takeIf { it.isNotBlank() }
    val disabled = node["disabled"] == true
    Column((node - "label").modifierFor().let { if (disabled) it.alpha(0.4f) else it }.semantics { error?.let { error(it) } }, verticalArrangement = Arrangement.spacedBy(look.dp(node["gap"]) ?: 6.dp)) {
        Material(content)
        if (helper != null) Helper(helper, error != null, node)
    }
}

@Composable
private fun LabelText(node: Map<*, *>, modifier: Modifier = Modifier) {
    val look = LocalLook.current
    val label = (node["label"] as? String)?.takeIf { it.isNotBlank() } ?: return
    Text(label, style = look.textStyle(look.textValues(styleOf(node["labelStyle"] ?: "body", node["labelColor"]))), modifier = modifier)
}

/** A toggle or a checkbox: the whole row, label and all, turns it on and off. */
@Composable
private fun Check(node: Map<*, *>, type: String) {
    val bound = rememberBound(node, type, false)
    val on = bound.value == true
    val enabled = node["disabled"] != true
    Labelled(node) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(on, enabled = enabled, role = if (type == "toggle") Role.Switch else Role.Checkbox) {
                bound.set(it)
                bound.report()
            },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (type == "toggle") {
                LabelText(node, Modifier.weight(1f))
                Switch(on, onCheckedChange = null, enabled = enabled)
            } else {
                Checkbox(on, onCheckedChange = null, enabled = enabled)
                LabelText(node, Modifier.weight(1f))
            }
        }
    }
}

/** An option, as {label, value} or a value that is its own label. */
private class Option(val label: String, val value: Any?, val disabled: Boolean)

private fun options(node: Map<*, *>): List<Option> = (node["options"] as? List<*>).orEmpty().map { o ->
    if (o is Map<*, *>) Option(plain(o["label"] ?: o["value"]), o["value"] ?: o["label"], o["disabled"] == true)
    else Option(plain(o), o, false)
}

@Composable
private fun Radio(node: Map<*, *>) {
    val look = LocalLook.current
    val bound = rememberBound(node, "radio", null)
    val enabled = node["disabled"] != true
    Labelled(node) {
        Column(Modifier.selectableGroup()) {
            LabelText(node.toMap() + ("labelStyle" to (node["labelStyle"] ?: "label")), Modifier.semantics { heading() })
            for (option in options(node)) {
                val chosen = bound.value == option.value
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(chosen, enabled = enabled && !option.disabled, role = Role.RadioButton) {
                        bound.set(option.value)
                        bound.report()
                    },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    RadioButton(chosen, onClick = null, enabled = enabled && !option.disabled)
                    Text(option.label, style = look.textStyle(look.textValues(styleOf("body", null))))
                }
            }
        }
    }
}

@Composable
private fun Segmented(node: Map<*, *>) {
    val look = LocalLook.current
    val bound = rememberBound(node, "segmented", null)
    val enabled = node["disabled"] != true
    val shape = look.shape(node["segmentShape"] ?: "pill") ?: RectangleShape
    Labelled(node) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            LabelText(node.toMap() + ("labelStyle" to (node["labelStyle"] ?: "caption")) + ("labelColor" to (node["labelColor"] ?: "muted")))
            Row(
                Modifier.fillMaxWidth().clip(look.shape(node["trackShape"] ?: "pill") ?: RectangleShape)
                    .background(look.colour(node["track"] ?: "raised") ?: look.colour("surface") ?: androidx.compose.ui.graphics.Color.Transparent)
                    .padding(4.dp).selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                for (option in options(node)) {
                    val chosen = bound.value == option.value
                    val colour = if (chosen) look.colour(node["color"] ?: "accent") else null
                    Box(
                        Modifier.weight(1f).heightIn(min = 40.dp).clip(shape)
                            .let { m -> colour?.let { m.background(it, shape) } ?: m }
                            .selectable(chosen, enabled = enabled && !option.disabled, role = Role.Tab) {
                                bound.set(option.value)
                                bound.report()
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(option.label, style = look.textStyle(look.textValues(styleOf("label", if (chosen) node["onColor"] ?: "onAccent" else node["textColor"] ?: "muted"))))
                    }
                }
            }
        }
    }
}

@Composable
private fun Picker(node: Map<*, *>) {
    val look = LocalLook.current
    val bound = rememberBound(node, "picker", null)
    val enabled = node["disabled"] != true
    var open by remember { mutableStateOf(false) }
    val all = options(node)
    val chosen = all.firstOrNull { it.value == bound.value }
    val error = errorOf(node)
    Labelled(node) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            LabelText(node.toMap() + ("labelStyle" to (node["labelStyle"] ?: "caption")) + ("labelColor" to (node["labelColor"] ?: "muted")), Modifier.clearAndSetSemantics {})
            Box {
                Row(
                    Modifier.box(look, boxOf(node, open, error != null) - "padding").clickable(enabled = enabled, role = Role.DropdownList) { open = true }
                        .semantics {
                            (node["label"] as? String)?.let { contentDescription = it }
                            stateDescription = chosen?.label ?: node["placeholder"]?.toString().orEmpty()
                        }
                        .padding(look.padding(boxOf(node, open, error != null)["padding"])),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val style = look.textStyle(look.textValues(node))
                    Text(chosen?.label ?: node["placeholder"]?.toString().orEmpty(), style = if (chosen == null) style.copy(color = look.colour(node["placeholderColor"]) ?: style.color.copy(alpha = 0.5f)) else style, modifier = Modifier.weight(1f))
                    Text("▾", style = style.copy(color = look.colour("muted") ?: style.color))
                }
                DropdownMenu(open, onDismissRequest = { open = false }) {
                    for (option in all) DropdownMenuItem(
                        text = { Text(option.label, style = look.textStyle(look.textValues(styleOf("body", null)))) },
                        onClick = {
                            open = false
                            bound.set(option.value)
                            bound.report()
                        },
                        enabled = !option.disabled,
                    )
                }
            }
        }
    }
}

@Composable
private fun SliderInput(node: Map<*, *>) {
    val look = LocalLook.current
    val min = (node["min"] as? Number)?.toFloat() ?: 0f
    val max = (node["max"] as? Number)?.toFloat()?.coerceAtLeast(min) ?: maxOf(min, 1f)
    val step = (node["step"] as? Number)?.toFloat()?.takeIf { it > 0f }
    val bound = rememberBound(node, "slider", min.toDouble())
    val value = (bound.value as? Number)?.toFloat()?.coerceIn(min, max) ?: min
    val shown = plain(value.toDouble()) + (node["suffix"]?.toString() ?: "")
    Labelled(node) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                LabelText(node, Modifier.weight(1f).clearAndSetSemantics {})
                if (node["showValue"] != false) Text(shown, style = look.textStyle(look.textValues(styleOf("label", "accent"))), modifier = Modifier.clearAndSetSemantics {})
            }
            Slider(
                value,
                onValueChange = { bound.set(snapped(it, min, max, step).toDouble()) },
                onValueChangeFinished = { bound.report() },
                valueRange = min..max,
                steps = if (step != null) (((max - min) / step).toInt() - 1).coerceAtLeast(0) else 0,
                enabled = node["disabled"] != true,
                modifier = Modifier.semantics {
                    (node["label"] as? String)?.let { contentDescription = it }
                    stateDescription = shown
                },
            )
        }
    }
}

/** [value] on the nearest step from [min], within [min] and [max]. */
internal fun snapped(value: Float, min: Float, max: Float, step: Float?): Float {
    if (step == null) return value.coerceIn(min, max)
    val steps = kotlin.math.round((value - min) / step)
    // Rounded to the step's own precision, so 0.1 steps don't drift to 0.30000001.
    val snapped = min + steps * step
    return (kotlin.math.round(snapped * 1e4f) / 1e4f).coerceIn(min, max)
}

@Composable
private fun Stepper(node: Map<*, *>) {
    val look = LocalLook.current
    val min = (node["min"] as? Number)?.toDouble() ?: Double.NEGATIVE_INFINITY
    val max = (node["max"] as? Number)?.toDouble() ?: Double.POSITIVE_INFINITY
    val step = (node["step"] as? Number)?.toDouble()?.takeIf { it > 0 } ?: 1.0
    val bound = rememberBound(node, "stepper", if (min.isFinite()) min else 0.0)
    val value = (bound.value as? Number)?.toDouble() ?: if (min.isFinite()) min else 0.0
    val enabled = node["disabled"] != true
    val shown = plain(value) + (node["suffix"]?.toString() ?: "")
    fun change(by: Double) {
        val next = (value + by).coerceIn(min, max)
        if (next == value) return
        bound.set(kotlin.math.round(next * 1e4) / 1e4)
        bound.report()
    }
    @Composable
    fun Button(glyph: String, words: String, can: Boolean, by: Double) {
        Box(
            Modifier.size(40.dp).clip(look.shape("circle") ?: RectangleShape)
                .background(look.colour(node["buttonColor"] ?: "raised") ?: androidx.compose.ui.graphics.Color.Transparent)
                .clickable(enabled = enabled && can, role = Role.Button) { change(by) }
                .semantics { contentDescription = words }
                .alpha(if (enabled && can) 1f else 0.4f),
            contentAlignment = Alignment.Center,
        ) { Text(glyph, style = look.textStyle(look.textValues(styleOf("subtitle", "text")))) }
    }
    Labelled(node) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics(mergeDescendants = false) { stateDescription = shown },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            LabelText(node, Modifier.weight(1f))
            val words = (node["buttonLabels"] as? List<*>)?.map { it.toString() } ?: listOf("Decrease", "Increase")
            Button("−", words.getOrElse(0) { "Decrease" }, value > min, -step)
            Text(shown, style = look.textStyle(look.textValues(styleOf("label", "text"))), modifier = Modifier.semantics { stateDescription = shown })
            Button("+", words.getOrElse(1) { "Increase" }, value < max, step)
        }
    }
}

/** A box showing a date or time, [shown], or its placeholder, which calls [open] when tapped. */
@Composable
private fun Opener(node: Map<*, *>, shown: String?, open: () -> Unit) {
    val look = LocalLook.current
    val error = errorOf(node)
    val box = boxOf(node, false, error != null)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        LabelText(node.toMap() + ("labelStyle" to (node["labelStyle"] ?: "caption")) + ("labelColor" to (node["labelColor"] ?: "muted")), Modifier.clearAndSetSemantics {})
        Row(
            Modifier.box(look, box - "padding").clickable(enabled = node["disabled"] != true, role = Role.Button) { open() }
                .semantics {
                    (node["label"] as? String)?.let { contentDescription = it }
                    stateDescription = shown ?: node["placeholder"]?.toString().orEmpty()
                }
                .padding(look.padding(box["padding"])),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val style = look.textStyle(look.textValues(node))
            Text(shown ?: node["placeholder"]?.toString().orEmpty(), style = if (shown == null) style.copy(color = look.colour(node["placeholderColor"]) ?: style.color.copy(alpha = 0.5f)) else style, modifier = Modifier.weight(1f))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DateInput(node: Map<*, *>) {
    val bound = rememberBound(node, "datePicker", null)
    val iso = (bound.value as? String)?.takeIf { epochDay(it) != null }
    var open by remember { mutableStateOf(false) }
    Labelled(node) {
        Opener(node, iso) { open = true }
        if (open) {
            val first = (node["min"] as? String)?.let(::epochDay)
            val last = (node["max"] as? String)?.let(::epochDay)
            val range = (first?.let { isoDate(it).take(4).toInt() } ?: 1900)..(last?.let { isoDate(it).take(4).toInt() } ?: 2100)
            val state = rememberDatePickerState(
                initialSelectedDateMillis = iso?.let(::epochDay)?.times(DAY),
                yearRange = range,
                selectableDates = object : SelectableDates {
                    override fun isSelectableDate(utcTimeMillis: Long): Boolean {
                        val day = utcTimeMillis.floorDiv(DAY)
                        return (first == null || day >= first) && (last == null || day <= last)
                    }
                    override fun isSelectableYear(year: Int): Boolean = year in range
                },
            )
            DatePickerDialog(
                onDismissRequest = { open = false },
                confirmButton = {
                    TextButton(onClick = {
                        open = false
                        state.selectedDateMillis?.let {
                            bound.set(isoDate(it.floorDiv(DAY)))
                            bound.report()
                        }
                    }) { Text(node["confirm"]?.toString() ?: "OK") }
                },
                dismissButton = { TextButton(onClick = { open = false }) { Text(node["cancel"]?.toString() ?: "Cancel") } },
            ) { DatePicker(state) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TimeInput(node: Map<*, *>) {
    val bound = rememberBound(node, "timePicker", null)
    val time = (bound.value as? String)?.let(::clock)
    var open by remember { mutableStateOf(false) }
    Labelled(node) {
        Opener(node, time?.let { isoTime(it.first, it.second) }) { open = true }
        if (open) {
            val state = rememberTimePickerState(time?.first ?: 12, time?.second ?: 0, is24Hour = node["is24Hour"] != false)
            AlertDialog(
                onDismissRequest = { open = false },
                confirmButton = {
                    TextButton(onClick = {
                        open = false
                        bound.set(isoTime(state.hour, state.minute))
                        bound.report()
                    }) { Text(node["confirm"]?.toString() ?: "OK") }
                },
                dismissButton = { TextButton(onClick = { open = false }) { Text(node["cancel"]?.toString() ?: "Cancel") } },
                text = { TimePicker(state) },
            )
        }
    }
}

private const val DAY = 86_400_000L

/** The ISO 8601 date, such as "1990-05-14", [day] days after 1970-01-01. */
internal fun isoDate(day: Long): String {
    // Days to a civil date, after Howard Hinnant's algorithm, for any day, before 1970 too.
    val z = day + 719_468
    val era = z.floorDiv(146_097)
    val doe = z - era * 146_097
    val yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365
    val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
    val mp = (5 * doy + 2) / 153
    val d = doy - (153 * mp + 2) / 5 + 1
    val m = if (mp < 10) mp + 3 else mp - 9
    val y = yoe + era * 400 + if (m <= 2) 1 else 0
    return "${y.toString().padStart(4, '0')}-${m.toString().padStart(2, '0')}-${d.toString().padStart(2, '0')}"
}

/** The days after 1970-01-01 of [iso], an ISO 8601 date or the date of a date and time; null if it isn't one. */
internal fun epochDay(iso: String): Long? {
    val match = Regex("""^(-?\d{4,})-(\d{2})-(\d{2})""").find(iso.trim()) ?: return null
    val (ys, ms, ds) = match.destructured
    val y0 = ys.toLong()
    val m = ms.toInt()
    val d = ds.toInt()
    if (m !in 1..12 || d < 1 || d > daysIn(y0, m)) return null
    val y = if (m <= 2) y0 - 1 else y0
    val era = y.floorDiv(400)
    val yoe = y - era * 400
    val mp = if (m > 2) m - 3 else m + 9
    val doy = (153 * mp + 2) / 5 + d - 1
    val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
    return era * 146_097 + doe - 719_468
}

private fun daysIn(year: Long, month: Int): Int = when (month) {
    2 -> if (year % 4 == 0L && (year % 100 != 0L || year % 400 == 0L)) 29 else 28
    4, 6, 9, 11 -> 30
    else -> 31
}

/** A time as "13:45". */
internal fun isoTime(hour: Int, minute: Int): String = "${hour.toString().padStart(2, '0')}:${minute.toString().padStart(2, '0')}"

/** The hour and minute of [iso], such as "13:45" or "13:45:30"; null if it isn't a time. */
internal fun clock(iso: String): Pair<Int, Int>? {
    val match = Regex("""^(\d{1,2}):(\d{2})""").find(iso.trim()) ?: return null
    val (h, m) = match.destructured
    return (h.toInt() to m.toInt()).takeIf { it.first in 0..23 && it.second in 0..59 }
}

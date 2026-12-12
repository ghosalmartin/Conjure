package conjure

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/**
 * A text input, bound to the store as every input is (see Binding): `{"type": "field", "bind": "user.email"}`.
 *
 * - `label` above it, `placeholder` inside it while it is empty, and below it, `error`, or else `helper`. Inside a form,
 *   a field without an `error` shows the form's error for it, once touched or after a submit is attempted.
 * - `keyboard`: "text", "email", "number", "decimal", "phone", "url", "password" or "search"; `capitalisation`: "none",
 *   "characters", "words" or "sentences"; `autocorrect`, a boolean.
 * - `secure` hides what is typed, and `reveal` adds a button to show it; `autofill` says what it holds, for the
 *   platform to fill in: "email", "username", "newUsername", "password", "newPassword", "name", "givenName",
 *   "familyName", "phone", "postalCode", "address", "birthDate" or "oneTimeCode".
 * - `lines`, 1 unless set, and `maxLines`; `maxLength`, in characters.
 * - `imeAction`: "done", "next", "search", "send" or "go". "next" moves focus to the next field; the others put the
 *   keyboard away. Either way `onSubmit` is performed, with the field and its `value` as `item`.
 * - `leading` and `trailing`: components drawn inside the box, before and after the text.
 * - `focus`, the id `{"focus": id}` steps know it by: its `id`, name or route unless given. The field focused is kept at
 *   `forms.focused`.
 *
 * It is styled through the theme like anything else, and `themes.*.components.field` can style every field. The text
 * takes `style` and any value of a text style; `labelStyle`, `helperStyle` and `placeholderColor` the rest. `box`
 * draws the box around the text: `background`, `shape` (or `corners`), `border` and `padding`, over a raised, bordered
 * box; `focusBox` and `errorBox` go over it when focused or in error. `"box": false` draws the text alone.
 *
 * As before, `text` is where an unbound field starts, and `onChange` is performed on every change, with the text as
 * `item`.
 */
@Composable
internal fun Field(node: Map<*, *>) {
    val look = LocalLook.current
    val spellbook = LocalSpellbook.current
    val perform = rememberPerform()
    val write = rememberWrite()
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val bound = rememberBound(node, "field", "")
    val text = plain(bound.value)
    var selection by remember { mutableStateOf(TextRange(text.length)) }
    var composition by remember { mutableStateOf<TextRange?>(null) }
    var focused by remember { mutableStateOf(false) }
    var revealed by remember { mutableStateOf(false) }
    val requester = remember { FocusRequester() }
    val focusId = (node["focus"] ?: bound.id)?.toString()

    // A text field reports the change once the person pauses, not on every key.
    var typed by remember { mutableStateOf(false) }
    LaunchedEffect(text, typed) {
        if (!typed) return@LaunchedEffect
        delay(REPORT_AFTER)
        typed = false
        bound.report()
    }
    LaunchedEffect(focusId) {
        spellbook.forms.focus.collect { target ->
            when {
                target == null -> if (focused) { focusManager.clearFocus(); keyboard?.hide() }
                target == focusId -> runCatching { requester.requestFocus() }
            }
        }
    }

    val secure = node["secure"] == true || node["keyboard"] == "password"
    val lines = (node["lines"] as? Number)?.toInt()?.coerceAtLeast(1) ?: 1
    val maxLines = (node["maxLines"] as? Number)?.toInt()?.coerceAtLeast(lines) ?: lines
    val maxLength = (node["maxLength"] as? Number)?.toInt()
    val ime = imeAction(node["imeAction"], node["keyboard"])
    val label = (node["label"] as? String)?.takeIf { it.isNotBlank() }
    val error = errorOf(node)
    val helper = error ?: (node["helper"] as? String)?.takeIf { it.isNotBlank() }
    val style = look.textStyle(look.textValues(node))

    val submit = {
        when (ime) {
            ImeAction.Next -> focusManager.moveFocus(FocusDirection.Next)
            ImeAction.Default, ImeAction.None -> Unit
            else -> { focusManager.clearFocus(); keyboard?.hide() }
        }
        node["onSubmit"]?.let { perform(it, node.toMap() + ("value" to text)) }
        Unit
    }
    val autofill = contentType(node["autofill"])

    Column((node - "label").modifierFor(), verticalArrangement = Arrangement.spacedBy(look.dp(node["gap"]) ?: 6.dp)) {
        if (label != null) Text(label, style = look.textStyle(look.textValues(styleOf(node["labelStyle"] ?: "caption", node["labelColor"] ?: "muted"))), modifier = Modifier.clearAndSetSemantics {})
        BasicTextField(
            value = TextFieldValue(text, TextRange(selection.start.coerceIn(0, text.length), selection.end.coerceIn(0, text.length)), composition?.takeIf { it.max <= text.length }),
            onValueChange = { next ->
                val limited = if (maxLength != null && next.text.length > maxLength) next.text.take(maxLength) else next.text
                selection = next.selection
                composition = next.composition
                if (limited != text) {
                    typed = true
                    bound.set(limited)
                }
            },
            singleLine = lines == 1 && maxLines == 1,
            minLines = lines,
            maxLines = maxLines,
            textStyle = style,
            cursorBrush = SolidColor(look.colour(node["cursorColor"] ?: "accent") ?: style.color),
            visualTransformation = if (secure && !revealed) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = KeyboardOptions(
                capitalization = capitalisation(node["capitalisation"] ?: node["capitalization"]),
                autoCorrectEnabled = (node["autocorrect"] as? Boolean) ?: (node["keyboard"] !in listOf("email", "url", "password") && !secure),
                keyboardType = keyboardType(node["keyboard"], secure),
                imeAction = ime,
            ),
            keyboardActions = KeyboardActions(onDone = { submit() }, onGo = { submit() }, onNext = { submit() }, onSearch = { submit() }, onSend = { submit() }),
            modifier = Modifier.fillMaxWidth().focusRequester(requester)
                .onFocusChanged { state ->
                    if (state.isFocused == focused) return@onFocusChanged
                    focused = state.isFocused
                    if (focused) write("forms.focused", focusId)
                    else {
                        write("forms.focused", null)
                        if (typed) typed = false
                        bound.report()
                    }
                }
                .semantics {
                    label?.let { contentDescription = it }
                    error?.let { error(it) }
                    autofill?.let { contentType = it }
                },
            decorationBox = { inner ->
                val box = boxOf(node, focused, error != null)
                Row(Modifier.box(look, box), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(look.dp(node["spacing"]) ?: 8.dp)) {
                    node["leading"]?.let { Inside(it) }
                    Box(Modifier.weight(1f)) {
                        if (text.isEmpty()) Text(
                            node["placeholder"]?.toString().orEmpty(),
                            style = style.copy(color = look.colour(node["placeholderColor"]) ?: style.color.copy(alpha = 0.5f)),
                            maxLines = maxLines,
                        )
                        inner()
                    }
                    node["trailing"]?.let { Inside(it) }
                    if (secure && node["reveal"] == true) {
                        val words = (node["revealText"] as? List<*>)?.map { it.toString() } ?: listOf("Show", "Hide")
                        Text(
                            words.getOrElse(if (revealed) 1 else 0) { "" },
                            style = look.textStyle(look.textValues(styleOf("label", "accent"))),
                            modifier = Modifier.clip(MaterialTheme.shapes.small).clickable(role = Role.Button) { revealed = !revealed }.padding(4.dp),
                        )
                    }
                }
            },
        )
        if (helper != null) Helper(helper, error != null, node)
    }
}

/** How long a text field waits after the last key to report the change, in milliseconds. */
private const val REPORT_AFTER = 600L

/** Text under an input: its error, read out as it appears, or its helper. */
@Composable
internal fun Helper(text: String, error: Boolean, node: Map<*, *>) {
    val look = LocalLook.current
    val values = styleOf(node["helperStyle"] ?: "caption", if (error) node["errorColor"] ?: "danger" else node["helperColor"] ?: "muted")
    Text(text, style = look.textStyle(look.textValues(values)), modifier = if (error) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier)
}

/** A component drawn inside an input, such as an icon before its text. */
@Composable
internal fun Inside(component: Any?) {
    CompositionLocalProvider(LocalSlot provides Slot.None, LocalPending provides null, LocalCarried provides null) { Render(component) }
}

/** A text style's values: the style called [style], in [color]. */
internal fun styleOf(style: Any?, color: Any?): Map<String, Any?> = buildMap {
    put("style", style)
    if (color != null) put("color", color)
}

/** The box an input draws around its value: the default, its own `box`, then `focusBox` or `errorBox` over it. */
internal fun boxOf(node: Map<*, *>, focused: Boolean, error: Boolean): Map<*, *> {
    val own = node["box"]
    if (own == false) return emptyMap<Any, Any>()
    var box: Map<*, *> = DEFAULT_BOX + ((own as? Map<*, *>).orEmpty())
    if (focused) box += (node["focusBox"] as? Map<*, *>) ?: mapOf("border" to mapOf("width" to 2, "color" to "accent"))
    if (error) box += (node["errorBox"] as? Map<*, *>) ?: mapOf("border" to mapOf("width" to if (focused) 2 else 1, "color" to "danger"))
    return box
}

private val DEFAULT_BOX = mapOf(
    "background" to "raised",
    "shape" to "medium",
    "border" to mapOf("width" to 1, "color" to "line"),
    "padding" to mapOf("horizontal" to 14, "vertical" to 12),
    "minHeight" to 48,
)

/** Draws [box]: its `background`, `shape` or `corners`, `border`, `padding` and `minHeight`. */
internal fun Modifier.box(look: Look, box: Map<*, *>): Modifier {
    var m = this.fillMaxWidth()
    look.dp(box["minHeight"])?.let { m = m.heightIn(min = it) }
    val shape = look.shape(box["shape"], box["corners"]) ?: RectangleShape
    m = m.clip(shape)
    look.colour(box["background"])?.let { m = m.background(it, shape) }
    (box["border"] as? Map<*, *>)?.let { border -> look.colour(border["color"])?.let { m = m.border(look.dp(border["width"]) ?: 1.dp, it, shape) } }
    return m.padding(look.padding(box["padding"]))
}

/** [value] as text: nothing for null, and whole numbers without a decimal point. */
internal fun plain(value: Any?): String = when (value) {
    null -> ""
    is Double -> if (value % 1.0 == 0.0 && kotlin.math.abs(value) < 1e15) value.toLong().toString() else value.toString()
    is Float -> plain(value.toDouble())
    else -> value.toString()
}

private fun imeAction(value: Any?, keyboard: Any?): ImeAction = when (value) {
    "done" -> ImeAction.Done
    "next" -> ImeAction.Next
    "search" -> ImeAction.Search
    "send" -> ImeAction.Send
    "go" -> ImeAction.Go
    "previous" -> ImeAction.Previous
    "none" -> ImeAction.None
    else -> if (keyboard == "search") ImeAction.Search else ImeAction.Default
}

private fun keyboardType(value: Any?, secure: Boolean): KeyboardType = when (value) {
    "email" -> KeyboardType.Email
    "number" -> if (secure) KeyboardType.NumberPassword else KeyboardType.Number
    "decimal" -> KeyboardType.Decimal
    "phone" -> KeyboardType.Phone
    "url" -> KeyboardType.Uri
    "password" -> KeyboardType.Password
    else -> if (secure) KeyboardType.Password else KeyboardType.Text
}

private fun capitalisation(value: Any?): KeyboardCapitalization = when (value) {
    "characters" -> KeyboardCapitalization.Characters
    "words" -> KeyboardCapitalization.Words
    "sentences" -> KeyboardCapitalization.Sentences
    else -> KeyboardCapitalization.None
}

private fun contentType(value: Any?): ContentType? = when (value) {
    "email" -> ContentType.EmailAddress
    "username" -> ContentType.Username
    "newUsername" -> ContentType.NewUsername
    "password" -> ContentType.Password
    "newPassword" -> ContentType.NewPassword
    "name" -> ContentType.PersonFullName
    "givenName" -> ContentType.PersonFirstName
    "familyName" -> ContentType.PersonLastName
    "phone" -> ContentType.PhoneNumber
    "postalCode" -> ContentType.PostalCode
    "address" -> ContentType.PostalAddress
    "birthDate" -> ContentType.BirthDateFull
    "oneTimeCode" -> ContentType.SmsOtpCode
    else -> null
}

/**
 * Draws [content] with Material's colours taken from the look's tokens, so the controls Material draws, switches,
 * sliders, menus and pickers, follow the theme: `accent` and `onAccent`, `accentSoft`, `surface`, `raised`, `text`,
 * `muted`, `line`, `danger` and `onDanger`.
 */
@Composable
internal fun Material(content: @Composable () -> Unit) {
    val look = LocalLook.current
    val scheme = remember(look) {
        val surface = look.colour("surface") ?: Color(0xFF171A21)
        val base = if (surface.luminance() > 0.5f) lightColorScheme() else darkColorScheme()
        fun c(name: String, otherwise: Color) = look.colour(name) ?: otherwise
        val raised = c("raised", base.surfaceContainerHigh)
        base.copy(
            primary = c("accent", base.primary),
            onPrimary = c("onAccent", base.onPrimary),
            primaryContainer = c("accentSoft", base.primaryContainer),
            onPrimaryContainer = c("text", base.onPrimaryContainer),
            secondaryContainer = c("accentSoft", base.secondaryContainer),
            onSecondaryContainer = c("text", base.onSecondaryContainer),
            surface = surface,
            onSurface = c("text", base.onSurface),
            onSurfaceVariant = c("muted", base.onSurfaceVariant),
            surfaceContainerLowest = surface,
            surfaceContainerLow = surface,
            surfaceContainer = raised,
            surfaceContainerHigh = raised,
            surfaceContainerHighest = c("line", base.surfaceContainerHighest),
            surfaceVariant = raised,
            outline = c("line", base.outline),
            outlineVariant = c("line", base.outlineVariant),
            error = c("danger", base.error),
            onError = c("onDanger", base.onError),
        )
    }
    MaterialTheme(colorScheme = scheme, content = content)
}

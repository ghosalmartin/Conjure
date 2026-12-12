package conjure

import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription

/*
 * Accessibility, as data on every primitive. A primitive's `label` is what a screen reader says for it, in place of
 * what it shows, and `a11y` says the rest:
 *
 * - `label`, the same as the primitive's own `label`, and `hint`, what a tap does, said after it ("double tap to…");
 * - `role`: "button", "heading", "image", "link", "checkbox", "switch", "radio", "tab" or "dropdown";
 * - `heading`: true for a heading, which screen readers can jump between;
 * - `hidden`: true to hide it, and everything in it, from screen readers, as for decoration;
 * - `live`: "polite" or "assertive", for something whose changes are read out as they happen, such as an error;
 * - `selected`, true or false, and `stateDescription`, what state it is in, in words, such as "3 of 5".
 *
 * A primitive with a label or a role is read as one thing, with whatever is inside it, rather than piece by piece.
 */

/** What a screen reader says about [node]: its `a11y`, with its `label`, or nothing if it says nothing. */
internal class Accessible(
    val label: String?,
    val hint: String?,
    val role: String?,
    val heading: Boolean,
    val hidden: Boolean,
    val live: String?,
    val selected: Boolean?,
    val state: String?,
) {
    val says: Boolean get() = label != null || hint != null || role != null || heading || hidden || live != null || selected != null || state != null

    companion object {
        fun of(node: Map<*, *>): Accessible {
            val a11y = node["a11y"] as? Map<*, *> ?: emptyMap<Any, Any>()
            return Accessible(
                label = (a11y["label"] ?: node["label"])?.let { words(it) },
                hint = a11y["hint"]?.let { words(it) },
                role = a11y["role"]?.toString(),
                heading = a11y["heading"] == true || a11y["role"] == "heading",
                hidden = a11y["hidden"] == true,
                live = a11y["live"]?.toString(),
                selected = a11y["selected"] as? Boolean,
                state = a11y["stateDescription"]?.let { words(it) },
            )
        }

        private fun words(value: Any?): String? = when (value) {
            is List<*> -> value.joinToString("") { it?.toString().orEmpty() }
            else -> value?.toString()
        }?.takeIf { it.isNotBlank() }
    }
}

/** The semantics [node]'s `label` and `a11y` describe, for a screen reader. */
internal fun Modifier.accessible(node: Map<*, *>): Modifier {
    val a = Accessible.of(node)
    if (!a.says) return this
    if (a.hidden) return clearAndSetSemantics { hideFromAccessibility() }
    return semantics(mergeDescendants = a.label != null || a.role != null) {
        a.label?.let { contentDescription = it }
        role(a.role)?.let { role = it }
        if (a.heading) heading()
        when (a.live) {
            "polite" -> liveRegion = LiveRegionMode.Polite
            "assertive" -> liveRegion = LiveRegionMode.Assertive
        }
        a.selected?.let { selected = it }
        a.state?.let { stateDescription = it }
    }
}

/** The role a screen reader announces; a link is announced as a button, as Compose has no role for links. */
internal fun role(name: String?): Role? = when (name) {
    "button", "link" -> Role.Button
    "image" -> Role.Image
    "checkbox" -> Role.Checkbox
    "switch" -> Role.Switch
    "radio" -> Role.RadioButton
    "tab" -> Role.Tab
    "dropdown" -> Role.DropdownList
    else -> null
}

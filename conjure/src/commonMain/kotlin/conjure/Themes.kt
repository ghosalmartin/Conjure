package conjure

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf

/*
 * Themes, all at `themes`:
 *
 * - `themes.common`, the tokens every platform starts from, and `themes.<platform>` over them;
 * - named themes, such as `themes.dark` or `themes.festive`, each of which may `extend` another, and which are put
 *   over the platform's, chain and all, when `themes.current` names one;
 * - `themes.overrides` over everything, for what the user chooses, or new content sets, while the app runs.
 *
 * `themes.current` may be "system", to follow the system's dark mode: it is the theme `themes.system` names for each,
 * as `{"dark": "midnight", "light": "light"}`, or the platform's own for one it doesn't name.
 *
 * Every layer is merged deeply over the one below, so a theme says only what it changes.
 *
 * A component with a `theme` draws itself and everything inside it with that theme instead, such as a dark hero on a
 * light screen. And a theme's `components` give components values they don't give themselves, by selector:
 * `"button"` for every button, `"hero button"` for a button anywhere inside a hero. Where selectors give the same
 * value, the longer wins, and a component's own values win over all of them.
 */

/** Every theme as content holds them, and the platform, to make a [Look] for any theme by name. */
internal class Themes(private val all: Map<*, *>, private val platform: String) {

    /** The theme [current] names, `themes.current`: itself, or for "system", the one `themes.system` gives for [dark] mode. */
    fun named(current: String?, dark: Boolean): String? =
        if (current != SYSTEM) current else (all[SYSTEM] as? Map<*, *>)?.get(if (dark) "dark" else "light")?.toString()

    /** The look with [name] over the platform's, or the platform's when [name] is null. */
    fun look(name: String?): Look = Look(theme(name))

    fun theme(name: String?): Map<*, *> {
        val base = deepMerged(all["common"] as? Map<*, *> ?: emptyMap<Any, Any>(), all[platform] as? Map<*, *> ?: emptyMap<Any, Any>())
        val chosen = chain(name).fold(base) { theme, layer -> deepMerged(theme, layer) }
        return deepMerged(chosen, all["overrides"] as? Map<*, *> ?: emptyMap<Any, Any>())
    }

    /** [name]'s theme and those it extends, the furthest first, without going round in circles. */
    private fun chain(name: String?): List<Map<*, *>> {
        val layers = ArrayDeque<Map<*, *>>()
        val seen = mutableSetOf<String>()
        var next = name
        while (next != null && seen.add(next) && seen.size <= MAX_CHAIN) {
            val theme = all[next] as? Map<*, *> ?: break
            layers.addFirst(theme - "extends")
            next = theme["extends"]?.toString()
        }
        return layers
    }

    private companion object {
        const val MAX_CHAIN = 16
        const val SYSTEM = "system"
    }
}

internal val LocalThemes = staticCompositionLocalOf<Themes?> { null }

/** Draws [content] with the theme called [name], if there is such a theme. */
@Composable
internal fun Themed(name: String, content: @Composable () -> Unit) {
    val themes = LocalThemes.current ?: return content()
    val look = remember(themes, name) { themes.look(name) }
    CompositionLocalProvider(LocalLook provides look) { content() }
}

/** [node] with the values the look's `components` give a component of [type] where it is, under its own. */
internal fun Look.styled(type: String, node: Map<*, *>, lineage: List<Map<String, Any?>>): Map<*, *> {
    val styles = theme["components"] as? Map<*, *> ?: return node
    val ancestors = lineage.map { it["type"]?.toString() }
    val matching = styles.entries
        .mapNotNull { (selector, values) -> (values as? Map<*, *>)?.let { selector.toString().split(' ').filter(String::isNotBlank) to it } }
        .filter { (parts, _) -> parts.lastOrNull() == type && inOrder(parts.dropLast(1), ancestors) }
        .sortedBy { (parts, _) -> parts.size }
    if (matching.isEmpty()) return node
    return matching.fold(emptyMap<Any?, Any?>()) { values, (_, more) -> values + more } + node
}

/** Whether [wanted] all appear in [ancestors], in that order, not necessarily next to each other. */
private fun inOrder(wanted: List<String>, ancestors: List<String?>): Boolean {
    var i = 0
    for (a in ancestors) if (i < wanted.size && a == wanted[i]) i++
    return i == wanted.size
}

/** [over] merged into [base] at every depth: maps merge, anything else in [over] replaces. */
internal fun deepMerged(base: Map<*, *>, over: Map<*, *>): Map<*, *> = (base.keys + over.keys).associateWith { key ->
    val a = base[key]
    val b = over[key]
    if (a is Map<*, *> && b is Map<*, *>) deepMerged(a, b) else if (key in over) b else a
}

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
internal class Themes(private val all: Map<*, *>, private val platform: String, private val fonts: Map<String, androidx.compose.ui.text.font.FontFamily> = emptyMap()) {

    /** The theme [current] names, `themes.current`: itself, or for "system", the one `themes.system` gives for [dark] mode. */
    fun named(current: String?, dark: Boolean): String? =
        if (current != SYSTEM) current else (all[SYSTEM] as? Map<*, *>)?.get(if (dark) "dark" else "light")?.toString()

    private val looks = HashMap<String?, Look>()

    /**
     * The look with [name] over the platform's, or the platform's when [name] is null: made once for each name, as
     * every component with a `theme`, and every element of a list inlined from one, asks for it again.
     */
    fun look(name: String?): Look = looks.getOrPut(name) { Look(theme(name), fonts) }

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

/** A selector in a theme's `components`: the types a component must be inside, in order, and the values it gives. */
internal class Style(val ancestors: List<String>, val values: Map<*, *>)

/**
 * A theme's `components`, by the type each selector ends in, the shorter selectors first, so the longer win. Read once
 * for each look, as every component drawn looks its type up here.
 */
internal fun styles(components: Any?): Map<String, List<Style>> {
    val all = components as? Map<*, *> ?: return emptyMap()
    val out = HashMap<String, MutableList<Style>>()
    for ((selector, values) in all) {
        if (values !is Map<*, *>) continue
        val parts = selector.toString().split(' ').filter(String::isNotBlank)
        val type = parts.lastOrNull() ?: continue
        out.getOrPut(type) { ArrayList() } += Style(parts.dropLast(1), values)
    }
    for (list in out.values) list.sortBy { it.ancestors.size }
    return out
}

/** [node] with the values the look's `components` give a component of [type] where it is, under its own. */
internal fun Look.styled(type: String, node: Map<*, *>, lineage: List<Map<String, Any?>>): Map<*, *> {
    val candidates = styles[type] ?: return node
    var ancestors: List<String?>? = null
    var values: Map<Any?, Any?>? = null
    for (style in candidates) {
        if (style.ancestors.isNotEmpty()) {
            val types = ancestors ?: lineage.map { it["type"]?.toString() }.also { ancestors = it }
            if (!inOrder(style.ancestors, types)) continue
        }
        values = (values ?: emptyMap()) + style.values
    }
    return if (values == null) node else values + node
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

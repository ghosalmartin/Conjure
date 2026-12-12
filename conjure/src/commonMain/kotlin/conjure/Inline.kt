package conjure

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember

/*
 * Lazy all the way down. A lazy list draws only what is on screen, but a component inside it, a section of a screen
 * say, draws all its children whether they are on screen or not, and can't hold a lazy list of its own going the same
 * way. So a component marked `inline` gives up its children to the list it is in: it is drawn without them, and each
 * child is drawn after it as an element of the list in its own right, drawn only when on screen.
 *
 * `inline` is true, or `{"padding": …, "spacing": …}` for what the component gave its children: padding around each,
 * and the space between them, where the list's own `spacing` goes between everything else. Themes can mark components
 * inline by selector, as `"section": {"inline": {"padding": {"horizontal": "gutter"}, "spacing": "m"}}`, so every
 * screen's sections are lazy without content saying so. Only vertical lists of components inline, as a column lays out
 * a component's children: not a row or a grid, not one drawing data with `each`, nor one whose elements are tapped with
 * `onItemTap`.
 *
 * A child drawn after its component is still drawn as though inside it: with the component's `theme`, and inside it
 * as far as selectors such as "section text", events' lineage and `analytics` are concerned.
 */

/** A list's elements once inlined, and when spacing is per element rather than the list's, what it was. */
internal class Laid(val items: List<Any?>, val spaced: Any?)

/** What a list knows an element by, where it isn't the element's own `id`. */
internal const val LIST_KEY = "listKey"

/** The component an inlined child was given up by: its type, id, place in the list and `analytics`. */
internal const val INLINED_FROM = "inlinedFrom"

internal fun inlined(items: List<Any?>, look: Look, lineage: List<Map<String, Any?>>, spacing: Any?): Laid {
    val any = items.any { inline(it, look, lineage) != null }
    if (!any) return Laid(items, null)
    val out = ArrayList<Any?>()
    var first = true
    fun add(item: Any?, gap: Any?) {
        out += if (first || gap == null) item else spacedBy(item, gap, null)
        first = false
    }
    for (item in items) {
        val spec = inline(item, look, lineage)
        if (spec == null || item !is Map<*, *>) {
            add(item, spacing)
            continue
        }
        val id = item["id"]
        val from = buildMap {
            put("type", item["type"]?.toString())
            put("id", id)
            put("index", out.size)
            (item["analytics"] as? Map<*, *>)?.let { put("analytics", it) }
        }
        // The component keeps its own id, for its template and its events.
        add(item - "children" + ("inline" to false), spacing)
        val padding = (spec as? Map<*, *>)?.get("padding")
        val gap = (spec as? Map<*, *>)?.get("spacing") ?: spacing
        for (child in flatten(item["children"])) {
            // Known in the list by the component's id and its own, as two sections may hold the same thing.
            val own = (child as? Map<*, *>)?.get("id")
            val key = if (id != null && own != null) "$id/$own" else own
            out += spacedBy(child, gap, padding, key, item["theme"], from)
        }
    }
    return Laid(out, spacing ?: 0)
}

/** How [item] inlines, its `inline` own or from the theme, or null if it doesn't. */
private fun inline(item: Any?, look: Look, lineage: List<Map<String, Any?>>): Any? {
    val node = item as? Map<*, *> ?: return null
    val type = node["type"]?.toString() ?: return null
    val value = look.styled(type, node, lineage)["inline"]
    return when {
        node["children"] == null -> null
        value == true -> true
        value is Map<*, *> -> value
        else -> null
    }
}

/**
 * [item] in a box with [gap] above it and [padding] around, keeping what a list reads of its elements, known in the
 * list by [key], and drawn with [theme] as though inside [from].
 */
private fun spacedBy(item: Any?, gap: Any?, padding: Any?, key: Any? = null, theme: Any? = null, from: Map<String, Any?>? = null): Map<String, Any?> {
    val around: Map<String, Any?> = when (padding) {
        null -> emptyMap()
        is Map<*, *> -> padding.mapKeys { it.key.toString() }
        else -> mapOf("all" to padding)
    }
    val node = item as? Map<*, *>
    return buildMap {
        put("type", "box")
        put("fill", "width")
        put("padding", around + ("top" to gap))
        put("children", listOf(item))
        // What the list reads of its elements: identity, kind, stickiness and swiping away.
        node?.get("id")?.let { put("id", it) }
        (key ?: node?.get("id"))?.let { put(LIST_KEY, it) }
        put("recycle", node?.let { it["recycle"] ?: it["type"] })
        for (k in listOf("sticky", "dismissible")) node?.get(k)?.let { put(k, it) }
        theme?.let { put("theme", it) }
        from?.let { put(INLINED_FROM, it) }
    }
}

/** What a list knows [element] by: the key inlining gave it, or its own `id`. */
internal fun listKey(element: Any?): Any? = (element as? Map<*, *>)?.let { it[LIST_KEY] ?: it["id"] }

/** Draws [content], an element of a list, as though inside the component that gave it up, if one did. */
@Composable
internal fun Within(element: Any?, content: @Composable () -> Unit) {
    val from = (element as? Map<*, *>)?.get(INLINED_FROM) as? Map<*, *> ?: return content()
    val lineage = LocalLineage.current
    val analytics = LocalAnalytics.current
    val within = remember(lineage, from) { lineage + mapOf("type" to from["type"], "id" to from["id"], "index" to from["index"]) }
    val more = from["analytics"] as? Map<*, *>
    val merged = if (more == null) analytics else remember(analytics, more) { analytics + more.mapKeys { it.key.toString() } }
    CompositionLocalProvider(LocalLineage provides within, LocalAnalytics provides merged) { content() }
}

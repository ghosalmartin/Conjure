package conjure

/*
 * Lazy all the way down. A lazy list draws only what is on screen, but a component inside it, a section of a screen
 * say, draws all its children whether they are on screen or not, and can't hold a lazy list of its own going the same
 * way. So a component marked `inline` gives up its children to the list it is in: it is drawn without them, and each
 * child is drawn after it as an element of the list in its own right, drawn only when on screen.
 *
 * `inline` is true, or `{"padding": …, "spacing": …}` for what the component gave its children: padding around each,
 * and the space between them, where the list's own `spacing` goes between everything else. Themes can mark components
 * inline by selector, as `"section": {"inline": {"padding": {"horizontal": "gutter"}, "spacing": "m"}}`, so every
 * screen's sections are lazy without content saying so. Only lists of components inline: not one drawing data with
 * `each`, nor one whose elements are tapped with `onItemTap`.
 */

/** A list's elements once inlined, and when spacing is per element rather than the list's, what it was. */
internal class Laid(val items: List<Any?>, val spaced: Any?)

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
        add(item - "children" + ("inline" to false) + (if (id != null) mapOf("id" to "$id:head") else emptyMap()), spacing)
        val padding = (spec as? Map<*, *>)?.get("padding")
        val gap = (spec as? Map<*, *>)?.get("spacing") ?: spacing
        for (child in flatten(item["children"])) out += spacedBy(child, gap, padding)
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

/** [item] in a box with [gap] above it and [padding] around, keeping what a list reads of its elements. */
private fun spacedBy(item: Any?, gap: Any?, padding: Any?): Map<String, Any?> {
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
        put("recycle", node?.let { it["recycle"] ?: it["type"] })
        for (k in listOf("sticky", "dismissible")) node?.get(k)?.let { put(k, it) }
    }
}

package conjure

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import kotlinx.coroutines.delay
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/*
 * Every component is tracked, with nothing for content to add: each one drawn from a template emits
 *
 * - `component.appear`, once it has been at least `events.appear.visible` on screen (a fraction, 0.5 unless set) for
 *   `events.appear.after` milliseconds (500 unless set);
 * - `component.disappear`, when it leaves the screen or goes, after appearing, with `shownFor`, in milliseconds;
 * - `component.tap`, when a tap on it performs an action, with `action`, the kind of its first step.
 *
 * Each carries `component`, its type; `id`, its `id` or its data's; `values`, its own values that are text, numbers or
 * booleans; `path`, where it is, such as "app/home/rail[2]/poster[5]", and `lineage`, the same as a list; `index` and
 * `list`, the list's `context`, when it is an element of one; and `screen`.
 *
 * A component's `analytics`, a map, is added to its events and those of every component inside it, the nearest
 * component's values winning: a rail can say `{"rail": "Trending"}` once, and every poster in it carries it.
 */

/** A component, as its events describe it. */
internal class Tracked(val values: Map<String, Any?>)

/** The component being drawn, innermost, for taps anywhere inside it to say what was tapped. */
internal val LocalTracked = compositionLocalOf<Tracked?> { null }

/** The components a component is inside, from the outermost: each {type, id, index}. */
internal val LocalLineage = compositionLocalOf<List<Map<String, Any?>>> { emptyList() }

/** The element of a list being drawn: its index, and the list's context. */
internal class ListItem(val index: Int, val context: Any?)

internal val LocalListItem = compositionLocalOf<ListItem?> { null }

/** The `analytics` of the components a component is inside, merged, the nearest winning. */
internal val LocalAnalytics = compositionLocalOf<Map<String, Any?>> { emptyMap() }

/** The screen being drawn, for events to say where they happened. */
internal val LocalScreen = compositionLocalOf<Any?> { null }

/** How much of a component must be on screen, and for how long, for it to have appeared. */
internal class AppearRule(val visible: Float, val after: Long)

internal val LocalAppearRule = staticCompositionLocalOf { AppearRule(0.5f, 500) }

internal fun appearRule(value: Any?): AppearRule {
    val spec = value as? Map<*, *>
    return AppearRule(
        visible = (spec?.get("visible") as? Number)?.toFloat()?.coerceIn(0f, 1f) ?: 0.5f,
        after = (spec?.get("after") as? Number)?.toLong()?.coerceAtLeast(0) ?: 500,
    )
}

/** How [node] of [type] is described in its events, drawn where the composition says. */
@Composable
internal fun tracked(type: String, node: Map<*, *>): Triple<Tracked, List<Map<String, Any?>>, Map<String, Any?>> {
    val lineage = LocalLineage.current
    val inherited = LocalAnalytics.current
    val analytics = (node["analytics"] as? Map<*, *>)?.let { own -> inherited + own.mapKeys { it.key.toString() } } ?: inherited
    val item = LocalListItem.current
    val id = node["id"] ?: (node["value"] as? Map<*, *>)?.get("id")
    val segment = mapOf("type" to type, "id" to id, "index" to item?.index)
    val path = lineage + segment
    return Triple(remember(type, node, lineage, item, analytics) {
        Tracked(buildMap {
            putAll(analytics)
            put("component", type)
            id?.let { put("id", it) }
            put("values", node.filter { (k, v) -> k != "type" && (v is String || v is Number || v is Boolean) }.mapKeys { it.key.toString() })
            put("path", path.joinToString("/") { s -> s["type"].toString() + (s["index"]?.let { "[$it]" } ?: "") })
            put("lineage", path)
            item?.let {
                put("index", it.index)
                if (it.context != null) put("list", it.context)
            }
        })
    }, path, analytics)
}

/** Watches what this primitive draws for [tracked] components: when it appears, and when it disappears. */
@Composable
internal fun Modifier.tracking(tracked: List<Tracked>): Modifier {
    if (tracked.isEmpty()) return this
    val emit = rememberEmit()
    val rule = LocalAppearRule.current
    val screen = LocalScreen.current
    var visible by remember { mutableStateOf(false) }
    val appeared = remember { arrayOfNulls<TimeMark>(1) }
    fun disappear() {
        val since = appeared[0] ?: return
        appeared[0] = null
        for (t in tracked) emit("component.disappear", t.values + on(screen) + ("shownFor" to since.elapsedNow().inWholeMilliseconds))
    }
    LaunchedEffect(visible) {
        if (visible) {
            if (rule.after > 0) delay(rule.after)
            if (appeared[0] == null) {
                appeared[0] = TimeSource.Monotonic.markNow()
                for (t in tracked) emit("component.appear", t.values + on(screen))
            }
        } else disappear()
    }
    DisposableEffect(Unit) { onDispose { disappear() } }
    return onGloballyPositioned { c ->
        val area = c.size.width.toFloat() * c.size.height
        val shown = c.boundsInWindow().let { it.width * it.height }
        val now = area > 0f && shown / area >= rule.visible.coerceAtLeast(0.0001f)
        if (now != visible) visible = now
    }
}

/** The text shown in [node] and what it holds, a few levels deep: what a person saw when they tapped it. */
private fun texts(node: Any?, depth: Int = 0): List<String> = when {
    depth > 4 -> emptyList()
    node is Map<*, *> -> buildList {
        (node["text"] ?: node["label"] ?: node["title"])?.let { t -> (if (t is List<*>) t.joinToString("") { it?.toString() ?: "" } else t.toString()).takeIf { it.isNotBlank() }?.let(::add) }
        addAll(texts(node["children"], depth + 1))
    }
    node is List<*> -> node.flatMap { texts(it, depth + 1) }
    else -> emptyList()
}

/** The screen a component is drawn on, which, under a sheet, isn't the one on top. */
private fun on(screen: Any?): Map<String, Any?> = if (screen == null) emptyMap() else mapOf("screen" to screen)

/** Says a tap on [tracked] components performed [action]. */
internal fun tapped(emit: (String, Map<String, Any?>) -> Unit, tracked: List<Tracked>, action: Any?, screen: Any?, node: Map<*, *>, element: Any?) {
    val steps = when (action) {
        is Map<*, *> -> (action["do"] as? List<*>) ?: listOf(action)
        is List<*> -> action
        else -> emptyList()
    }
    val kind = (steps.firstOrNull() as? Map<*, *>)?.keys?.firstOrNull()?.toString()
    // The innermost component is the one tapped; the others are in its lineage.
    val component = tracked.lastOrNull() ?: return
    val extra = buildMap<String, Any?> {
        put("action", kind)
        // What exactly was tapped, when it isn't the whole component: its text, and the data it was given.
        val label = texts(node).joinToString(" ").trim()
        if (label.isNotEmpty()) put("label", label)
        (element as? Map<*, *>)?.takeIf { it !== node }?.let { item ->
            put("item", item.filter { (_, v) -> v is String || v is Number || v is Boolean }.mapKeys { it.key.toString() })
        }
    }
    emit("component.tap", component.values + on(screen) + extra)
}

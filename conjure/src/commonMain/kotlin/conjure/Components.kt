package conjure

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.produceState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import spellbook.reactive.Computed
import spellbook.reactive.Route
import kotlin.time.TimeSource

/** What a long press on a drawn component shows: the route behind it, the component, and what its template computes with. */
public class Target(public val route: Route?, public val value: Any?, public val element: Any? = null)

/**
 * What the next primitive drawn takes on as its own: the [target] to inspect, from the component it is the outside of;
 * and from the list it is an element of, the [action] to perform when tapped and the one to perform when it [appear]s,
 * [after] it has stayed drawn that many milliseconds, each with [element] as `item`.
 *
 * [owner] is the component whose `onTap` the primitive's is, when its template passed it on: the tap's `item` is then
 * that component, with all its values, not the primitive inside it. It is only ever the component whose template drew
 * the primitive, or drew the component that did, passing the same `onTap` on, so a tappable chip inside a tappable card
 * is the chip's own even when both say the same.
 */
internal class Pending(val target: Target?, val action: Any?, val element: Any?, val appear: Any? = null, val after: Long = 0, val tracked: List<Tracked> = emptyList(), val owner: Map<*, *>? = null)

internal val LocalPending = compositionLocalOf<Pending?> { null }

/**
 * Whose `onTap` [node]'s is: [passer]'s, the component whose template drew it, when that passed the same `onTap` on;
 * otherwise [node]'s own; null when it has none.
 */
internal fun tapOwner(node: Map<*, *>, passer: Map<*, *>?): Map<*, *>? {
    val tap = node["onTap"] ?: return null
    return passer?.takeIf { it["onTap"] == tap } ?: node
}
private val LocalDepth = compositionLocalOf { 0 }
private const val MAX_DEPTH = 40

/**
 * Draws a primitive: a map whose `type` the framework draws itself, such as a box, a column or a text. Every other
 * type is a component, defined in content.
 */
public typealias Renderer = @Composable (node: Map<*, *>) -> Unit

public val LocalRenderers: ProvidableCompositionLocal<Map<String, Renderer>> = staticCompositionLocalOf { primitives }

/**
 * The templates of components: for a type, the one at `ux.<platform>.<type>` if there is one, else the one at
 * `ux.common.<type>`. So each platform shares what it doesn't define for itself. Each type is read once, for every
 * component of that type.
 */
internal class Templates(private val spellbook: Spellbook, private val platform: String, private val scope: CoroutineScope) {
    class Found(val route: Route, val template: Any)

    private val templates = HashMap<String, StateFlow<Any?>>()

    fun of(type: String): StateFlow<Any?> = templates.getOrPut(type) {
        val own = listOf("ux", platform, type)
        val shared = listOf("ux", "common", type)
        combine(spellbook.stored(own), spellbook.stored(shared)) { mine, common ->
            when {
                mine != null -> Found(own, mine)
                common != null -> Found(shared, common)
                else -> null
            }
        }.stateIn(scope, SharingStarted.Eagerly, Unread)
    }

    object Unread

    /**
     * What each component last computed to, so that one drawn again, as when a list scrolls back to it, shows what it
     * showed at once rather than nothing until it computes: in a list, an item that is nothing for a frame takes no
     * room, and what is after it jumps as it fills in.
     */
    val recent = Recent<Computed>(500)
}

/**
 * The [capacity] most recently kept values, by a component's type and values, each with the template it was computed
 * with: one computed with a template that has since changed is not given back.
 */
internal class Recent<T : Any>(private val capacity: Int) {
    private val kept = LinkedHashMap<Pair<String, Any?>, Pair<Any, T>>()

    fun get(type: String, node: Any?, template: Any): T? {
        val key = type to node
        val found = kept.remove(key) ?: return null
        kept[key] = found
        return found.second.takeIf { found.first === template }
    }

    fun put(type: String, node: Any?, template: Any, value: T) {
        val key = type to node
        kept.remove(key)
        kept[key] = template to value
        if (kept.size > capacity) kept.remove(kept.keys.first())
    }
}

internal val LocalTemplates = staticCompositionLocalOf<Templates?> { null }

/**
 * Draws [node]: a component, a list of them, or nothing for null. A primitive the framework draws itself. Any other
 * type is a component whose template, in content, is computed with the component as `item`; what it computes to is
 * drawn in turn. A type with no template is shown as such, rather than vanishing.
 */
@Composable
public fun Render(node: Any?) {
    when (node) {
        null -> Unit
        is List<*> -> for (child in node) Render(child)
        is Map<*, *> -> {
            val type = node["type"]?.toString() ?: return Problem("A component with no type: ${node.keys}")
            val theme = node["theme"] as? String
            if (theme != null) return Themed(theme) { Render(node - "theme") }
            val styled = LocalLook.current.styled(type, node, LocalLineage.current)
            val primitive = LocalRenderers.current[type]
            Moving(styled) { if (primitive != null) primitive(it) else Expand(type, it) }
        }
        else -> Problem("Not a component: $node")
    }
}

@Composable
private fun Expand(type: String, node: Map<*, *>) {
    val depth = LocalDepth.current
    if (depth >= MAX_DEPTH) return Problem("Components nest more than $MAX_DEPTH deep at \"$type\"")
    val templates = LocalTemplates.current ?: return Problem("No templates here: wrap the app in SpellbookProvider")
    val found by templates.of(type).collectAsState()
    when (val template = found) {
        Templates.Unread -> Unit
        null -> Problem("No component for type \"$type\"")
        is Templates.Found -> {
            val spellbook = LocalSpellbook.current
            DisposableEffect(Unit) {
                Metrics.live++
                onDispose { Metrics.live-- }
            }
            val computed by produceState(remember(template.template, node) { templates.recent.get(type, node, template.template) }, template.template, node) {
                val started = TimeSource.Monotonic.markNow()
                var first = true
                spellbook.reactive.stream(template.template, node).collect {
                    if (it is Computed.Loading) return@collect
                    Metrics.computes++
                    templates.recent.put(type, node, template.template, it)
                    if (first) Metrics.firstValue(started.elapsedNow())
                    first = false
                    value = it
                }
            }
            val inspect = when (val own = node["inspect"]) {
                is String -> route(own)
                is List<*> -> own.map { it as Any }
                else -> null
            }
            val pending = LocalPending.current
            val target = Target(inspect ?: template.route, node, if (inspect == null) node else null)
            val (me, lineage, analytics) = tracked(type, node)
            // Drawn by a template that passed its own onTap on to it, the tap stays that component's.
            val owner = tapOwner(node, pending?.owner)
            CompositionLocalProvider(
                LocalDepth provides depth + 1,
                LocalLineage provides lineage,
                LocalTracked provides me,
                LocalAnalytics provides analytics,
                LocalListItem provides null,
                LocalPending provides Pending(target, pending?.action, pending?.element, pending?.appear, pending?.after ?: 0, pending?.tracked.orEmpty() + me, owner),
            ) {
                when (val c = computed) {
                    is Computed.Value -> Render(c.value)
                    is Computed.Failed -> {
                        val emit = rememberEmit()
                        LaunchedEffect(c) { emit("error", mapOf("type" to type, "message" to c.exception.message)) }
                        // Its fallback, if it has one; otherwise a problem, shown in debug builds only.
                        val fallback = node["fallback"]
                        if (fallback != null) Render(fallback) else Problem("\"$type\" failed: ${c.exception.message}")
                    }
                    else -> Unit
                }
            }
        }
    }
}

/** Whether problems are shown: in debug builds, a box saying what is wrong; in release builds, nothing. */
internal val LocalDebug = staticCompositionLocalOf { true }

/** Something content got wrong, shown in debug builds only: release builds draw nothing in its place. */
@Composable
internal fun Problem(text: String) {
    if (!LocalDebug.current) return
    Text(
        text, color = Color(0xFFFFC857), fontSize = 12.sp,
        modifier = Modifier.padding(8.dp).fillMaxWidth().background(Color(0x22FFC857), RoundedCornerShape(8.dp)).padding(10.dp),
    )
}

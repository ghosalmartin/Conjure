package conjure

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.produceState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import spellbook.Compute
import spellbook.ComputeException
import spellbook.Keyword
import spellbook.reactive.Computed
import spellbook.reactive.Route
import kotlin.time.Duration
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
    class Found(val route: Route, val template: Any) {
        /** Whether the template reads nothing that changes, so that it computes to one thing for a component, at once. */
        val still: Boolean = !reads(template)
    }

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

    /** Set when something computed by [engine] asked for the store, a request or a socket after all. */
    private var asked = false

    /** Computes without the store: what would read it says so, and nothing is computed from it. */
    private val engine by lazy {
        val unread = Keyword { asked = true; loading("Read as it streams") }
        Compute(spellbook.reactive.vocabulary + STREAMED.associateWith { unread })
    }

    /**
     * What [found]'s template computes to for [node], here and now, when it reads nothing that changes: no route of
     * the store, no request and no socket. Null when it does, to be streamed instead. In a lazy list, a component
     * that is nothing until its stream answers takes no room, and the list draws element after element to fill it.
     */
    fun now(found: Found, node: Map<*, *>): Computed? {
        if (!found.still) return null
        asked = false
        return try {
            Computed.Value(engine.compute(found.template, node)).takeIf { !asked }
        } catch (e: ComputeException) {
            if (e.loading || asked) null else Computed.Failed(e)
        }
    }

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

/** The keywords that read what changes: a template with none of them computes to one thing for a component. */
private val STREAMED = setOf("from", "http", "socket")

/** Whether [value] holds an expression that reads the store, a request or a socket, however deep. */
private fun reads(value: Any?): Boolean = when (value) {
    is Map<*, *> -> (value[Compute.RETURNS] as? Map<*, *>)?.keys?.any { it in STREAMED } == true || value.values.any(::reads)
    is List<*> -> value.any(::reads)
    else -> false
}

internal val LocalTemplates = staticCompositionLocalOf<Templates?> { null }

/** Whether what is drawn is an element of a lazy list, or inside one: its components compute at once where they can. */
internal val LocalInLazy = staticCompositionLocalOf { false }

/**
 * The room elements of a lazy list take along it, by kind, as they were last measured: an element with nothing to draw
 * yet, its template unread or its stream unanswered, takes that much until it has, so the list doesn't draw every
 * element after it to fill the room it leaves.
 */
internal class Room(val vertical: Boolean) {
    private val sizes = HashMap<Any?, Int>()
    private var last: Int? = null

    /** How long an element of [kind] was last measured, in px, or any element; null before any was. */
    fun of(kind: Any?): Int? = sizes[kind] ?: last

    fun measured(kind: Any?, px: Int) {
        if (px <= 0) return
        sizes[kind] = px
        last = px
    }
}

/**
 * The room to keep for the element of a lazy list being drawn, of [kind], while any component in it, however deep,
 * has nothing to draw yet: [waiting] says how many.
 */
internal class Reserved(val room: Room, val kind: Any?) {
    val waiting = mutableIntStateOf(0)
}

internal val LocalReserved = compositionLocalOf<Reserved?> { null }

/** Whether nothing of the element of a lazy list being drawn is drawn yet: no primitive is around what is drawn here. */
internal val LocalBare = compositionLocalOf { false }

/** How much room an element takes before any has been measured. */
private val UNMEASURED = 48.dp

/**
 * Says a component in [reserved]'s element has nothing to draw yet, for as long as this is drawn, and keeps the
 * element's room itself where nothing of the element is drawn; where something is, that takes it, with [reserving].
 */
@Composable
private fun Reserve(reserved: Reserved?) {
    reserved ?: return
    DisposableEffect(reserved) {
        reserved.waiting.intValue++
        onDispose { reserved.waiting.intValue-- }
    }
    if (!LocalBare.current) return
    val size = reserved.room.of(reserved.kind)?.let { with(LocalDensity.current) { it.toDp() } } ?: UNMEASURED
    Spacer(if (reserved.room.vertical) Modifier.height(size) else Modifier.width(size))
}

/**
 * Makes the outermost primitive of an element of a lazy list at least as long as [reserved]'s room while a component
 * inside it has nothing to draw yet: a row whose children are yet to compute is as high as rows of its kind are. Once
 * none has, how long the element is of itself is the room the next of its kind keeps.
 */
internal fun Modifier.reserving(reserved: Reserved): Modifier = layout { measurable, constraints ->
    val waiting = reserved.waiting.intValue > 0
    val room = if (waiting) reserved.room.of(reserved.kind) ?: UNMEASURED.roundToPx() else 0
    val placeable = measurable.measure(
        if (reserved.room.vertical) constraints.copy(minHeight = maxOf(constraints.minHeight, minOf(room, constraints.maxHeight)))
        else constraints.copy(minWidth = maxOf(constraints.minWidth, minOf(room, constraints.maxWidth))),
    )
    if (!waiting) reserved.room.measured(reserved.kind, if (reserved.room.vertical) placeable.height else placeable.width)
    layout(placeable.width, placeable.height) { placeable.place(0, 0) }
}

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
    val reserved = LocalReserved.current
    when (val template = found) {
        Templates.Unread -> Reserve(reserved)
        null -> Problem("No component for type \"$type\"")
        is Templates.Found -> {
            val spellbook = LocalSpellbook.current
            DisposableEffect(Unit) {
                Metrics.live++
                onDispose { Metrics.live-- }
            }
            // In a lazy list, at once where it can be; see Templates.now.
            val still = if (LocalInLazy.current) remember(template, node) {
                templates.now(template, node)?.also {
                    Metrics.computes++
                    Metrics.firstValue(Duration.ZERO)
                }
            } else null
            val computed = still ?: streamed(templates, spellbook, type, node, template)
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
                    else -> Reserve(reserved)
                }
            }
        }
    }
}

/** What [template] computes to for [node] as the store changes: what it last did, if it is drawn again, until it answers. */
@Composable
private fun streamed(templates: Templates, spellbook: Spellbook, type: String, node: Map<*, *>, template: Templates.Found): Computed? {
    // What this template last computed to for these values, here.
    val produced = remember(template.template, node) { arrayOfNulls<Computed>(1) }
    val computed by produceState(remember(template.template, node) { templates.recent.get(type, node, template.template) }, template.template, node) {
        val started = TimeSource.Monotonic.markNow()
        var first = true
        spellbook.reactive.stream(template.template, node).collect {
            if (it is Computed.Loading) return@collect
            Metrics.computes++
            if (first) Metrics.firstValue(started.elapsedNow())
            first = false
            produced[0] = it
            value = it
        }
    }
    // Kept for when it is drawn again once it goes, or is given other values, not each time it computes: keeping one
    // hashes all its values, and a screen given a long list computes again whenever anything it reads changes. Only
    // what these values computed to is kept for them: given other values, it draws what it last drew until they answer.
    DisposableEffect(template.template, node) {
        onDispose { produced[0]?.let { templates.recent.put(type, node, template.template, it) } }
    }
    return computed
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

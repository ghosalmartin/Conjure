package conjure

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import spellbook.reactive.Route

/*
 * Inputs bound to the store. Every input takes its value from a route and writes what the person changes back to it:
 *
 * - `bind`, a route, dotted or a list of keys, anywhere in the store;
 * - or inside a form, `name` (or, without one, `id`), for `forms.<form>.values.<name>`;
 * - or neither, for an input that keeps its own value, starting from `value` (`text` for a field), and following it
 *   when content changes it.
 *
 * The input shows what the person did at once, and writes it behind them, the latest first if they are quick, so the
 * store catching up never undoes what they typed. Anything else that changes the route shows as it does.
 *
 * Every change performs the input's `onChange`, with the value as `item`, and emits `input.change` once the person
 * has made it, with `id`, `component`, `form`, `field` and `value`, except for secure fields, whose value isn't sent.
 */

/**
 * The values an input wrote that the store hasn't shown back yet, in order, to tell the store catching up with what
 * the person did from someone else changing it.
 */
internal class Echoes {
    private val pending = ArrayDeque<Any?>()

    fun wrote(value: Any?) {
        pending.addLast(value)
        if (pending.size > MAX) pending.removeFirst()
    }

    /**
     * Whether [value], which the store now holds, is one written here: if so, it and any written before it, which the
     * store may have skipped, are no longer pending. Anything else is someone else's, and nothing is pending after it.
     */
    fun echo(value: Any?): Boolean {
        val at = pending.indexOf(value)
        if (at < 0) {
            pending.clear()
            return false
        }
        repeat(at + 1) { pending.removeFirst() }
        return true
    }

    private companion object {
        const val MAX = 64
    }
}

/** The form being drawn, for inputs inside it to keep their values in. */
internal class FormScope(val id: String)

internal val LocalForm = compositionLocalOf<FormScope?> { null }

/** An input's value, as it shows it, and how it writes and reports changes. */
internal class Bound(
    var node: Map<*, *>,
    private val type: String,
    private val route: Route?,
    private val form: String?,
    private val name: String?,
    private val scope: CoroutineScope,
    private val spellbook: Spellbook,
    initial: Any?,
) {
    var value: Any? by mutableStateOf(initial)
        private set

    val echoes = Echoes()
    val writes = Channel<Any?>(Channel.CONFLATED)

    /** What the input is called in events and focus steps: its `id`, else its name, else its route. */
    val id: String? = (node["id"] ?: name ?: route?.joinToString("."))?.toString()

    /** Shows [next] at once, writes it to the route, and performs `onChange` with it. */
    fun set(next: Any?) {
        value = next
        echoes.wrote(next)
        if (route != null) writes.trySend(next)
        node["onChange"]?.let { action -> scope.launch { spellbook.perform(action, next) } }
    }

    /** Says the person has made a change: emits `input.change`, and inside a form, marks the field touched. */
    fun report() {
        val secure = node["secure"] == true || node["keyboard"] == "password"
        val properties = buildMap {
            put("id", id)
            put("component", type)
            form?.let { put("form", it) }
            name?.let { put("field", it) }
            if (!secure) put("value", value)
        }
        scope.launch {
            spellbook.emit("input.change", properties)
            if (form != null && name != null) spellbook.set(formRoute(form, "touched", name), true)
        }
    }

    /** Shows what the store, or content, now holds, unless it is only catching up with what was written here. */
    fun arrived(held: Any?, fallback: Any?) {
        if (!echoes.echo(held)) value = held ?: fallback
    }
}

/** The value of the input [node], of [type], bound as the top of this file says; [fallback] while there is none. */
@Composable
internal fun rememberBound(node: Map<*, *>, type: String, fallback: Any?): Bound {
    val spellbook = LocalSpellbook.current
    val scope = LocalActionScope.current ?: androidx.compose.runtime.rememberCoroutineScope()
    val form = LocalForm.current?.id
    val name = (node["name"] ?: if (form != null) node["id"] else null)?.toString()
    val bind = node["bind"]
    val route: Route? = remember(bind, form, name) {
        when {
            bind is String -> route(bind)
            bind is List<*> -> bind.map { it as Any }
            form != null && name != null -> formRoute(form, "values", name)
            else -> null
        }
    }
    val own = node["value"] ?: node["text"]
    val bound = remember(route, form, name, type) { Bound(node, type, route, form, name, scope, spellbook, if (route == null) own ?: fallback else fallback) }
    bound.node = node
    if (route != null) {
        LaunchedEffect(bound) { spellbook.stored(route).collect { bound.arrived(it, fallback) } }
        LaunchedEffect(bound) { for (next in bound.writes) spellbook.set(route, next) }
    } else {
        LaunchedEffect(bound, own) { bound.arrived(own, fallback) }
    }
    return bound
}

/**
 * The error the input [node] shows: its own `error`, if it has one, which content computes; else inside a form, the
 * form's error for its field once the field is touched or a submit was attempted.
 */
@Composable
internal fun errorOf(node: Map<*, *>): String? {
    if ("error" in node) return (node["error"] as? String)?.takeIf { it.isNotBlank() }
    val form = LocalForm.current?.id ?: return null
    val name = (node["name"] ?: node["id"])?.toString() ?: return null
    val spellbook = LocalSpellbook.current
    val state by remember(spellbook, form) { spellbook.stored(formRoute(form)) }.collectAsState(null)
    val s = state as? Map<*, *> ?: return null
    val shown = (s["touched"] as? Map<*, *>)?.get(name) == true || s["attempted"] == true
    return if (shown) (s["errors"] as? Map<*, *>)?.get(name)?.toString() else null
}

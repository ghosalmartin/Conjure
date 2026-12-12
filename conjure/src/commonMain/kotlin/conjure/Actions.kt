package conjure

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import spellbook.Compute
import spellbook.reactive.Computed
import spellbook.reactive.Route

/**
 * Does what [action] says, as data: `{"do": [steps]}`, a list of steps, or one step. Values and routes are computed
 * first, all against the same moment and with [element] as `item`: the component the action belongs to.
 *
 * - `{"set": route, "to": value}` writes `value` at `route`, a dotted string or a list whose keys may be expressions.
 * - `{"push": "detail"}` puts a screen over the current one; `{"back": true}` goes back.
 * - `{"tab": "home"}` switches to a tab.
 * - `{"track": {"event": "play", "id": …}}` sends an event to [Spellbook.analytics], every other value of it a property.
 *
 * Navigation is kept in the store: `session.tab`, `session.stack` of screens over it, and `session.screen`, the one
 * showing, for content to draw.
 */
public suspend fun Spellbook.perform(action: Any?, element: Any? = null) {
    val steps = when (action) {
        null -> return
        is List<*> -> action
        is Map<*, *> -> (action["do"] as? List<*>) ?: listOf(action)
        else -> return
    }.filterIsInstance<Map<*, *>>()

    // Every write's route and value, and every tracked event, computed together: what the store held when it happened.
    val sets = steps.filter { "set" in it }
    val tracks = steps.mapNotNull { it["track"] as? Map<*, *> }
    if (sets.isNotEmpty() || tracks.isNotEmpty()) {
        val writes = sets.map { step ->
            val target = step["set"]
            returns("list", listOf(returns("list", if (target is String) route(target) else target as? List<*> ?: emptyList<Any?>()), step["to"]))
        }
        // An event that fails to compute is dropped, never the action it belongs to.
        val events = tracks.map { returns("object", it) + (Compute.DEFAULT to null) }
        val expression = returns("list", listOf(returns("list", writes), returns("list", events)))
        val computed = reactive.stream(expression, element).first { it !is Computed.Loading }
        val result = (computed as? Computed.Value)?.value as? List<*> ?: return
        val written = result[0] as? List<*>
        val tracked = result[1] as? List<*>
        for (event in tracked.orEmpty()) {
            val properties = event as? Map<*, *> ?: continue
            val name = properties["event"]?.toString() ?: continue
            analytics.track(name, properties.filterKeys { it != "event" }.mapKeys { it.key.toString() })
        }
        for (write in written.orEmpty()) {
            val (target, value) = write as List<*>
            set((target as List<*>).map { it as Any }, value)
        }
    }
    for (step in steps) {
        when {
            "push" in step -> {
                set(STACK, stack() + step["push"].toString())
                set(SCREEN, step["push"].toString())
            }
            "back" in step -> {
                val stack = stack().dropLast(1)
                set(STACK, stack)
                set(SCREEN, stack.lastOrNull() ?: read(TAB)?.toString())
            }
            "tab" in step -> {
                set(TAB, step["tab"].toString())
                set(STACK, emptyList<String>())
                set(SCREEN, step["tab"].toString())
            }
        }
    }
}

private val STACK: Route = listOf("session", "stack")
private val TAB: Route = listOf("session", "tab")
private val SCREEN: Route = listOf("session", "screen")

private suspend fun Spellbook.read(route: Route): Any? =
    (reactive.stream(reading(route)).first { it !is Computed.Loading } as? Computed.Value)?.value

private suspend fun Spellbook.stack(): List<String> = (read(STACK) as? List<*>).orEmpty().map { it.toString() }

private fun returns(keyword: String, spec: Any?) = mapOf(Compute.RETURNS to mapOf(keyword to spec))

/** A function that performs actions, for event handlers. */
@Composable
public fun rememberPerform(): (action: Any?, element: Any?) -> Unit {
    val spellbook = LocalSpellbook.current
    val scope = rememberCoroutineScope()
    return remember(spellbook, scope) { { action, element -> scope.launch { spellbook.perform(action, element) } } }
}

package conjure

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import spellbook.Compute
import spellbook.reactive.Computed

/**
 * Does what [action] says, as data: `{"do": [steps]}`, a list of steps, or one step. Every step is computed first, all
 * against the same moment and with [element] as `item`: the component the action belongs to. Then each is done in turn.
 * A step that fails to compute is skipped, never the rest.
 *
 * - `{"set": route, "to": value}` writes `value` at `route`, a dotted string or a list of keys.
 * - `{"track": {"event": "play", "id": …}}` sends an event to [Spellbook.analytics], every other value of it a property.
 * - Navigation: `push`, `replace`, `back`, `dismiss`, `popTo`, `root`, `tab` and `open`; see [Navigator].
 */
public suspend fun Spellbook.perform(action: Any?, element: Any? = null) {
    val steps = when (action) {
        null -> return
        is List<*> -> action
        is Map<*, *> -> (action["do"] as? List<*>) ?: listOf(action)
        else -> return
    }.filterIsInstance<Map<*, *>>()
    if (steps.isEmpty()) return

    val expression = returns("list", steps.map { (computing(it) as Map<*, *>) + (Compute.DEFAULT to null) })
    val computed = reactive.stream(expression, element).first { it !is Computed.Loading }
    val done = (computed as? Computed.Value)?.value as? List<*> ?: return
    for (step in done) {
        if (step !is Map<*, *>) continue
        when {
            "set" in step -> {
                val target = step["set"]
                val route = if (target is String) route(target) else (target as? List<*>)?.map { it as Any } ?: continue
                set(route, step["to"])
            }
            "track" in step -> {
                val properties = step["track"] as? Map<*, *> ?: continue
                val name = properties["event"]?.toString() ?: continue
                analytics.track(name, properties.filterKeys { it != "event" }.mapKeys { it.key.toString() })
            }
            else -> navigate(step)
        }
    }
}

/**
 * [value] as an expression that computes everything in it: maps and lists that aren't expressions are computed
 * value by value, so a step's values may be expressions however deep they are.
 */
private fun computing(value: Any?): Any? = when {
    value is Map<*, *> && Compute.RETURNS in value -> value
    value is Map<*, *> -> returns("object", value.mapValues { computing(it.value) })
    value is List<*> -> returns("list", value.map { computing(it) })
    else -> value
}

private fun returns(keyword: String, spec: Any?) = mapOf(Compute.RETURNS to mapOf(keyword to spec))

/** A function that performs actions, for event handlers. */
@Composable
public fun rememberPerform(): (action: Any?, element: Any?) -> Unit {
    val spellbook = LocalSpellbook.current
    val scope = LocalActionScope.current ?: rememberCoroutineScope()
    return remember(spellbook, scope) { { action, element -> scope.launch { spellbook.perform(action, element) } } }
}

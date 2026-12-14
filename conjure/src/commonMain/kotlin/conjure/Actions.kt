package conjure

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import spellbook.Compute
import spellbook.reactive.Computed

/**
 * Does what [action] says, as data: `{"do": [steps]}`, a list of steps, or one step. Every step is computed first, all
 * against the same moment and with [element] as `item`: the component the action belongs to. Then each is done in turn.
 * A step that fails to compute is skipped, never the rest.
 *
 * - `{"set": route, "to": value}` writes `value` at `route`, a dotted string or a list of keys.
 * - `{"add": route, "value": …}` and `{"remove": route, …}` change a list, as a basket's; see Collections.
 * - `{"track": "play", "with": {"id": …}}` sends an event to [Spellbook.analytics], with its properties; or, in one map,
 *   `{"track": {"event": "play", "id": …}}`, every other value of it a property, as an event's own item is.
 * - `{"send": url, "message": …}` sends a message on the WebSocket at `url` that a `socket` expression is reading.
 * - `{"emit": "name", "with": {…}}` emits an event, which rules at `events.on` may act on; see [emit].
 * - `{"media": "play", "id": …}` plays, pauses, toggles, mutes, unmutes or seeks a video or audio; see [MediaController].
 * - Navigation: `push`, `replace`, `back`, `dismiss`, `popTo`, `root`, `tab` and `open`; see [Navigator].
 * - Forms and focus: `submit`, `reset`, `focus` and `blur`; see Forms.
 * - The platform's: `share`, `copy`, `openUrl`, `notifications`, `notify` and `cancelNotification`; see [Host].
 * - An app's own, from [Spellbook.steps]; see [StepHandler].
 * - `{"haptic": "light"}` makes the device respond: "light", "medium", "heavy", "selection", "success" or "warning".
 * - `{"wait": 800}` waits that many milliseconds before the steps after it.
 * - `{"pay": {…}}` asks Google Pay or Apple Pay for a payment, and performs its `onSuccess`, `onCancel` or `onFailure`; see Payments.
 *
 * Any step may have an `if`: it is done only if that computes to true.
 *
 * An action `{"do": [steps], "when": condition, "discard": condition}` waits: it is done once `when` is true, which may
 * be at once or long after, as the store changes, unless `discard` turns true first, when it is dropped. Both are
 * computed with [element] as `item`, and so is everything the action does.
 */
public suspend fun Spellbook.perform(action: Any?, element: Any? = null) {
    if (action is Map<*, *> && ("when" in action || "discard" in action)) {
        if (!waitFor(action["when"], action["discard"], element)) return
        return perform(action - "when" - "discard", element)
    }
    val steps = when (action) {
        null -> return
        is List<*> -> action
        is Map<*, *> -> (action["do"] as? List<*>) ?: listOf(action)
        else -> return
    }.filterIsInstance<Map<*, *>>()
    if (steps.isEmpty()) return

    val expression = returns("list", steps.map { (computing(holdingPayActions(it)) as Map<*, *>) + (Compute.DEFAULT to null) })
    val computed = reactive.stream(expression, element).first { it !is Computed.Loading }
    val done = (computed as? Computed.Value)?.value as? List<*> ?: return
    for (step in done) {
        if (step !is Map<*, *>) continue
        if ("if" in step && step["if"] != true) continue
        handle(step, element)
    }
}

/**
 * Waits until [condition] computes to true, and says so, or until [discard] does, and says not. Without a condition,
 * it is true at once; a condition that fails counts as false, for now.
 */
private suspend fun Spellbook.waitFor(condition: Any?, discard: Any?, element: Any?): Boolean = coroutineScope {
    fun truth(expression: Any?) = reactive.stream(computing(expression), element).map { (it as? Computed.Value)?.value == true }
    val ready = if (condition == null) flowOf(true) else truth(condition)
    val dropped = if (discard == null) flowOf(false) else truth(discard)
    ready.combine(dropped) { r, d -> if (d) false else if (r) true else null }.filterNotNull().first()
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

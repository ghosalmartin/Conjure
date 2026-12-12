package conjure

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import spellbook.reactive.Computed
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

/*
 * Events: things that happen, which content decides what to do about. Conjure emits:
 *
 * - `app.start`, once, with the platform;
 * - `screen.shown` and `screen.hidden`, for what is on top of the navigation, with `screen`, `depth`, `presented` and
 *   `with`, and for hidden, `shownFor`, in milliseconds;
 * - `navigate`, with `step` ("push", "back", "tab"...), `screen`, the screen showing after it, and `from`, before;
 * - `tap`, for a component with an `id`, with the `id` and the component's `type`;
 * - `appear` and `disappear`, for a component with an `id`, and for disappear, `shownFor`;
 * - `error`, when a component's template fails, with `type` and `message`.
 *
 * Apps emit their own with [emit], such as `app.foreground` and `app.background`.
 *
 * Events whose names match `events.remember` (names or prefixes, as `on`) are remembered at `events.seen.<name>`:
 * `{at, times}`, when it last happened, as an ISO 8601 string, and how many times it has. Content can read them, to
 * show something only so often, and persist them, to count across runs. They are written before the rules run, so a
 * rule sees the event counted.
 *
 * Content says what each does in rules at `events.on`: [{on: "screen.shown", if: condition, do: action}], where `on`
 * is an event's name, a list of them, a prefix such as "screen.*", or "*" for all. The event is `item` to the rule's
 * condition and action: its name as `event`, its values, `at`, the time in epoch milliseconds, `platform`, and whatever
 * `events.context` computes to, for values every event should carry.
 */

/** Emits [event] with [properties]: performs the actions of every rule at `events.on` that matches it. */
@OptIn(ExperimentalTime::class)
public suspend fun Spellbook.emit(event: String, properties: Map<String, Any?> = emptyMap()) {
    // An action performed for an event can emit events of its own, but not without end.
    val depth = coroutineContext[Emitting]?.depth ?: 0
    if (depth >= MAX_EMIT_DEPTH) return
    if (matches(stored(listOf("events", "remember")).first(), event)) {
        val route = listOf("events", "seen", event)
        val times = ((stored(route).first() as? Map<*, *>)?.get("times") as? Number)?.toLong() ?: 0L
        set(route, mapOf("at" to Clock.System.now().toString(), "times" to times + 1))
    }
    val rules = (stored(listOf("events", "on")).first() as? List<*>).orEmpty().filterIsInstance<Map<*, *>>().filter { matches(it["on"], event) }
    if (rules.isEmpty()) return
    // Content's context is an expression wherever it is kept, so it is computed here rather than read.
    val context = stored(listOf("events", "context")).first()?.let { expression ->
        (reactive.stream(expression).first { it !is Computed.Loading } as? Computed.Value)?.value as? Map<*, *>
    }
    val element = buildMap<String, Any?> {
        context?.forEach { (k, v) -> put(k.toString(), v) }
        putAll(device)
        platform?.let { put("platform", it) }
        put("install", install())
        put("session", session)
        put("sequence", ++sequence)
        put("screen", stored(SCREEN).first())
        put("with", stored(listOf("session", "with")).first())
        put("tab", stored(TAB).first())
        put("depth", (stored(STACK).first() as? List<*>)?.size ?: 0)
        putAll(properties)
        put("event", event)
        put("at", Clock.System.now().toEpochMilliseconds())
    }
    withContext(Emitting(depth + 1)) {
        for (rule in rules) {
            val condition = rule["if"]
            if (condition != null) {
                val passed = (reactive.stream(condition, element).first { it !is Computed.Loading } as? Computed.Value)?.value
                if (passed != true) continue
            }
            perform(rule["do"], element)
        }
    }
}

/** Who this install is, kept at `events.install`: made the first time, and kept if content persists it. */
private suspend fun Spellbook.install(): String {
    val route = listOf("events", "install")
    (stored(route).first() as? String)?.let { return it }
    return randomId().also { set(route, it) }
}

internal fun randomId(): String {
    val random = kotlin.random.Random
    return buildString { repeat(32) { i -> if (i == 8 || i == 12 || i == 16 || i == 20) append('-'); append("0123456789abcdef"[random.nextInt(16)]) } }
}

private fun matches(on: Any?, event: String): Boolean = when (on) {
    "*" -> true
    is String -> on == event || (on.endsWith(".*") && event.startsWith(on.removeSuffix("*")))
    is List<*> -> on.any { matches(it, event) }
    else -> false
}

private const val MAX_EMIT_DEPTH = 4

private class Emitting(val depth: Int) : AbstractCoroutineContextElement(Emitting) {
    companion object : CoroutineContext.Key<Emitting>
}

/** The scope actions and events run in: the [SpellbookProvider]'s, so they finish even when what started them goes. */
internal val LocalActionScope = staticCompositionLocalOf<CoroutineScope?> { null }

/** A function that emits events, for event handlers and effects. */
@Composable
public fun rememberEmit(): (event: String, properties: Map<String, Any?>) -> Unit {
    val spellbook = LocalSpellbook.current
    val scope = LocalActionScope.current ?: androidx.compose.runtime.rememberCoroutineScope()
    return remember(spellbook, scope) { { event, properties -> scope.launch { spellbook.emit(event, properties) } } }
}

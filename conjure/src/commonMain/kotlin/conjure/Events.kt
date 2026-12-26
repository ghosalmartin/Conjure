package conjure

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import spellbook.reactive.Computed
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.coroutineContext
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.ExperimentalTime
import kotlin.time.TimeSource

/*
 * Events: things that happen, which content decides what to do about. Conjure emits:
 *
 * - `app.start`, once for each Spellbook, however often it is drawn, with the platform;
 * - `screen.shown` and `screen.hidden`, for what is on top of the navigation, with `screen`, `depth`, `presented` and
 *   `with`, and for hidden, `shownFor`, in milliseconds;
 * - `navigate`, with `step` ("push", "back", "tab"...), `screen`, the screen showing after it, and `from`, before;
 * - `tap`, for a component with an `id`, with the `id` and the component's `type`;
 * - `appear` and `disappear`, for a component with an `id`, and for disappear, `shownFor`;
 * - `error`, when a component's template fails, with `type` and `message`, or `loop` when rules loop, with the event as `looping`.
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
 *
 * Rules' conditions are computed as the event is emitted, in order; their actions are then started in that order and
 * run on their own, in the Spellbook's scope, so one that waits, for a `when` or a `wait`, holds up nothing else, and
 * finishes even if what emitted the event has gone. An action's own events go no more than a few deep, and if the
 * rules for one event run more than [MAX_RULE_RUNS] times in [RULE_WINDOW], as only a loop makes them, such as a rule
 * on `screen.shown` that pushes a screen, they are held back until it stops, and `error` says so.
 */

/**
 * Emits [event] with [properties]: counts it, if content remembers it, then finds the rules at `events.on` that match it,
 * in order, and starts each one's action in [Spellbook.scope], in that order, without waiting for it. An action may
 * wait, for a `when` or a `wait`, as long as it likes without holding up the event, the next one, or what emitted it.
 */
@OptIn(ExperimentalTime::class)
public suspend fun Spellbook.emit(event: String, properties: Map<String, Any?> = emptyMap()) {
    // An action performed for an event can emit events of its own, but not without end.
    val depth = coroutineContext[Emitting]?.depth ?: 0
    if (depth >= MAX_EMIT_DEPTH) return
    val remembered = matches(stored(listOf("events", "remember")).first(), event)
    val rules = (stored(listOf("events", "on")).first() as? List<*>).orEmpty().filterIsInstance<Map<*, *>>().filter { matches(it["on"], event) }
    // Counting reads and then writes, so two events at once mustn't both read the same count.
    val numbered = events.withLock {
        if (remembered) {
            val route = listOf("events", "seen", event)
            val times = ((stored(route).first() as? Map<*, *>)?.get("times") as? Number)?.toLong() ?: 0L
            set(route, mapOf("at" to Clock.System.now().toString(), "times" to times + 1))
            // What is computed follows the store a moment later; the rules below, and the next event, see this count.
            withTimeoutOrNull(SEEN_SETTLE) {
                reactive.stream(reading(route)).first { (((it as? Computed.Value)?.value as? Map<*, *>)?.get("times") as? Number)?.toLong() == times + 1 }
            }
        }
        if (rules.isEmpty()) return
        // Rules that only track change nothing, so they can't be a loop: a burst of them, as when a long screen's
        // components all appear at once, all runs.
        val allowed = if (rules.all { tracksOnly(it["do"]) }) true else mayRunRules(event)
        if (allowed == null) return
        if (!allowed) null else ++sequence to install()
    }
    if (numbered == null) {
        // Said once a loop, outside the lock, as `error` has rules of its own.
        println("Conjure: the rules for $event ran more than $MAX_RULE_RUNS times in ${RULE_WINDOW.inWholeSeconds} seconds, so they are held back as a loop")
        emit("error", mapOf("type" to "loop", "looping" to event, "message" to "The rules for $event ran more than $MAX_RULE_RUNS times in ${RULE_WINDOW.inWholeSeconds} seconds, so they are held back as a loop"))
        return
    }
    val (sequence, install) = numbered
    // Content's context is an expression wherever it is kept, so it is computed here rather than read.
    val context = stored(listOf("events", "context")).first()?.let { expression ->
        (reactive.stream(expression).first { it !is Computed.Loading } as? Computed.Value)?.value as? Map<*, *>
    }
    val element = buildMap<String, Any?> {
        context?.forEach { (k, v) -> put(k.toString(), v) }
        putAll(device)
        platform?.let { put("platform", it) }
        put("install", install)
        put("session", session)
        put("sequence", sequence)
        put("screen", stored(SCREEN).first())
        put("with", stored(listOf("session", "with")).first())
        put("tab", stored(TAB).first())
        put("depth", (stored(STACK).first() as? List<*>)?.size ?: 0)
        putAll(properties)
        put("event", event)
        put("at", Clock.System.now().toEpochMilliseconds())
    }
    // Conditions are computed now, in order, against the moment of the event; the actions then go their own ways.
    val emitting = Emitting(depth + 1)
    for (rule in rules) {
        val condition = rule["if"]
        if (condition != null) {
            val passed = (reactive.stream(condition, element).first { it !is Computed.Loading } as? Computed.Value)?.value
            if (passed != true) continue
        }
        scope.launch(emitting) {
            try {
                perform(rule["do"], element)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                println("Conjure: a rule for $event failed: ${e.message}")
            }
        }
    }
}

/**
 * Whether rules may run for [event] now, keeping count: true if they may, false the first time they may not, and null
 * after that, until they may again. Rules run for an event again and again, in a moment, only in a loop, such as a
 * rule on `screen.shown` that pushes a screen: each push shows a screen, which runs the rule again, from an effect
 * rather than from the rule, so [Emitting]'s depth can't see it. Called holding [Spellbook.events].
 */
private fun Spellbook.mayRunRules(event: String): Boolean? {
    val now = TimeSource.Monotonic.markNow()
    val runs = ruleRuns.getOrPut(event) { ArrayDeque() }
    while (runs.isNotEmpty() && runs.first().elapsedNow() > RULE_WINDOW) runs.removeFirst()
    // Held-back runs count too, so a loop stays held back while it keeps on, and runs again once it has stopped.
    runs.addLast(now)
    if (runs.size <= MAX_RULE_RUNS) {
        looping -= event
        return true
    }
    return if (looping.add(event)) false else null
}

/** Whether [action] does nothing but track, so running it can't cause another event. */
private fun tracksOnly(action: Any?): Boolean = when (action) {
    null -> true
    is List<*> -> action.all { tracksOnly(it) }
    is Map<*, *> -> if (action.keys == setOf("do")) tracksOnly(action["do"]) else "track" in action.keys && action.keys.all { it == "track" || it == "with" }
    else -> false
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

internal fun matches(on: Any?, event: String): Boolean = when (on) {
    "*" -> true
    is String -> on == event || (on.endsWith(".*") && event.startsWith(on.removeSuffix("*")))
    is List<*> -> on.any { matches(it, event) }
    else -> false
}

private const val MAX_EMIT_DEPTH = 4

/** More rule runs for one event than this within [RULE_WINDOW] is a loop; a burst of taps or rows appearing is fewer. */
internal const val MAX_RULE_RUNS = 50
internal val RULE_WINDOW = 2.seconds

/** How long a count at `events.seen` is given to reach what is computed before the rules run regardless. */
private val SEEN_SETTLE = 1.seconds

internal class Emitting(val depth: Int) : AbstractCoroutineContextElement(Emitting) {
    companion object : CoroutineContext.Key<Emitting>
}

/** The scope actions and events run in: the spellbook's, so they finish even when what started them goes, the provider too. */
internal val LocalActionScope = staticCompositionLocalOf<CoroutineScope?> { null }

/** A function that emits events, for event handlers and effects. */
@Composable
public fun rememberEmit(): (event: String, properties: Map<String, Any?>) -> Unit {
    val spellbook = LocalSpellbook.current
    val scope = LocalActionScope.current ?: androidx.compose.runtime.rememberCoroutineScope()
    return remember(spellbook, scope) { { event, properties -> scope.launch { spellbook.emit(event, properties) } } }
}

package conjure

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import spellbook.Compute
import spellbook.Keyword

/*
 * The native escape hatch: what an app adds in code for content to use by name, when content alone can't do it.
 *
 * - Primitives: composables drawn for a `type`, as the built-in ones are. Each is given its node, already styled by the
 *   theme, the [Look], the modifier every primitive takes (size, padding, background, shape, `onTap`, tracking...) and
 *   ways to perform actions and emit events.
 * - Steps: what an action may do besides the built-in steps, named by the key that marks them, as `{"pay": {...}}`.
 *   Each is given the step with every value computed, and what the action belongs to as `element`.
 * - Keywords: Spellbook keywords, for expressions to use; they are the [spellbook.reactive.Reactive]'s own, so give
 *   them to it, with [keywords] adding them to Spellbook's standard ones.
 *
 * ```kotlin
 * val reactive = Reactive(source, keywords = keywords("initials" to initials))
 * val spellbook = Spellbook(
 *     reactive, stored, write,
 *     primitives = mapOf("map" to Primitive {
 *         Box(modifier.background(Color.Gray)) { Text("Map of ${node["place"]}") }
 *     }),
 *     steps = mapOf("pay" to StepHandler { step, element ->
 *         val receipt = payments.pay(step["pay"] as Map<*, *>)
 *         set(route("session.receipt"), receipt)
 *     }),
 * )
 * ```
 *
 * Content then draws `{"type": "map", "place": "Lisbon", "height": 200}` and taps `{"do": [{"pay": {"amount": 3}}]}`.
 * The built-in steps are handlers like these, and an app's own step of the same name replaces one.
 */

/** A primitive an app draws itself, for content to name as a `type`. */
public class Primitive(internal val draw: @Composable PrimitiveScope.() -> Unit)

/**
 * What an app's own [Primitive] is drawn with: its [node], styled by the theme; the [look] to read tokens with; the
 * [modifier] every primitive takes, which it should put on its outermost layout; and [perform] and [emit].
 */
public class PrimitiveScope internal constructor(
    public val node: Map<*, *>,
    public val look: Look,
    public val modifier: Modifier,
    private val performing: (Any?, Any?) -> Unit,
    private val emitting: (String, Map<String, Any?>) -> Unit,
) {
    /** Performs [action], as content's actions are, with [element] as `item`: the node, unless given another. */
    public fun perform(action: Any?, element: Any? = node): Unit = performing(action, element)

    /** Emits [event], for rules at `events.on` to act on. */
    public fun emit(event: String, properties: Map<String, Any?> = emptyMap()): Unit = emitting(event, properties)
}

/** [primitive] as a [Renderer], drawn with what a [PrimitiveScope] gives it. */
internal fun renderer(primitive: Primitive): Renderer = { node ->
    val scope = PrimitiveScope(node, LocalLook.current, node.modifierFor(), rememberPerform(), rememberEmit())
    primitive.draw(scope)
}

/**
 * What an action does for a step marked with the handler's name: [perform] is given the [step], every value of it
 * computed, `if` already passed, and the [element] the action belongs to, with the [Spellbook] as receiver to read,
 * write, emit or perform more.
 */
public fun interface StepHandler {
    public suspend fun Spellbook.perform(step: Map<*, *>, element: Any?)
}

/** Spellbook's standard keywords with [own] added, for a [spellbook.reactive.Reactive] to compute with. */
public fun keywords(vararg own: Pair<String, Keyword>): Map<String, Keyword> = Compute.standard + own

/** The steps actions can do without an app adding any: `set`, `track`, `emit`, `send`, `media`, forms', navigation and the platform's. */
internal val builtInSteps: Map<String, StepHandler> = buildMap {
    put("set", StepHandler { step, _ ->
        val target = step["set"]
        val route = if (target is String) route(target) else (target as? List<*>)?.map { it as Any } ?: return@StepHandler
        set(route, step["to"])
    })
    put("track", StepHandler { step, _ ->
        when (val track = step["track"]) {
            // The event and its properties in one, as an event's own item is.
            is Map<*, *> -> {
                val name = track["event"]?.toString() ?: return@StepHandler
                analytics.track(name, track.filterKeys { it != "event" }.mapKeys { it.key.toString() })
            }
            // Its name, with its properties at `with`, as `emit` takes them.
            is String -> analytics.track(track, (step["with"] as? Map<*, *>).orEmpty().mapKeys { it.key.toString() })
        }
    })
    put("emit", StepHandler { step, _ ->
        val name = step["emit"]?.toString() ?: return@StepHandler
        emit(name, (step["with"] as? Map<*, *>).orEmpty().mapKeys { it.key.toString() })
    })
    put("send", StepHandler { step, _ ->
        // A message on the socket at that url, which some expression must be reading.
        val url = step["send"]?.toString() ?: return@StepHandler
        reactive.send(url, step["message"])
    })
    put("add", StepHandler { step, _ -> addStep(step) })
    put("remove", StepHandler { step, _ -> removeStep(step) })
    put("media", StepHandler { step, _ -> media(step) })
    put("scroll", StepHandler { step, _ -> scroll(step) })
    put("pay", StepHandler { step, _ -> pay(step) })
    put("haptic", StepHandler { step, _ -> (haptics ?: feedback).perform(step["haptic"].toString()) })
    put("wait", StepHandler { step, _ -> (step["wait"] as? Number)?.toLong()?.let { kotlinx.coroutines.delay(it) } })
    for (name in listOf("submit", "reset", "focus", "blur")) put(name, StepHandler { step, _ -> formStep(step) })
    for (name in NAVIGATION_STEPS) put(name, StepHandler { step, _ -> navigate(step) })
    putAll(platformSteps)
}

/** Does [step] with the handler of the first of its keys that names one, an app's own before a built-in; false if none does. */
internal suspend fun Spellbook.handle(step: Map<*, *>, element: Any?): Boolean {
    for (key in step.keys) {
        val handler = steps[key] ?: builtInSteps[key] ?: continue
        with(handler) { perform(step, element) }
        return true
    }
    return false
}

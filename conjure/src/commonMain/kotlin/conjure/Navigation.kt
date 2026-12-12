package conjure

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.flow.first
import spellbook.reactive.Computed
import spellbook.reactive.Route
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/*
 * Navigation, kept in the store as data:
 *
 * - `session.tab`: the tab, whose screen is at the bottom of everything;
 * - `session.stack`: the entries over it, each {screen, with, transition, present};
 * - `session.screen` and `session.with`: the screen showing, under any sheet or dialog, and the arguments of the top
 *   entry, for content that wants them.
 *
 * Content configures it at `nav`:
 *
 * - `nav.screens.<screen>`: {transition, present} for a screen wherever it is pushed;
 * - `nav.links`: [{path: "detail/{id}", screen: "detail", ...}], for `open` to match a link against.
 *
 * A screen is drawn as the component of its name, with its arguments as its values, so its template reads them with
 * `item`, along with its `depth` in the stack, 0 for a tab's screen, so it can offer a way back. A transition is `"fade"`, `"slide"`, `"slideUp"`, `"scale"`, `"none"`, the name of one in the theme's
 * `transitions`, or a spec: {type, from: "end", "start", "bottom" or "top", duration, easing: "standard", "emphasized"
 * or "linear"}. It is chosen by the push itself, else by `nav.screens`, else by the theme's `transitions.push`, and
 * `transitions.tab` for switching tabs. `present` is "screen", "sheet" or "dialog"; sheets and dialogs are drawn over
 * the screen below them, and a tap outside them goes back.
 */

internal val STACK: Route = listOf("session", "stack")
internal val TAB: Route = listOf("session", "tab")
internal val SCREEN: Route = listOf("session", "screen")
private val WITH: Route = listOf("session", "with")

/** Performs one navigation step, if [step] is one; false if it isn't. */
internal suspend fun Spellbook.navigate(step: Map<*, *>): Boolean {
    val before = read(SCREEN)
    val kind = NAVIGATION_STEPS.firstOrNull { it in step } ?: return false
    if (!move(step)) return false
    emit("navigate", mapOf("step" to kind, "screen" to read(SCREEN), "from" to before))
    return true
}

private val NAVIGATION_STEPS = listOf("push", "replace", "back", "dismiss", "popTo", "root", "tab", "open")

private suspend fun Spellbook.move(step: Map<*, *>): Boolean {
    val stack = entries()
    val next: List<Map<String, Any?>> = when {
        "push" in step -> stack + entry(step["push"], step)
        "replace" in step -> stack.dropLast(1) + entry(step["replace"], step)
        "back" in step || "dismiss" in step -> stack.dropLast(1)
        "popTo" in step -> stack.indexOfLast { it["screen"] == step["popTo"] }.let { if (it < 0) stack else stack.take(it + 1) }
        "root" in step -> emptyList()
        "tab" in step -> {
            set(TAB, step["tab"].toString())
            emptyList()
        }
        "open" in step -> link(step["open"]?.toString().orEmpty())?.let { stack + it } ?: return true
        else -> return false
    }
    set(STACK, next)
    val tab = read(TAB)?.toString()
    set(SCREEN, next.lastOrNull { it["present"] == null || it["present"] == "screen" }?.get("screen") ?: tab)
    set(WITH, next.lastOrNull()?.get("with"))
    return true
}

private fun entry(screen: Any?, step: Map<*, *>): Map<String, Any?> = buildMap {
    put("screen", screen.toString())
    step["with"]?.let { put("with", it) }
    step["transition"]?.let { put("transition", it) }
    step["present"]?.let { put("present", it) }
}

/** The entry `nav.links` makes of [link], such as "detail/42" or "conjure://detail/42?from=home", or null. */
private suspend fun Spellbook.link(link: String): Map<String, Any?>? {
    val path = link.substringAfter("://").substringBefore('?').trim('/')
    val query = link.substringAfter('?', "").split('&').filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
    val parts = path.split('/')
    for (spec in (read(listOf("nav", "links")) as? List<*>).orEmpty().filterIsInstance<Map<*, *>>()) {
        val pattern = spec["path"]?.toString()?.trim('/')?.split('/') ?: continue
        if (pattern.size != parts.size) continue
        val with = HashMap<String, Any?>(query)
        val matched = pattern.indices.all { i ->
            val p = pattern[i]
            if (p.startsWith("{") && p.endsWith("}")) { with[p.removeSurrounding("{", "}")] = parts[i]; true } else p == parts[i]
        }
        if (matched) return entry(spec["screen"], spec + ("with" to with))
    }
    return null
}

internal suspend fun Spellbook.read(route: Route): Any? =
    (reactive.stream(reading(route)).first { it !is Computed.Loading } as? Computed.Value)?.value

@Suppress("UNCHECKED_CAST")
private suspend fun Spellbook.entries(): List<Map<String, Any?>> =
    (read(STACK) as? List<*>).orEmpty().filterIsInstance<Map<*, *>>().map { it as Map<String, Any?> }

private fun screenValues(entry: Map<*, *>, presented: Any?): Map<String, Any?> =
    mapOf("screen" to entry["screen"], "presented" to (presented ?: "screen"), "with" to entry["with"])

/** What is drawn for an entry: the component of its screen's name, its arguments as its values. */
private fun drawn(entry: Map<*, *>): Map<*, *> = ((entry["with"] as? Map<*, *>).orEmpty()) + ("type" to entry["screen"])

private class Shown(val depth: Int, val entry: Map<*, *>, val tab: Any?) {
    override fun equals(other: Any?) = other is Shown && other.depth == depth && other.entry == entry && other.tab == tab
    override fun hashCode() = depth * 31 + entry.hashCode()
}

/** The `navigator` primitive: the screen showing, with the transition content chose, and any sheet or dialog over it. */
@Composable
internal fun Navigator(node: Map<*, *>) {
    val look = LocalLook.current
    val perform = rememberPerform()
    val stack = (valueAt("session.stack") as? List<*>).orEmpty().filterIsInstance<Map<*, *>>()
    val tab = valueAt("session.tab")
    val screens = valueAt("nav.screens") as? Map<*, *>
    fun present(entry: Map<*, *>) = entry["present"] ?: (screens?.get(entry["screen"]) as? Map<*, *>)?.get("present")
    fun transition(entry: Map<*, *>?) = entry?.get("transition") ?: (screens?.get(entry?.get("screen")) as? Map<*, *>)?.get("transition")

    val baseIndex = stack.indexOfLast { present(it).let { p -> p == null || p == "screen" } }
    val base = if (baseIndex >= 0) Shown(baseIndex + 1, stack[baseIndex], tab) else Shown(0, mapOf("screen" to tab), tab)
    val overlays = stack.drop(baseIndex + 1)

    // What is on top, shown and then hidden, as events.
    val emit = rememberEmit()
    val top = stack.lastOrNull() ?: mapOf("screen" to tab)
    val showing = remember { arrayOfNulls<Pair<Map<*, *>, TimeMark>>(1) }
    if (tab != null) LaunchedEffect(stack.size, top) {
        showing[0]?.let { (entry, since) -> emit("screen.hidden", screenValues(entry, present(entry)) + ("shownFor" to since.elapsedNow().inWholeMilliseconds)) }
        emit("screen.shown", screenValues(top, present(top)) + ("depth" to stack.size))
        showing[0] = top to TimeSource.Monotonic.markNow()
    }

    Box(node.modifierFor()) {
        if (tab != null || base.depth > 0) AnimatedContent(
            base,
            transitionSpec = {
                val forward = targetState.depth > initialState.depth
                val switchedTab = targetState.depth == 0 && initialState.depth == 0
                val spec = when {
                    switchedTab -> look.transition("tab") ?: look.transition("fade")
                    forward -> look.transition(transition(targetState.entry)) ?: look.transition("push")
                    else -> look.transition(transition(initialState.entry)) ?: look.transition("push")
                }
                (spec ?: Transition("slide", "end", 300, FastOutSlowInEasing)).motion(forward)
            },
        ) { shown ->
            Box(Modifier.fillMaxSize()) {
                CompositionLocalProvider(LocalSlot provides Slot.InBox(this), LocalPending provides null, LocalScreen provides shown.entry["screen"]) { Render(drawn(shown.entry) + ("depth" to shown.depth)) }
            }
        }
        for ((i, overlay) in overlays.withIndex()) {
            val sheet = present(overlay) == "sheet"
            Box(
                Modifier.fillMaxSize().background(look.colour("scrim") ?: Color.Black.copy(alpha = 0.5f))
                    .clickable(remember { MutableInteractionSource() }, null) { perform(mapOf("back" to true), null) },
                contentAlignment = if (sheet) Alignment.BottomCenter else Alignment.Center,
            ) {
                AnimatedVisibility(
                    visible = true,
                    enter = if (sheet) slideInVertically { it } + fadeIn() else scaleIn(initialScale = 0.9f) + fadeIn(),
                ) {
                    Box(Modifier.clickable(remember { MutableInteractionSource() }, null) {}) {
                        CompositionLocalProvider(LocalSlot provides Slot.InBox(this), LocalPending provides null, LocalScreen provides overlay["screen"]) {
                            Render(drawn(overlay) + mapOf("presented" to present(overlay), "depth" to baseIndex + 2 + i))
                        }
                    }
                }
            }
        }
    }
}

/** A transition, resolved from its name or spec. */
internal class Transition(val type: String, val from: String, val duration: Int, val easing: Easing) {
    fun motion(forward: Boolean): ContentTransform {
        val time = tween<Float>(duration, easing = easing)
        val sign = if (forward) 1 else -1
        return when (type) {
            "none" -> EnterTransition.None togetherWith ExitTransition.None
            "fade" -> fadeIn(time) togetherWith fadeOut(time)
            "scale" -> (scaleIn(time, initialScale = if (forward) 0.92f else 1.08f) + fadeIn(time)) togetherWith
                (scaleOut(time, targetScale = if (forward) 1.08f else 0.92f) + fadeOut(time))
            else -> {
                val slide = tween<androidx.compose.ui.unit.IntOffset>(duration, easing = easing)
                when (from) {
                    "bottom", "top" -> {
                        val s = if (from == "bottom") sign else -sign
                        if (forward) slideInVertically(slide) { it * s } togetherWith fadeOut(time)
                        else fadeIn(time) togetherWith slideOutVertically(slide) { -it * s }
                    }
                    else -> {
                        val s = if (from == "start") -sign else sign
                        slideInHorizontally(slide) { it * s } togetherWith slideOutHorizontally(slide) { -it * s / 3 }
                    }
                }
            }
        }
    }
}

internal fun Look.transition(value: Any?): Transition? {
    val spec: Map<*, *> = when (value) {
        is Map<*, *> -> value
        is String -> transitions()[value] as? Map<*, *> ?: when (value) {
            "fade", "scale", "none" -> mapOf("type" to value)
            "slide" -> mapOf("type" to "slide", "from" to "end")
            "slideUp" -> mapOf("type" to "slide", "from" to "bottom")
            else -> return null
        }
        else -> return null
    }
    return Transition(
        type = spec["type"]?.toString() ?: "slide",
        from = spec["from"]?.toString() ?: "end",
        duration = (spec["duration"] as? Number)?.toInt() ?: 300,
        easing = when (spec["easing"]) {
            "linear" -> LinearEasing
            "emphasized" -> CubicBezierEasing(0.2f, 0f, 0f, 1f)
            else -> FastOutSlowInEasing
        },
    )
}

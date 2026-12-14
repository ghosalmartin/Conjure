package conjure

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.MutableTransitionState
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
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.flow.first
import spellbook.reactive.Computed
import spellbook.reactive.Route
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/*
 * Navigation, kept in the store as data, and done with links; see Links.kt for the steps and how links resolve.
 *
 * - `session.tab`: the tab, whose screen is at the bottom of everything;
 * - `session.stacks.<tab>`: each tab's entries over its screen, each {link, pattern, screen, with, present, transition},
 *   kept when switching tabs;
 * - `session.stack`, the current tab's, `session.link`, the top entry's link, `session.screen`, the screen showing
 *   under any sheet or dialog, and `session.with`, the top entry's arguments, for content that wants them.
 *
 * A screen is drawn as the component of its name, with its arguments as its values, so its template reads them with
 * `item`, along with its `depth` in the stack, 0 for a tab's screen, so it can offer a way back. A transition is `"fade"`, `"slide"`, `"slideUp"`, `"scale"`, `"none"`, the name of one in the theme's
 * `transitions`, or a spec: {type, from: "end", "start", "bottom" or "top", duration, easing: "standard", "emphasized"
 * or "linear"}. It is chosen by the entry itself, else by `nav.screens`, else by the theme's `transitions.push`, and
 * `transitions.tab` for switching tabs. `present` is "screen", "sheet" or "dialog"; sheets and dialogs are drawn over
 * the screen below them, and a tap outside them goes back. A screen's state is kept while it is in a tab's stack, so
 * going back finds it as it was left.
 */

internal val STACK: Route = listOf("session", "stack")
internal val TAB: Route = listOf("session", "tab")
internal val SCREEN: Route = listOf("session", "screen")
internal val WITH: Route = listOf("session", "with")

internal suspend fun Spellbook.read(route: Route): Any? =
    (reactive.stream(reading(route)).first { it !is Computed.Loading } as? Computed.Value)?.value

private fun screenValues(entry: Map<*, *>, presented: Any?): Map<String, Any?> =
    mapOf("screen" to entry["screen"], "presented" to (presented ?: "screen"), "with" to entry["with"], "link" to entry["link"], "pattern" to entry["pattern"])

/** What is drawn for an entry: the component of its screen's name, its arguments as its values. */
private fun drawn(entry: Map<*, *>): Map<*, *> = ((entry["with"] as? Map<*, *>).orEmpty()) + ("type" to entry["screen"])

private class Shown(val depth: Int, val entry: Map<*, *>, val tab: Any?) {
    override fun equals(other: Any?) = other is Shown && other.depth == depth && other.entry == entry && other.tab == tab
    override fun hashCode() = depth * 31 + entry.hashCode()

    /** What its saved state is kept by while it is in a stack: its tab, depth and link. */
    val key: String get() = entryKey(tab, depth, entry)
}

private fun entryKey(tab: Any?, depth: Int, entry: Map<*, *>): String = "$tab/$depth/${entry["link"] ?: entry["screen"]}"

/** The keys of every entry in every tab's stack, each tab's screen among them: those whose saved state is kept. */
private fun live(stacks: Map<*, *>?, tab: Any?, stack: List<Map<*, *>>): Set<String> = buildSet {
    fun add(t: Any?, entries: List<*>) {
        add(entryKey(t, 0, mapOf("screen" to t)))
        entries.forEachIndexed { i, e -> (e as? Map<*, *>)?.let { add(entryKey(t, i + 1, it)) } }
    }
    stacks?.forEach { (t, entries) -> add(t, entries as? List<*> ?: emptyList<Any?>()) }
    add(tab, stack)
}

/** Whether what is drawn is under a sheet or a dialog, where its videos wait. */
internal val LocalCovered = compositionLocalOf { false }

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
    val top = stack.lastOrNull() ?: mapOf("screen" to tab, "link" to "tab/$tab")
    val showing = remember { arrayOfNulls<Pair<Map<*, *>, TimeMark>>(1) }
    if (tab != null) LaunchedEffect(stack.size, top) {
        showing[0]?.let { (entry, since) -> emit("screen.hidden", screenValues(entry, present(entry)) + ("shownFor" to since.elapsedNow().inWholeMilliseconds)) }
        emit("screen.shown", screenValues(top, present(top)) + ("depth" to stack.size))
        showing[0] = top to TimeSource.Monotonic.markNow()
    }

    // Each screen's state, such as how far its lists have scrolled and which entrances have played, is kept while it is
    // in a stack, so going back finds it as it was; once it is off every stack, it is forgotten.
    val saved = rememberSaveableStateHolder()
    val kept = remember { mutableSetOf<String>() }
    val live = live(valueAt("session.stacks") as? Map<*, *>, tab, stack)
    LaunchedEffect(live) {
        val gone = kept - live
        for (k in gone) saved.removeState(k)
        kept -= gone
    }

    Box(node.modifierFor()) {
        // Shared elements move between the screen going and the one coming; see Shared.
        SharedScreens(Modifier.fillMaxSize()) { if (tab != null || base.depth > 0) AnimatedContent(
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
            SideEffect { kept += shown.key }
            saved.SaveableStateProvider(shown.key) {
                SharedScreen {
                    Box(Modifier.fillMaxSize()) {
                        CompositionLocalProvider(LocalSlot provides Slot.InBox(this), LocalPending provides null, LocalCarried provides null, LocalScreen provides shown.entry["screen"], LocalCovered provides overlays.isNotEmpty()) { Render(drawn(shown.entry) + ("depth" to shown.depth)) }
                    }
                }
            }
        } }
        for ((i, overlay) in overlays.withIndex()) key(i, overlay["link"] ?: overlay["screen"]) {
            val sheet = present(overlay) == "sheet"
            Box(
                Modifier.fillMaxSize().background(look.colour("scrim") ?: Color.Black.copy(alpha = 0.5f))
                    .clickable(remember { MutableInteractionSource() }, null) { perform(mapOf("back" to true), null) },
                contentAlignment = if (sheet) Alignment.BottomCenter else Alignment.Center,
            ) {
                // Starting hidden, so it plays its way in.
                AnimatedVisibility(
                    visibleState = remember { MutableTransitionState(false).apply { targetState = true } },
                    enter = if (sheet) slideInVertically { it } + fadeIn() else scaleIn(initialScale = 0.9f) + fadeIn(),
                ) {
                    // A sheet follows a drag down, and goes back if let go far or fast enough.
                    Box((if (sheet) Modifier.dragToDismiss { perform(mapOf("back" to true), null) } else Modifier).clickable(remember { MutableInteractionSource() }, null) {}) {
                        CompositionLocalProvider(LocalSlot provides Slot.InBox(this), LocalPending provides null, LocalCarried provides null, LocalScreen provides overlay["screen"], LocalCovered provides (i < overlays.lastIndex)) {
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

package conjure

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import spellbook.Compute
import spellbook.reactive.Computed
import spellbook.reactive.Reactive
import spellbook.reactive.Route

/**
 * What the hooks need: [reactive] to compute with, the store's own values at a route, before anything is computed,
 * for the inspector, a way to write to the store, and where tracked events go.
 */
public class Spellbook(
    public val reactive: Reactive,
    private val stored: (Route) -> Flow<Any?>,
    private val write: suspend (Route, Any?) -> Unit,
    /** Where the events that content tracks go. */
    public val analytics: Analytics = Analytics.None,
) {
    /** Writes [value] at [route]; everything computed from it follows. */
    public suspend fun set(route: Route, value: Any?): Unit = write(route, value)

    /** What the store holds at [route], expressions uncomputed. */
    public fun stored(route: Route): Flow<Any?> = stored.invoke(route)

    /** The platform the app runs on, which [SpellbookProvider] sets, for events to carry. */
    public var platform: String? = null
        internal set

    /** What every event carries about where it happened, which the app gives: device, OS, app version, locale... */
    public var device: Map<String, Any?> = emptyMap()

    /** This run of the app, for events to say which run they belong to. */
    public val session: String = randomId()

    internal var sequence: Long = 0
}

/**
 * Where the events content tracks are sent: a `track` step in an action, performed on a tap or when a component
 * appears. The app decides where they go; the hooks only hand them over, computed.
 */
public fun interface Analytics {
    public fun track(event: String, properties: Map<String, Any?>)

    public companion object {
        public val None: Analytics = Analytics { _, _ -> }
    }
}

/** A route written with dots, as `user.history.i0042.progress`; numeric parts are list indices. */
public fun route(path: String): Route = if (path.isEmpty()) emptyList() else path.split('.').map { it.toIntOrNull() ?: it }

/** The expression that reads [route]. */
public fun reading(route: Route): Map<String, Any?> = mapOf(Compute.RETURNS to mapOf("from" to route))

public val LocalSpellbook = staticCompositionLocalOf<Spellbook> { error("No Spellbook here: wrap the app in SpellbookProvider") }

/** Where long-pressed components are shown; there is one only in debug builds. */
internal class Inspector {
    var route by mutableStateOf<Route?>(null)
    var value by mutableStateOf<Any?>(null)
    var element by mutableStateOf<Any?>(null)
    var open by mutableStateOf(false)

    /** Shows [route] and [value]; with an [element], what is at [route] is a template, computed with it as `item`. */
    fun show(route: Route?, value: Any?, element: Any? = null) {
        this.route = route
        this.value = value
        this.element = element
        open = true
    }

    fun close() {
        open = false
    }
}

internal val LocalInspector = staticCompositionLocalOf<Inspector?> { null }

/**
 * Makes [spellbook] available to the hooks below, drawing components from the templates for [platform]: those at
 * `ux.<platform>`, and for what it doesn't define, those at `ux.common`. With [debug], a long press on a component
 * shows what the store holds behind it and what that computes to; without it, nothing of the inspector is installed.
 */
@Composable
public fun SpellbookProvider(spellbook: Spellbook, platform: String, debug: Boolean, content: @Composable () -> Unit) {
    val inspector = remember(debug) { if (debug) Inspector() else null }
    val scope = rememberCoroutineScope()
    val templates = remember(spellbook, platform, scope) { Templates(spellbook, platform, scope) }
    spellbook.platform = platform
    LaunchedEffect(spellbook) { spellbook.emit("app.start", mapOf("debug" to debug)) }
    CompositionLocalProvider(LocalSpellbook provides spellbook, LocalInspector provides inspector, LocalTemplates provides templates, LocalActionScope provides scope) {
        // The tokens at `themes.common`, with those at `themes.<platform>` over them, section by section, and over both,
        // `themes.overrides`, for what the user chooses, or new content sets, while the app runs.
        val common = valueAt("themes.common") as? Map<*, *>
        val own = valueAt("themes.$platform") as? Map<*, *>
        val overrides = valueAt("themes.overrides") as? Map<*, *>
        val look = remember(common, own, overrides) { Look(merged(merged(common.orEmpty(), own.orEmpty()), overrides.orEmpty())) }
        Box(Modifier.fillMaxSize()) {
            CompositionLocalProvider(LocalLook provides look) { content() }
            if (inspector != null) InspectorSheet(inspector)
        }
    }
}

/** What [expression] computes to, kept up to date; null until the first result. */
@Composable
public fun computed(expression: Any?): Computed? {
    val spellbook = LocalSpellbook.current
    val state by produceState<Computed?>(null, spellbook, expression) {
        spellbook.reactive.stream(expression).collect { value = it }
    }
    return state
}

/** What the route at [path] computes to: its value, or what its stored expression computes to. */
@Composable
public fun computedAt(path: String): Computed? = computed(reading(route(path)))

/** The value [computedAt] [path] gives, or null while it loads or if it fails. */
@Composable
public fun valueAt(path: String): Any? = (computedAt(path) as? Computed.Value)?.value

/** A function that writes to the store, for event handlers. */
@Composable
public fun rememberWrite(): (path: String, value: Any?) -> Unit {
    val spellbook = LocalSpellbook.current
    val scope = rememberCoroutineScope()
    return remember(spellbook, scope) { { path, value -> scope.launch { spellbook.set(route(path), value) } } }
}

@OptIn(ExperimentalFoundationApi::class)
internal fun Modifier.clickable(onClick: () -> Unit, onLongClick: (() -> Unit)?): Modifier =
    combinedClickable(onClick = onClick, onLongClick = onLongClick)

private fun merged(base: Map<*, *>, over: Map<*, *>): Map<*, *> = (base.keys + over.keys).associateWith { key ->
    val a = base[key]
    val b = over[key]
    if (a is Map<*, *> && b is Map<*, *>) a + b else b ?: a
}

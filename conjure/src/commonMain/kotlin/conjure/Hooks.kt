package conjure

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import spellbook.Compute
import spellbook.reactive.Computed
import spellbook.reactive.Reactive
import spellbook.reactive.Route
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.time.TimeMark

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
    /** An app's own primitives, by type, drawn as the built-in ones are; see [Primitive]. */
    public val primitives: Map<String, Primitive> = emptyMap(),
    /** An app's own action steps, by the key that marks them; see [StepHandler]. */
    public val steps: Map<String, StepHandler> = emptyMap(),
    /** Writes many routes at once, as one change, as a store's batch does; without it, they are written one by one. */
    private val writeAll: (suspend (List<Pair<Route, Any?>>) -> Unit)? = null,
    /**
     * Where work runs that must outlive whatever started it: the actions of rules at `events.on`, and payments, which a
     * rotation or a screen going away must not cut short. It is the Spellbook's own, on the main thread where there is
     * one, as actions drawn on screen are; give one the app cancels when it is done with the Spellbook, if it likes.
     */
    public val scope: CoroutineScope = CoroutineScope(SupervisorJob() + mainOrDefault()),
) {
    /** Writes every route and value of [updates] as one change, where the store can, so nothing sees half of them. */
    public suspend fun setAll(updates: List<Pair<Route, Any?>>) {
        val all = writeAll
        if (all != null) all(updates) else for ((route, value) in updates) write(route, value)
    }

    /** What the platform does for actions, which [SpellbookProvider] installs; see [Host]. */
    public var host: Host = Host.None

    /**
     * The schemes `openUrl` steps may open, besides the app's own: [DefaultUrlSchemes] unless the app gives others,
     * such as a partner app's scheme.
     */
    public var urlSchemes: Set<String> = DefaultUrlSchemes

    /** Local notifications and the permission to show them, which the app installs; see [Notifications]. */
    public var notifications: Notifications = Notifications.None

    /** Registers for remote notifications once they are allowed; see [PushProvider]. */
    public var push: PushProvider = PushProvider.None

    /** Writes [value] at [route]; everything computed from it follows. */
    public suspend fun set(route: Route, value: Any?): Unit = write(route, value)

    /** What the store holds at [route], expressions uncomputed. */
    public fun stored(route: Route): Flow<Any?> = stored.invoke(route)

    /** The platform the app runs on, which [SpellbookProvider] sets, for events to carry. */
    public var platform: String? = null
        internal set

    /** What every event carries about where it happened, which the app gives: device, OS, app version, locale... */
    public var device: Map<String, Any?> = emptyMap()

    /** What `haptic` steps make the device do; the platform's haptic feedback unless the app gives its own. */
    public var haptics: Haptics? = null

    internal var feedback: Haptics = Haptics.None

    /** This run of the app, for events to say which run they belong to. */
    public val session: String = randomId()

    internal var sequence: Long = 0

    /** One event at a time counts itself at `events.seen`, takes its place in [sequence] and makes the install's id. */
    internal val events: Mutex = Mutex()

    /** When rules last ran for each event, to tell a loop of rules from a burst of events; see [emit]. */
    internal val ruleRuns: MutableMap<String, ArrayDeque<TimeMark>> = HashMap()

    /** The events whose rules are held back as a loop, said once each time; see [emit]. */
    internal val looping: MutableSet<String> = HashSet()

    /** What `app.state` was last written as, "foreground" or "background"; see [appState]. */
    internal var appState: String? = null

    /** Whether `app.start` has been emitted: once for each Spellbook, however often a provider of it is drawn. */
    internal var started: Boolean = false

    /** The video and audio players drawn now, by `id`, for `media` steps to control; see [MediaController]. */
    public val media: MediaControllers = MediaControllers()

    /** The lists drawn now with an `id`, for `scroll` steps to move; see Lists. */
    @kotlin.concurrent.Volatile
    internal var scrollers: Map<String, Scrolling> = emptyMap()

    /** One list change at a time, for `add` and `remove`; see Collections. */
    internal val lists: Mutex = Mutex()

    /** One navigation at a time, so a link from outside and a tap can't each undo the other's; see Links. */
    internal val navigation: Mutex = Mutex()

    /** The forms drawn, and the focus actions ask for; see Forms. */
    internal val forms: Forms = Forms()

    /** The app around Conjure, given the links content opens before Conjure is; see HostNavigation. */
    public var hostNavigation: HostNavigation? = null

    /** Where `pay` steps pay: Google Pay on Android, Apple Pay on iOS, none on desktop, unless the app gives others; see Payments. */
    public var payments: Payments = platformPayments()

    /** The ids of the payments under way, so a second tap doesn't pay again; see Payments. */
    internal val paying: MutableSet<String> = HashSet()

    /** Guards [paying]. */
    internal val payingLock: Mutex = Mutex()
}

/** The main thread's dispatcher, or where there is none, as in tests on the JVM, the default one. */
private fun mainOrDefault(): CoroutineDispatcher =
    runCatching { Dispatchers.Main.immediate.also { it.isDispatchNeeded(EmptyCoroutineContext) } }.getOrDefault(Dispatchers.Default)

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
    // Actions, and the lifecycle's, run in the spellbook's scope, not this composition's: an activity made again on a
    // rotation, or a drop-in screen taken away, mustn't cut an action off halfway and leave what it set stuck.
    spellbook.platform = platform
    // Once a run: a drop-in screen drawn again, or an activity made again on a rotation, isn't the app starting.
    LaunchedEffect(spellbook) {
        if (spellbook.started) return@LaunchedEffect
        spellbook.started = true
        spellbook.emit("app.start", mapOf("debug" to debug))
    }
    LaunchedEffect(spellbook, spellbook.payments) { spellbook.checkPayments() }
    val renderers = LocalRenderers.current
    val own = remember(spellbook, renderers) { renderers + spellbook.primitives.mapValues { renderer(it.value) } }
    CompositionLocalProvider(LocalSpellbook provides spellbook, LocalInspector provides inspector, LocalTemplates provides templates, LocalActionScope provides spellbook.scope, LocalRenderers provides own, LocalDebug provides debug) {
        PlatformGlue(spellbook, platform)
        // Every theme, and the one chosen at `themes.current`; see Themes.
        // The app's MaterialTheme is the theme "host", unless content has its own of that name; see DropIn.
        val content = valueAt("themes") as? Map<*, *>
        val host = hostTheme()
        val all = remember(content, host) { if (content?.get("host") != null) content else content.orEmpty() + ("host" to host) }
        val fonts = LocalFonts.current
        val themes = remember(all, platform, fonts) { Themes(all, platform, fonts) }
        val current = themes.named(content?.get("current")?.toString() ?: "host".takeIf { content == null }, isSystemInDarkTheme())
        val look = remember(themes, current) { themes.look(current) }
        DeviceTraits()
        Box(Modifier.fillMaxSize()) {
            CompositionLocalProvider(LocalLook provides look, LocalThemes provides themes) { MotionPreferences(spellbook) { AppearRules(spellbook) { PlatformHaptics(spellbook); content() } } }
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
internal fun Modifier.clickable(
    onClick: () -> Unit,
    onLongClick: (() -> Unit)?,
    onClickLabel: String? = null,
    interactions: MutableInteractionSource? = null,
    onDoubleClick: (() -> Unit)? = null,
): Modifier =
    if (interactions == null) combinedClickable(onClickLabel = onClickLabel, onClick = onClick, onLongClick = onLongClick, onDoubleClick = onDoubleClick)
    else combinedClickable(interactions, null, onClickLabel = onClickLabel, onClick = onClick, onLongClick = onLongClick, onDoubleClick = onDoubleClick)



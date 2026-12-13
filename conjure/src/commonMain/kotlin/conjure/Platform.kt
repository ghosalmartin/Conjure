package conjure

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.intl.Locale
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/*
 * The platform, as actions, events and state, so content can use it like anything else.
 *
 * Steps:
 * - `{"share": {"text", "url", "title"}}`: the system share sheet; on desktop, the text and URL are copied instead.
 * - `{"copy": text}`: puts text on the clipboard.
 * - `{"openUrl": url}`: opens a URL outside the app, in the browser or the app that handles it, if its scheme is one of
 *   [Spellbook.urlSchemes], http, https, mailto, tel and sms unless the app says otherwise, or the app's own. Any other,
 *   such as `intent:` or `file:`, which content from a server could otherwise use to reach into other apps, is refused,
 *   and `error` says so.
 * - `{"notifications": "request"}`, `{"notify": {...}}` and `{"cancelNotification": id}`: see Notifications.kt.
 *
 * Events: `app.foreground` and `app.background`, as the app comes and goes, with `app.state` written as "foreground"
 * or "background".
 *
 * State, at `device`, kept up to date ([updateDevice] writes it, and every event carries it):
 * - `platform`, `os`, `model`, `locale` and `timezone`;
 * - `screen`, {width, height} in dp, `width`, its size class, "compact" (under 600), "medium" (under 840) or
 *   "expanded", for adaptive layouts to choose with `either`, and `orientation`, "portrait" or "landscape";
 * - `online`, true or false, where the platform can tell; desktop assumes true;
 * - `notifications`, the permission, and `pushToken`; see Notifications.kt.
 */

/** What the platform does for the steps that need it: opening URLs, the clipboard and the share sheet. */
public interface Host {
    public fun openUrl(url: String)
    public fun copy(text: String)
    public fun share(text: String?, url: String?, title: String?)

    /** Whether [url] is the app's own, in a scheme it handles itself, for `openUrl` to open whatever its scheme. */
    public fun ownsUrl(url: String): Boolean = false

    public companion object {
        /** A host that does nothing, until [SpellbookProvider] installs the platform's. */
        public val None: Host = object : Host {
            override fun openUrl(url: String) {}
            override fun copy(text: String) {}
            override fun share(text: String?, url: String?, title: String?) {}
        }
    }
}

/** The steps that need the platform. */
internal val platformSteps: Map<String, StepHandler> = mapOf(
    "share" to StepHandler { step, _ ->
        val spec = step["share"]
        if (spec is Map<*, *>) host.share(spec["text"]?.toString(), spec["url"]?.toString(), spec["title"]?.toString())
        else if (spec != null) host.share(spec.toString(), null, null)
    },
    "copy" to StepHandler { step, _ -> step["copy"]?.toString()?.let { host.copy(it) } },
    "openUrl" to StepHandler { step, _ -> step["openUrl"]?.toString()?.let { openUrl(it) } },
) + notificationSteps

/** The schemes `openUrl` opens unless the app gives others at [Spellbook.urlSchemes]. */
public val DefaultUrlSchemes: Set<String> = setOf("http", "https", "mailto", "tel", "sms")

/** Opens [url] with the [Host], if its scheme is allowed; see the top of this file. */
internal suspend fun Spellbook.openUrl(url: String) {
    val scheme = Regex("^([A-Za-z][A-Za-z0-9+.-]*):").find(url.trim())?.groupValues?.get(1)?.lowercase()
    if (scheme != null && (scheme in urlSchemes.map { it.lowercase() } || host.ownsUrl(url))) return host.openUrl(url.trim())
    val message = "Conjure doesn't open URLs in the scheme ${scheme ?: "(none)"}; add it to spellbook.urlSchemes to allow it"
    println("Conjure: $message")
    emit("error", mapOf("type" to "openUrl", "url" to url, "message" to message))
}

/**
 * Writes [values] into `device`, key by key, so writers of different keys never undo each other's, and keeps
 * [Spellbook.device], which every event carries, in step. Anything that knows about the device writes through this.
 */
public suspend fun Spellbook.updateDevice(values: Map<String, Any?>) {
    if (values.isEmpty()) return
    device = device + values
    setAll(values.map { (key, value) -> listOf("device", key) to value })
}

/** The size class of a window [width] dp wide: "compact", "medium" or "expanded". */
public fun widthClass(width: Float): String = when {
    width < 600f -> "compact"
    width < 840f -> "medium"
    else -> "expanded"
}

/**
 * Writes `app.state` and emits `app.foreground` or `app.background`, once for each change. In the background, sockets
 * close, keeping their latest values, and players pause; back in the foreground, sockets open again and the players
 * that were playing play on. Content can keep a player going with `"background": "play"`, for audio, say.
 */
public suspend fun Spellbook.appState(foreground: Boolean) {
    val state = if (foreground) "foreground" else "background"
    // Kept here rather than read back from the store, which what is computed follows only a moment later.
    if (appState == state) return
    appState = state
    set(APP_STATE, state)
    reactive.connected = foreground
    if (foreground) media.resume() else media.pause()
    emit("app.$state")
}

private val APP_STATE = listOf("app", "state")

/** What the platform says about the device that doesn't change while the app runs: `os`, `model`, `timezone`... */
@Composable
internal expect fun platformDevice(): Map<String, Any?>

/** Whether the device is online, as it changes; desktop says true. */
@Composable
internal expect fun rememberOnline(): Flow<Boolean>

/** The platform's share sheet and clipboard, with [openUrl] for opening URLs. */
@Composable
internal expect fun rememberHost(openUrl: (String) -> Unit): Host

/** The platform's notifications. */
@Composable
internal expect fun rememberNotifications(): Notifications

/**
 * Connects [spellbook] to the platform, as [SpellbookProvider] does: installs the [Host] and, unless the app installed
 * its own, the platform's [Notifications]; writes `device` and `app.state`, emitting `app.foreground` and
 * `app.background`; and opens the links waiting in [SystemLinks] and the notifications waiting in [PushInbox], when it
 * is the first provider drawn whose navigation is ready, as only one drains them at a time.
 */
@Composable
internal fun PlatformGlue(spellbook: Spellbook, platform: String) {
    val uri = LocalUriHandler.current
    val host = rememberHost { runCatching { uri.openUri(it) } }
    spellbook.host = host
    // The host holds the activity, on Android, so it goes when this does, unless another has taken its place.
    DisposableEffect(spellbook, host) {
        spellbook.host = host
        onDispose { if (spellbook.host === host) spellbook.host = Host.None }
    }
    // The platform's, only if the app gave none of its own: on iOS, taking them on takes the notification centre too.
    if (spellbook.notifications === Notifications.None) spellbook.notifications = rememberNotifications()
    val scope = LocalActionScope.current

    // Lifecycle: started is in the foreground, stopped in the background.
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner, spellbook) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> scope?.launch { spellbook.appState(true) }
                Lifecycle.Event.ON_STOP -> scope?.launch { spellbook.appState(false) }
                else -> Unit
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }

    // The device: what doesn't change, then the window, whenever it does.
    val fixed = platformDevice()
    val locale = Locale.current.toLanguageTag()
    LaunchedEffect(spellbook, fixed, locale) { spellbook.updateDevice(fixed + mapOf("platform" to platform, "locale" to locale)) }
    val size = LocalWindowInfo.current.containerSize
    val density = LocalDensity.current.density
    val width = size.width / density
    val height = size.height / density
    LaunchedEffect(spellbook, width, height) {
        if (width > 0 && height > 0) spellbook.updateDevice(mapOf(
            "screen" to mapOf("width" to width.toInt(), "height" to height.toInt()),
            "width" to widthClass(width),
            "orientation" to if (width > height) "landscape" else "portrait",
        ))
    }
    val online = rememberOnline()
    LaunchedEffect(spellbook, online) { online.collect { spellbook.updateDevice(mapOf("online" to it)) } }

    // What comes from outside: links and notifications, waiting until navigation is ready.
    LaunchedEffect(spellbook) { launch { SystemLinks.drainInto(spellbook) }; PushInbox.drainInto(spellbook) }
    val channels = valueAt("notifications.channels")
    LaunchedEffect(spellbook, channels) {
        spellbook.notifications.channels((channels as? List<*>).orEmpty().filterIsInstance<Map<*, *>>())
        spellbook.updateDevice(mapOf("notifications" to spellbook.notifications.permission()))
    }
}

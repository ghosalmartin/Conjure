package conjure.gallery

import anysubscripts.Route
import anysubscripts.Store
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import conjure.Back
import conjure.Network
import conjure.emit
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import conjure.Analytics
import conjure.Persistence
import conjure.Storage
import conjure.fileStorage
import conjure.PerformanceOverlay
import conjure.Render
import conjure.Spellbook
import conjure.SpellbookProvider
import conjure.parseJson
import conjure.rememberBack
import conjure.route
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import spellbook.reactive.Reactive
import spellbook.reactive.Source

/**
 * Content pushed while the app runs, in debug builds: a JSON object of routes and what to put at each, as a newly
 * delivered piece of content. On Android, `adb shell am broadcast` delivers them.
 */
object DebugPushes {
    val pushes = MutableSharedFlow<String>(extraBufferCapacity = 64)
}

/**
 * A store holding the content in ../content, one file per route, as it would be delivered, with what content lists
 * at `persist` put back from the last run and kept from now on.
 */
suspend fun startGallery(scope: CoroutineScope, storage: Storage? = fileStorage("gallery.json"), device: Map<String, Any?> = emptyMap()): Spellbook {
    val store = Store(Dispatchers.Default)
    store.set(Route("session"), mapOf("tab" to "type", "screen" to "type", "stack" to emptyList<String>()))
    for ((path, json) in content) store.set(Route(*route(path).toTypedArray()), parseJson(json))
    val source = Source { route -> flow { emitAll(store.stream(Route(*route.toTypedArray()))) } }
    // Requests, sockets and the remote routes content defines at `remotes`; what they emit becomes events.
    val network = Network()
    var emitting: Spellbook? = null
    val reactive = Reactive(
        source, expressionsAt = { it.firstOrNull() == "ux" || it.firstOrNull() == "remotes" }, scope = scope,
        http = network.http, sockets = network.sockets, remotes = listOf("remotes"),
        events = { name, context -> emitting?.let { book -> scope.launch { book.emit(name, context) } } },
    )
    // Where tracked events go: here, the log, as the newest few at `log.events` for the Events tab to show, and the
    // console. An app would send them to its analytics instead, or as well.
    // Events come in bursts, as a scroll shows and hides rows, so the log is written at most every LOG_EVERY ms
    // rather than once an event, which would compute the Events screen again for each.
    val log = ArrayDeque<Map<String, Any?>>()
    val logLock = kotlinx.coroutines.sync.Mutex()
    var writing = false
    val analytics = Analytics { event, properties ->
        println("event $event $properties")
        scope.launch {
            val first = logLock.withLock {
                log.addFirst(properties + ("event" to event))
                while (log.size > LOGGED) log.removeLast()
                !writing.also { writing = true }
            }
            if (!first) return@launch
            delay(LOG_EVERY)
            val now = logLock.withLock { writing = false; log.toList() }
            store.set(Route("log", "events"), now)
        }
    }
    val spellbook = Spellbook(reactive, source::stream, write = { route, value -> store.set(Route(*route.toTypedArray()), value) }, analytics = analytics)
    spellbook.device = device
    emitting = spellbook
    if (storage != null) Persistence(spellbook, storage).apply {
        restore()
        keep(scope)
    }
    return spellbook
}

private const val LOGGED = 60
private const val LOG_EVERY = 400L

/**
 * The whole app: it draws the component `app`, as content defines it for [platform]. It knows no screen, colour, type
 * style, shape or action. [debug] turns on the inspector, the performance overlay and pushes. [back] is given the way
 * to go back, for the platform to connect to its own back gesture, button or key.
 */
@Composable
fun GalleryApp(platform: String, debug: Boolean, device: Map<String, Any?> = emptyMap(), back: @Composable (Back) -> Unit = {}) {
    MaterialTheme(colorScheme = darkColorScheme()) {
        // The computing runs off the main thread, for as long as the app is showing.
        val work = remember { CoroutineScope(SupervisorJob() + Dispatchers.Default) }
        DisposableEffect(work) { onDispose { work.cancel() } }
        val spellbook by produceState<Spellbook?>(null, work) { value = startGallery(work, device = device) }
        when (val ready = spellbook) {
            null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            else -> {
                if (debug) LaunchedEffect(ready) {
                    DebugPushes.pushes.collect { text ->
                        runCatching { parseJson(text) as Map<*, *> }.getOrNull()?.forEach { (path, value) -> ready.set(route(path.toString()), value) }
                    }
                }
                SpellbookProvider(ready, platform, debug) {
                    back(rememberBack())
                    Render(mapOf("type" to "app"))
                    if (debug) Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing), contentAlignment = Alignment.TopEnd) { PerformanceOverlay() }
                }
            }
        }
    }
}

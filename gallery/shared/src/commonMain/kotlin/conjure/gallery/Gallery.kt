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
import conjure.Payments
import conjure.emit
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import conjure.Analytics
import conjure.BundledContent
import conjure.ContentLoader
import conjure.Delivery
import conjure.MemoryStorage
import conjure.Persistence
import conjure.Storage
import conjure.encrypted
import conjure.fileStorage
import conjure.PerformanceOverlay
import conjure.Render
import conjure.Spellbook
import conjure.SpellbookProvider
import conjure.parseJson
import conjure.rememberBack
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.Deferred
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
 * A store holding the content in ../content, one file per route, loaded as bundled content, with what content lists
 * at `persist` put back from the last run, navigation and all, and kept from now on. [configure] adds what a platform
 * brings, such as its push provider.
 */
suspend fun startGallery(scope: CoroutineScope, storage: Storage? = fileStorage("gallery.json").encrypted(), device: Map<String, Any?> = emptyMap(), configure: (Spellbook) -> Unit = {}, payments: Payments? = null): Spellbook {
    val store = Store(Dispatchers.Default)
    store.set(Route("session"), mapOf("tab" to "type", "screen" to "type", "stack" to emptyList<String>()))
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
    val spellbook = Spellbook(
        reactive, source::stream,
        write = { route, value -> store.set(Route(*route.toTypedArray()), value) },
        analytics = analytics,
        writeAll = { updates -> store.batch(updates.map { (route, value) -> Route(*route.toTypedArray()) to value }) },
    )
    spellbook.device = device
    // The platform's payments unless the app gives others, such as FakePayments for a demo.
    if (payments != null) spellbook.payments = payments
    emitting = spellbook
    configure(spellbook)
    // The content built into the app, trusted as it is, so not checked; content from elsewhere would be layered over it.
    ContentLoader(spellbook, APP_VERSION, listOf(BundledContent(content)), validate = false).load()
    if (storage != null) Persistence(spellbook, storage, memory = memory).apply {
        restore()
        keep(scope)
    }
    return spellbook
}

/**
 * What content keeps `in` "memory": it outlives each Spellbook the gallery makes, as when Android makes the activity
 * again on a rotation, but not the app's process.
 */
private val memory = MemoryStorage()

/** The gallery's Spellbook and the scope its computing runs in, off the main thread, for as long as the process lives. */
private object Kept {
    private val work = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var started: Deferred<Spellbook>? = null

    /** The Spellbook, if it is made already. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val ready: Spellbook? get() = started?.takeIf { it.isCompleted }?.getCompleted()

    /** The Spellbook, made by [start] the first time it is asked for. */
    suspend fun spellbook(start: suspend (CoroutineScope) -> Spellbook): Spellbook =
        (started ?: work.async { start(work) }.also { started = it }).await()
}

private const val LOGGED = 60
private const val LOG_EVERY = 400L

/** The gallery's version, for content to say which it needs at `content.minimumApp`. */
const val APP_VERSION = "0.1.0"

/**
 * The whole app: it draws the component `app`, as content defines it for [platform]. It knows no screen, colour, type
 * style, shape or action. [debug] turns on the inspector, the performance overlay and pushes. [back] is given the way
 * to go back, for the platform to connect to its own back gesture, button or key. [payments] replaces the platform's.
 */
@Composable
fun GalleryApp(platform: String, debug: Boolean, device: Map<String, Any?> = emptyMap(), configure: (Spellbook) -> Unit = {}, payments: Payments? = null, back: @Composable (Back) -> Unit = {}) {
    MaterialTheme(colorScheme = darkColorScheme()) {
        // One Spellbook for the app's process, not one for each time the platform draws the app, so a rotation or a
        // window made again keeps everything in the store, and work under way, such as a payment, finishes in it.
        val spellbook by produceState(Kept.ready) { value = Kept.spellbook { work -> startGallery(work, device = device, configure = configure, payments = payments) } }
        when (val ready = spellbook) {
            null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            else -> {
                // Pushed content is checked as delivered content is, and applied whole or not at all.
                if (debug) LaunchedEffect(ready) {
                    val loader = ContentLoader(ready, APP_VERSION, emptyList())
                    DebugPushes.pushes.collect { text ->
                        val values = runCatching { parseJson(text) as Map<*, *> }.getOrNull() ?: return@collect
                        loader.apply(Delivery(values.mapKeys { it.key.toString() }, "push"))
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

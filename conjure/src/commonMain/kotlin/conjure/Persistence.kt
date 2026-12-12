package conjure

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Somewhere to keep text between runs: a file, preferences, anything. */
public interface Storage {
    public suspend fun read(): String?
    public suspend fun write(text: String)
}

/** A [Storage] in the file called [name] in the platform's place for an app's own files. */
public expect fun fileStorage(name: String): Storage

/**
 * Keeps the routes content lists at `persist` between runs, on the device: [restore] puts what
 * was kept back into the store, and [keep] saves those routes whenever they change, [quiet] milliseconds after the
 * last change. What is kept is a JSON object of routes and their values.
 */
public class Persistence(private val spellbook: Spellbook, private val storage: Storage, private val quiet: Long = 400) {

    /** Puts back what was kept, over whatever the store holds there now, then the navigation it kept; see [restoreNavigation]. */
    public suspend fun restore() {
        val text = runCatching { storage.read() }.getOrNull() ?: return
        val kept = runCatching { parseJson(text) as? Map<*, *> }.getOrNull() ?: return
        for ((path, value) in kept) spellbook.set(route(path.toString()), value)
        // Navigation is kept as links, resolved again against content as it is now.
        if (kept.keys.any { it.toString().let { p -> p == "session" || p.startsWith("session.") } }) spellbook.restoreNavigation()
    }

    /** Saves the routes at `persist` whenever they, or the list, change, until [scope] ends. */
    @OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
    public fun keep(scope: CoroutineScope) {
        scope.launch {
            spellbook.stored(listOf("persist"))
                .map { list -> (list as? List<*>).orEmpty().map { it.toString() } }
                .distinctUntilChanged()
                .flatMapLatest { paths -> snapshot(paths) }
                .distinctUntilChanged()
                .drop(1)
                .debounce(quiet)
                .collectLatest { values -> runCatching { storage.write(values.pretty()) } }
        }
    }

    private fun snapshot(paths: List<String>): Flow<Map<String, Any?>> =
        if (paths.isEmpty()) flowOf(emptyMap())
        else combine(paths.map { path -> spellbook.stored(route(path)).map { path to it } }) { it.toMap() }
}

package conjure

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Somewhere to keep text between runs: a file, preferences, anything. */
public interface Storage {
    public suspend fun read(): String?
    public suspend fun write(text: String)
}

/** A [Storage] in the file called [name] in the platform's place for an app's own files. */
public expect fun fileStorage(name: String): Storage

/**
 * A [Storage] in memory: what is kept lasts as long as this object, not past the app's process. Keep one for the app,
 * where it outlives a [Spellbook], in the Application or a ViewModel, and routes kept `in` "memory" come back whenever
 * a new Spellbook is made, after a rotation, say, or when an app that draws Conjure makes its screen again.
 */
public class MemoryStorage : Storage {
    private var text: String? = null
    override suspend fun read(): String? = text
    override suspend fun write(text: String) { this.text = text }
}

/**
 * Keeps the routes content lists at `persist`: each a route, kept on disk in [storage], so it lasts between runs, or
 * `{"route": "forms", "in": "memory"}`, kept in [memory], so it lasts as long as the app's process but not past it.
 *
 * Everything in the store is in memory while the Spellbook lives. Persisting a route keeps it past that: [restore]
 * puts back what was kept, and [keep] saves the routes whenever they change, [quiet] milliseconds after the last
 * change, and at once when the app goes to the background, where the system may end it without warning. What is kept
 * is a JSON object of routes and their values.
 */
public class Persistence(
    private val spellbook: Spellbook,
    private val storage: Storage,
    private val quiet: Long = 400,
    private val memory: Storage? = null,
) {
    private class Kept(val disk: Map<String, Any?>, val memory: Map<String, Any?>)

    /** Stands for what failed to be written: equal to nothing that could be kept, so it is written again. */
    private val UNSAVED: Map<String, Any?> = mapOf("" to Any())

    private val saving = Mutex()
    private var latest: Kept? = null
    private var saved: Kept? = null

    /**
     * Puts back what was kept, on disk and then in memory, newer, over it; then the navigation it kept; see
     * [restoreNavigation]. Only routes content still lists at `persist`, and in the same place, come back: a route
     * content no longer keeps is left as content has it.
     */
    public suspend fun restore() {
        val (disk, inMemory) = places(spellbook.stored(listOf("persist")).first())
        // The tab content starts with, to go back to if the one kept is no longer there.
        val startingTab = spellbook.stored(TAB).first()?.toString()
        val kept = read(storage).filterKeys { it in disk } + (memory?.let { m -> read(m).filterKeys { it in inMemory } } ?: emptyMap())
        for ((path, value) in kept) spellbook.set(route(path), value)
        // Navigation is kept as links, resolved again against content as it is now.
        if (kept.keys.any { it == "session" || it.startsWith("session.") }) spellbook.restoreNavigation(startingTab)
    }

    /** Saves the routes at `persist` whenever they, or the list, change, until [scope] ends. */
    @OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
    public fun keep(scope: CoroutineScope) {
        scope.launch {
            spellbook.stored(listOf("persist"))
                .map { list -> places(list) }
                .distinctUntilChanged()
                .flatMapLatest { (disk, memory) -> combine(snapshot(disk), snapshot(memory)) { d, m -> Kept(d, m) } }
                .distinctUntilChanged { a, b -> a.disk == b.disk && a.memory == b.memory }
                .drop(1)
                .onEach { latest = it }
                .debounce(quiet)
                .collectLatest { save(it) }
        }
        // The system may end an app in the background at any time, so what is waiting is written now.
        scope.launch {
            spellbook.stored(listOf("app", "state")).filter { it == "background" }.collect { flush() }
        }
    }

    /** Writes what has changed and is waiting to be saved, now. */
    public suspend fun flush() {
        latest?.let { save(it) }
    }

    /** Writes what differs from what was saved; what fails to be written stays unsaved, and is written again next time. */
    private suspend fun save(kept: Kept) = saving.withLock {
        val before = saved
        val disk = if (before != null && before.disk == kept.disk) before.disk
        else if (written { storage.write(kept.disk.pretty()) }) kept.disk else UNSAVED
        val memory = memory
        val inMemory = if (memory == null || (before != null && before.memory == kept.memory)) kept.memory
        else if (written { memory.write(kept.memory.pretty()) }) kept.memory else UNSAVED
        saved = Kept(disk, inMemory)
    }

    private inline fun written(write: () -> Unit): Boolean = try {
        write()
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        false
    }

    private suspend fun read(from: Storage): Map<String, Any?> {
        val text = runCatching { from.read() }.getOrNull() ?: return emptyMap()
        val kept = runCatching { parseJson(text) as? Map<*, *> }.getOrNull() ?: return emptyMap()
        return kept.mapKeys { it.key.toString() }
    }

    private fun snapshot(paths: List<String>): Flow<Map<String, Any?>> =
        if (paths.isEmpty()) flowOf(emptyMap())
        else combine(paths.map { path -> spellbook.stored(route(path)).map { path to it } }) { it.toMap() }

    private companion object {
        /** The routes at `persist` kept on disk, and those kept in memory. */
        fun places(list: Any?): Pair<List<String>, List<String>> {
            val disk = ArrayList<String>()
            val memory = ArrayList<String>()
            for (entry in (list as? List<*>).orEmpty()) when (entry) {
                is Map<*, *> -> entry["route"]?.toString()?.let { if (entry["in"] == "memory") memory += it else disk += it }
                null -> Unit
                else -> disk += entry.toString()
            }
            return disk to memory
        }
    }
}

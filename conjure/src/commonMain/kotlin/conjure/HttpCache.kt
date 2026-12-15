package conjure

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import spellbook.reactive.Http
import spellbook.reactive.HttpCache
import spellbook.reactive.HttpHeader
import spellbook.reactive.HttpRequest
import spellbook.reactive.HttpResponse
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.ExperimentalTime

/** Where an [HttpResponseCache] keeps what it stores: text by key, `null` to take one away. */
public interface HttpCacheStore {
    public suspend fun read(key: String): String?
    public suspend fun write(key: String, text: String?)
}

/** An [HttpCacheStore] in memory, lasting as long as this object. */
public class MemoryHttpCacheStore : HttpCacheStore {
    private val entries = mutableMapOf<String, String>()
    override suspend fun read(key: String): String? = entries[key]
    override suspend fun write(key: String, text: String?) {
        if (text == null) entries.remove(key) else entries[key] = text
    }
}

/**
 * An [HttpCacheStore] of files in the platform's place for caches, in a directory called [name]: Android's cache
 * directory (set with [useFilesOf], or give a context), iOS's Caches, and ~/.conjure/cache on desktop. The system may
 * clear it when space runs short, which a cache can bear.
 */
public expect fun httpCacheStore(name: String = "http"): HttpCacheStore

/** Thrown for a request whose policy is `only_if_cached` when nothing stored can answer it. */
public class NotCachedException(url: String) : Exception("Nothing cached for $url")

/**
 * A private HTTP cache, as RFC 9111 has one, in front of an [Http]. Give it to [Network], or wrap any client with
 * [wrap]. GET responses are kept in [store], [maxBytes] of them at most, the least recently used going first.
 *
 * Each request's `cache` policy, as content gives it, decides how the cache is used, as the Fetch standard has it:
 * - `default`: a stored response still fresh is used without asking the server; a stale one with an ETag or
 *   Last-Modified is checked with a conditional request, and used again if the server answers 304.
 * - `no_store`: neither read nor written. A request with conditional headers of its own is treated so too.
 * - `reload`: always fetched, and what comes back stored.
 * - `no_cache`: always checked with the server first, conditionally when it can be.
 * - `force_cache`: a stored response is used however old; otherwise fetched.
 * - `only_if_cached`: a stored response however old, or a [NotCachedException].
 *
 * Freshness is the response's `max-age`, or `Expires` less `Date`, or a tenth of the time since `Last-Modified`;
 * `no-store` responses aren't kept and `no-cache` ones are always checked. `Vary` is honoured. When the server can't be
 * reached, or answers 500, 502, 503 or 504, a stale response is used instead for as long as its `stale-if-error`
 * allows, or [staleIfError], whichever is longer, unless it says `must-revalidate`; so an app can choose to work
 * offline from what it last saw. A successful request other than GET or HEAD takes away what is stored for its URL.
 */
@OptIn(ExperimentalTime::class)
public class HttpResponseCache(
    private val store: HttpCacheStore = MemoryHttpCacheStore(),
    private val maxBytes: Long = 20L * 1024 * 1024,
    private val staleIfError: Duration = Duration.ZERO,
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    private val lock = Mutex()
    private var index: MutableMap<String, Used>? = null

    /** [http], with this cache in front of it. */
    public fun wrap(http: Http): Http = Http { send(it, http) }

    /** Sends [request] through [network], using and filling the cache as its policy says. */
    public suspend fun send(request: HttpRequest, network: Http): HttpResponse {
        val method = request.method.uppercase()
        if (method != "GET") {
            val response = network.send(request)
            if (method != "HEAD" && response.status in 200..399) forget(request.url)
            return response
        }
        val policy = if (request.headers.any { it.name.lowercase() in CONDITIONAL } || request.directives().containsKey("no-store")) HttpCache.NoStore else request.cache
        if (policy == HttpCache.NoStore) return network.send(request)

        val stored = if (policy == HttpCache.Reload) null else lookUp(request)
        when (policy) {
            HttpCache.ForceCache -> if (stored != null) return stored.response()
            HttpCache.OnlyIfCached -> return stored?.response() ?: throw NotCachedException(request.url)
            HttpCache.Default -> if (stored != null && stored.fresh(now())) return stored.response()
            else -> {}
        }

        val conditional = stored?.validators()?.takeIf { it.isNotEmpty() }
        val asked = now()
        val response = try {
            network.send(if (conditional != null) request.copy(headers = request.headers + conditional) else request)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            if (policy == HttpCache.Default && stored != null && stored.usableOnError(now())) return stored.response()
            throw e
        }
        val received = now()
        if (response.status == 304 && stored != null && conditional != null) {
            val updated = stored.revalidated(response, asked, received)
            keep(updated)
            return updated.response()
        }
        if (response.status in ERRORS && policy == HttpCache.Default && stored != null && stored.usableOnError(received)) return stored.response()
        val entry = Entry(request.url, response.status, response.headers, response.body, asked, received, varied(request, response.headers))
        if (entry.storable()) keep(entry) else if (stored != null || response.directives().containsKey("no-store")) forget(request.url)
        return response
    }

    // --- What is kept.

    private class Used(val bytes: Long, var at: Long)

    private class Entry(
        val url: String,
        val status: Int,
        val headers: List<HttpHeader>,
        val body: String,
        val asked: Long,
        val received: Long,
        val vary: Map<String, String?>?,
    ) {
        val directives = directives(headers)

        fun header(name: String): String? = headers.lastOrNull { it.name.equals(name, ignoreCase = true) }?.value

        fun response() = HttpResponse(status = status, body = body, headers = headers, url = url)

        fun storable(): Boolean = vary != null && "no-store" !in directives && (status in HEURISTIC || (status in 200..299 && explicit()))

        private fun explicit() = "max-age" in directives || header("Expires") != null

        /** How long it is fresh for, in milliseconds. */
        fun lifetime(): Long {
            directives["max-age"]?.toLongOrNull()?.let { return it * 1000 }
            val date = header("Date")?.let(::httpDate) ?: received
            header("Expires")?.let { return (httpDate(it) ?: return 0) - date }
            val modified = header("Last-Modified")?.let(::httpDate) ?: return 0
            return if (status in HEURISTIC) ((date - modified) / 10).coerceAtLeast(0) else 0
        }

        /** How old it is now, in milliseconds. */
        fun age(now: Long): Long {
            val date = header("Date")?.let(::httpDate) ?: received
            val apparent = (received - date).coerceAtLeast(0)
            val corrected = (header("Age")?.trim()?.toLongOrNull() ?: 0) * 1000 + (received - asked)
            return maxOf(apparent, corrected) + (now - received)
        }

        fun fresh(now: Long) = "no-cache" !in directives && lifetime() > age(now)

        fun validators(): List<HttpHeader> = listOfNotNull(
            header("ETag")?.let { HttpHeader("If-None-Match", it) },
            header("Last-Modified")?.let { HttpHeader("If-Modified-Since", it) },
        )

        fun revalidated(r: HttpResponse, asked: Long, received: Long): Entry {
            val replacing = r.headers.map { it.name.lowercase() }.filter { it != "content-length" }.toSet()
            val merged = headers.filter { it.name.lowercase() !in replacing } + r.headers.filter { it.name.lowercase() != "content-length" }
            return Entry(url, status, merged, body, asked, received, vary)
        }

        fun toJson(): String = buildJsonObject {
            put("url", url); put("status", status); put("body", body); put("asked", asked); put("received", received)
            put("headers", buildJsonArray { headers.forEach { add(buildJsonArray { add(JsonPrimitive(it.name)); add(JsonPrimitive(it.value)) }) } })
            vary?.let { v -> put("vary", JsonObject(v.mapValues { JsonPrimitive(it.value) })) }
        }.toString()

        companion object {
            fun fromJson(text: String): Entry? = runCatching {
                val o = Json.parseToJsonElement(text).jsonObject
                Entry(
                    url = o.getValue("url").jsonPrimitive.content,
                    status = o.getValue("status").jsonPrimitive.content.toInt(),
                    headers = o.getValue("headers").jsonArray.map { h -> h.jsonArray.let { HttpHeader(it[0].jsonPrimitive.content, it[1].jsonPrimitive.content) } },
                    body = o.getValue("body").jsonPrimitive.content,
                    asked = o.getValue("asked").jsonPrimitive.long,
                    received = o.getValue("received").jsonPrimitive.long,
                    vary = (o["vary"] as? JsonObject)?.mapValues { (_, v) -> (v as? JsonPrimitive)?.takeIf { it.isString }?.content },
                )
            }.getOrNull()
        }
    }

    private fun Entry.usableOnError(now: Long): Boolean {
        if ("must-revalidate" in directives) return false
        val allowed = maxOf(directives["stale-if-error"]?.toLongOrNull()?.times(1000) ?: 0, staleIfError.inWholeMilliseconds)
        return age(now) - lifetime() <= allowed
    }

    /** The request headers a response varies by, or null if it varies by everything and so can't be reused. */
    private fun varied(request: HttpRequest, headers: List<HttpHeader>): Map<String, String?>? {
        val names = headers.filter { it.name.equals("Vary", ignoreCase = true) }.flatMap { it.value.split(',') }.map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        if ("*" in names) return null
        return names.associateWith { n -> request.headers.lastOrNull { it.name.equals(n, ignoreCase = true) }?.value }
    }

    // --- The store, and the index of what is in it, for evicting.

    private suspend fun lookUp(request: HttpRequest): Entry? {
        val key = request.url
        val entry = store.read(file(key))?.let(Entry::fromJson)?.takeIf { it.url == key } ?: return null
        if (entry.vary != null && entry.vary.any { (n, v) -> request.headers.lastOrNull { it.name.equals(n, ignoreCase = true) }?.value != v }) return null
        lock.withLock { index()[key]?.let { it.at = now(); saveIndex() } }
        return entry
    }

    private suspend fun keep(entry: Entry) {
        val text = entry.toJson()
        val bytes = text.length.toLong()
        if (bytes > maxBytes) return forget(entry.url)
        lock.withLock {
            store.write(file(entry.url), text)
            val index = index()
            index[entry.url] = Used(bytes, now())
            var total = index.values.sumOf { it.bytes }
            for ((key, used) in index.entries.sortedBy { it.value.at }.toList()) {
                if (total <= maxBytes) break
                if (key == entry.url) continue
                store.write(file(key), null)
                index.remove(key)
                total -= used.bytes
            }
            saveIndex()
        }
    }

    private suspend fun forget(url: String) = lock.withLock {
        store.write(file(url), null)
        if (index().remove(url) != null) saveIndex()
    }

    private suspend fun index(): MutableMap<String, Used> = index ?: run {
        val read = store.read(INDEX)?.let { text ->
            runCatching {
                Json.parseToJsonElement(text).jsonObject.mapValues { (_, v) -> v.jsonArray.let { Used(it[0].jsonPrimitive.long, it[1].jsonPrimitive.long) } }
            }.getOrNull()
        }
        (read?.toMutableMap() ?: mutableMapOf()).also { index = it }
    }

    private suspend fun saveIndex() {
        val text = JsonObject(index().mapValues { (_, u) -> JsonArray(listOf(JsonPrimitive(u.bytes), JsonPrimitive(u.at))) }).toString()
        store.write(INDEX, text)
    }

    private companion object {
        const val INDEX = "index"
        val CONDITIONAL = setOf("if-none-match", "if-modified-since", "if-match", "if-unmodified-since", "if-range")
        /** Statuses a cache may keep without being told how long, RFC 9110's heuristically cacheable ones. */
        val HEURISTIC = setOf(200, 203, 204, 206, 300, 301, 308, 404, 405, 410, 414, 501)
        val ERRORS = setOf(500, 502, 503, 504)

        /** A key's name in the store: a hash, since URLs make poor file names; each entry keeps its URL to check. */
        fun file(key: String): String = "e" + hashName(key)
    }
}

private fun HttpRequest.directives() = directives(headers)
private fun HttpResponse.directives() = directives(headers)

/** Cache-Control's directives, by lower-case name, with their values unquoted, or "" for one without. */
internal fun directives(headers: List<HttpHeader>): Map<String, String> = headers
    .filter { it.name.equals("Cache-Control", ignoreCase = true) }
    .flatMap { it.value.split(',') }
    .mapNotNull { d ->
        val name = d.substringBefore('=').trim().lowercase().takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        name to (if ('=' in d) d.substringAfter('=').trim().trim('"') else "")
    }.toMap()

private val MONTHS = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")

/** An HTTP date, `Sun, 06 Nov 1994 08:49:37 GMT`, in milliseconds since the epoch, or null if it isn't one. */
internal fun httpDate(text: String): Long? {
    val parts = text.trim().substringAfter(',').trim().split(' ', '-').filter { it.isNotEmpty() }
    if (parts.size < 4) return null
    val day = parts[0].toIntOrNull() ?: return null
    val month = MONTHS.indexOf(parts[1].lowercase().take(3)).takeIf { it >= 0 }?.plus(1) ?: return null
    var year = parts[2].toIntOrNull() ?: return null
    if (year < 100) year += if (year < 70) 2000 else 1900
    val time = parts[3].split(':').mapNotNull { it.toIntOrNull() }.takeIf { it.size == 3 } ?: return null
    // Days from the civil date, as Howard Hinnant has it.
    val y = if (month <= 2) year - 1 else year
    val era = (if (y >= 0) y else y - 399) / 400
    val yoe = y - era * 400
    val doy = (153 * (month + (if (month > 2) -3 else 9)) + 2) / 5 + day - 1
    val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
    val days = era * 146097L + doe - 719468
    return ((days * 24 + time[0]) * 60 + time[1]) * 60_000L + time[2] * 1000L
}

/** A short, stable name for [key], fit for a file: its 64-bit FNV-1a hash in hex. */
internal fun hashName(key: String): String {
    var hash = 0xcbf29ce484222325uL
    for (c in key) { hash = hash xor c.code.toULong(); hash *= 0x100000001b3uL }
    return hash.toString(16)
}

/**
 * Video and audio that players have streamed, kept in the platform's caches so each plays from the network once and
 * from the device after, the least recently played going first past [maxBytes]: Media3's cache on Android; on iOS a
 * file fetched alongside the first play and played from then on. Streams such as HLS aren't kept on iOS.
 */
public object MediaCache {
    /** How much to keep. Set it before the first player is made. */
    public var maxBytes: Long = 200L * 1024 * 1024
}

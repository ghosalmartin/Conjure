package conjure

import kotlinx.coroutines.test.runTest
import spellbook.reactive.Http
import spellbook.reactive.HttpCache
import spellbook.reactive.HttpHeader
import spellbook.reactive.HttpRequest
import spellbook.reactive.HttpResponse
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.days

class HttpCacheTest {
    private var clock = 1_000_000_000_000L

    /** A server answering from [answer], counting what it is sent, failing when [down]. */
    private inner class Server(var answer: (HttpRequest) -> HttpResponse) : Http {
        val sent = mutableListOf<HttpRequest>()
        var down = false
        override suspend fun send(request: HttpRequest): HttpResponse {
            if (down) throw IllegalStateException("unreachable")
            sent += request
            return answer(request)
        }
    }

    private fun ok(body: String, vararg headers: Pair<String, String>) = HttpResponse(200, body, headers.map { HttpHeader(it.first, it.second) })
    private fun get(url: String = "https://x/a", cache: HttpCache = HttpCache.Default, vararg headers: Pair<String, String>) =
        HttpRequest("GET", url, headers.map { HttpHeader(it.first, it.second) }, cache = cache)
    private fun HttpRequest.header(name: String) = headers.lastOrNull { it.name.equals(name, ignoreCase = true) }?.value

    @Test
    fun `a fresh response is used again without asking the server, until max-age passes`() = runTest {
        val server = Server { ok("one", "Cache-Control" to "max-age=60") }
        val http = HttpResponseCache(now = { clock }).wrap(server)
        assertEquals("one", http.send(get()).body)
        clock += 59_000
        assertEquals("one", http.send(get()).body)
        assertEquals(1, server.sent.size)
        clock += 2_000
        server.answer = { ok("two", "Cache-Control" to "max-age=60") }
        assertEquals("two", http.send(get()).body)
        assertEquals(2, server.sent.size)
    }

    @Test
    fun `a stale response with an ETag is checked, and used again when the server says 304`() = runTest {
        val server = Server { r -> if (r.header("If-None-Match") == "\"v1\"") HttpResponse(304, "", listOf(HttpHeader("Cache-Control", "max-age=10"))) else ok("body", "ETag" to "\"v1\"", "Cache-Control" to "no-cache") }
        val http = HttpResponseCache(now = { clock }).wrap(server)
        http.send(get())
        val again = http.send(get())
        assertEquals(200, again.status)
        assertEquals("body", again.body)
        assertEquals("\"v1\"", server.sent[1].header("If-None-Match"))
        // The 304's headers replace the stored ones, so it is fresh now for ten seconds.
        http.send(get())
        assertEquals(2, server.sent.size)
    }

    @Test
    fun `no-store responses are not kept, nor requests with conditions of their own`() = runTest {
        val server = Server { ok("x", "Cache-Control" to "no-store, max-age=60") }
        val http = HttpResponseCache(now = { clock }).wrap(server)
        http.send(get()); http.send(get())
        assertEquals(2, server.sent.size)
        server.answer = { ok("y", "Cache-Control" to "max-age=60") }
        http.send(get(headers = arrayOf("If-None-Match" to "\"z\"")))
        http.send(get())
        assertEquals(4, server.sent.size)
    }

    @Test
    fun `each policy uses the cache as the Fetch standard has it`() = runTest {
        val server = Server { ok("v${it.url}", "Cache-Control" to "max-age=1") }
        val http = HttpResponseCache(now = { clock }).wrap(server)
        assertFailsWith<NotCachedException> { http.send(get(cache = HttpCache.OnlyIfCached)) }
        http.send(get())
        clock += 3_600_000
        http.send(get(cache = HttpCache.ForceCache))
        http.send(get(cache = HttpCache.OnlyIfCached))
        assertEquals(1, server.sent.size)
        http.send(get(cache = HttpCache.Reload))
        assertNull(server.sent.last().header("If-None-Match"))
        http.send(get(cache = HttpCache.NoStore))
        assertEquals(3, server.sent.size)
        // Fresh, but no_cache asks the server anyway.
        http.send(get(cache = HttpCache.NoCache))
        assertEquals(4, server.sent.size)
    }

    @Test
    fun `when the server can't be reached a stale response is used for as long as the app allows`() = runTest {
        val server = Server { ok("kept") }
        val http = HttpResponseCache(staleIfError = 1.days, now = { clock }).wrap(server)
        http.send(get())
        server.down = true
        clock += 3_600_000
        assertEquals("kept", http.send(get()).body)
        server.down = false
        server.answer = { HttpResponse(503, "busy", emptyList()) }
        assertEquals("kept", http.send(get()).body)
        server.down = true
        clock += 2.days.inWholeMilliseconds
        assertFailsWith<IllegalStateException> { http.send(get()) }
    }

    @Test
    fun `stale-if-error from the server allows it too, and must-revalidate never`() = runTest {
        val server = Server { ok("s", "Cache-Control" to "max-age=0, stale-if-error=600") }
        val http = HttpResponseCache(now = { clock }).wrap(server)
        http.send(get())
        server.down = true
        clock += 300_000
        assertEquals("s", http.send(get()).body)
        server.down = false
        server.answer = { ok("m", "Cache-Control" to "max-age=0, must-revalidate") }
        http.send(get("https://x/m"))
        server.down = true
        assertFailsWith<IllegalStateException> { HttpResponseCache(staleIfError = 1.days, now = { clock }).wrap(server).send(get("https://x/m")) }
    }

    @Test
    fun `a response that varies is only used for a request with the same headers`() = runTest {
        val server = Server { r -> ok("lang ${r.header("Accept-Language")}", "Cache-Control" to "max-age=60", "Vary" to "Accept-Language") }
        val http = HttpResponseCache(now = { clock }).wrap(server)
        http.send(get(headers = arrayOf("Accept-Language" to "en")))
        assertEquals("lang fr", http.send(get(headers = arrayOf("Accept-Language" to "fr"))).body)
        assertEquals("lang fr", http.send(get(headers = arrayOf("Accept-Language" to "fr"))).body)
        assertEquals(2, server.sent.size)
    }

    @Test
    fun `a change to a URL takes away what is stored for it`() = runTest {
        val server = Server { r -> if (r.method == "POST") HttpResponse(201, "", emptyList()) else ok("x", "Cache-Control" to "max-age=60") }
        val http = HttpResponseCache(now = { clock }).wrap(server)
        http.send(get())
        http.send(HttpRequest("POST", "https://x/a", body = "{}"))
        http.send(get())
        assertEquals(3, server.sent.size)
    }

    @Test
    fun `freshness comes from Expires, or a tenth of the time since Last-Modified`() = runTest {
        val date = "Sun, 06 Nov 1994 08:49:37 GMT"
        assertEquals(784111777000L, httpDate(date))
        clock = 784111777000L
        val server = Server { r ->
            if (r.url.endsWith("e")) ok("e", "Date" to date, "Expires" to "Sun, 06 Nov 1994 08:50:37 GMT")
            else ok("l", "Date" to date, "Last-Modified" to "Sun, 06 Nov 1994 08:39:37 GMT")
        }
        val http = HttpResponseCache(now = { clock }).wrap(server)
        http.send(get("https://x/e")); http.send(get("https://x/l"))
        clock += 59_000
        http.send(get("https://x/e")); http.send(get("https://x/l"))
        assertEquals(2, server.sent.size)
        clock += 2_000
        http.send(get("https://x/e")); http.send(get("https://x/l"))
        assertEquals(4, server.sent.size)
    }

    @Test
    fun `what is stored lasts beyond the cache, and the least recently used goes first when it is full`() = runTest {
        val store = MemoryHttpCacheStore()
        val server = Server { r -> ok("x".repeat(300) + r.url, "Cache-Control" to "max-age=60") }
        val first = HttpResponseCache(store, maxBytes = 1_200, now = { clock }).wrap(server)
        first.send(get("https://x/1")); clock++
        first.send(get("https://x/2")); clock++
        first.send(get("https://x/1")); clock++
        first.send(get("https://x/3"))
        assertEquals(3, server.sent.size)
        val second = HttpResponseCache(store, maxBytes = 1_200, now = { clock }).wrap(server)
        second.send(get("https://x/1")); second.send(get("https://x/3"))
        assertEquals(3, server.sent.size)
        second.send(get("https://x/2"))
        assertEquals(4, server.sent.size)
    }
}

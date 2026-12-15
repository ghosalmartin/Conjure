package conjure

import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.timeout
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.http.takeFrom
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import spellbook.reactive.Http
import spellbook.reactive.HttpHeader
import spellbook.reactive.HttpRequest
import spellbook.reactive.HttpResponse
import spellbook.reactive.SocketConnection
import spellbook.reactive.SocketRequest
import spellbook.reactive.Sockets

/**
 * Spellbook's `http` and `socket` keywords over Ktor, with the platform's own engine: OkHttp on Android, the JDK's
 * client on desktop and NSURLSession on iOS. Give both to [spellbook.reactive.Reactive]:
 * `Reactive(source, scope = scope, http = network.http, sockets = network.sockets)`.
 *
 * With a [cache], requests go through it, as their `cache` policy says: `Network(cache = HttpResponseCache(httpCacheStore()))`.
 */
public class Network(
    private val client: HttpClient = HttpClient { install(HttpTimeout); install(WebSockets) },
    cache: HttpResponseCache? = null,
) {

    public val http: Http = Http { request -> send(request) }.let { http -> cache?.wrap(http) ?: http }

    public val sockets: Sockets = Sockets { request -> connect(request) }

    private suspend fun send(request: HttpRequest): HttpResponse {
        val response = client.request {
            url.takeFrom(request.url)
            method = HttpMethod.parse(request.method.uppercase())
            for (h in request.headers) header(h.name, h.value)
            request.body?.let { setBody(it) }
            request.timeout?.let { timeout { requestTimeoutMillis = it.inWholeMilliseconds } }
        }
        return HttpResponse(
            status = response.status.value,
            body = response.bodyAsText(),
            headers = response.headers.entries().flatMap { (name, values) -> values.map { HttpHeader(name, it) } },
            url = response.call.request.url.toString(),
        )
    }

    private suspend fun connect(request: SocketRequest): SocketConnection {
        val session = client.webSocketSession {
            url.takeFrom(request.url)
            for (h in request.headers) header(h.name, h.value)
            if (request.protocols.isNotEmpty()) header("Sec-WebSocket-Protocol", request.protocols.joinToString(", "))
        }
        return object : SocketConnection {
            override val incoming: Flow<String> = session.incoming.consumeAsFlow().filterIsInstance<Frame.Text>().map { it.readText() }
            override suspend fun send(text: String) = session.send(Frame.Text(text))
            override fun close() {
                // The session is a scope of its own, which ends with the socket, so closing leaves nothing behind.
                session.launch { session.close() }
            }
        }
    }
}

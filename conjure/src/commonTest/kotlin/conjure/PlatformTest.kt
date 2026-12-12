package conjure

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import spellbook.Compute
import spellbook.Keyword
import spellbook.reactive.Computed
import spellbook.reactive.Reactive
import spellbook.reactive.Route
import spellbook.reactive.Source
import kotlinx.coroutines.flow.first
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

class PlatformTest {

    private class FakeStore(initial: Map<String, Any?>) : Source {
        val root = MutableStateFlow<Map<String, Any?>>(initial)
        var batches = 0

        override fun stream(route: Route): Flow<Any?> = root.map { at(route) }

        fun at(route: Route): Any? = route.fold<Any, Any?>(root.value) { value, key -> (value as? Map<*, *>)?.get(key) }

        @Suppress("UNCHECKED_CAST")
        fun set(route: Route, value: Any?) {
            fun into(map: Map<String, Any?>, rest: Route): Map<String, Any?> {
                val key = rest.first().toString()
                return if (rest.size == 1) map + (key to value) else map + (key to into((map[key] as? Map<String, Any?>).orEmpty(), rest.drop(1)))
            }
            root.value = into(root.value, route)
        }
    }

    private class FakeHost(val own: String? = null) : Host {
        val done = mutableListOf<String>()
        override fun ownsUrl(url: String) = own != null && url.startsWith("$own:")
        override fun openUrl(url: String) { done += "open $url" }
        override fun copy(text: String) { done += "copy $text" }
        override fun share(text: String?, url: String?, title: String?) { done += "share $text $url $title" }
    }

    private class FakeNotifications(var status: String = "undetermined") : Notifications {
        val scheduled = mutableListOf<LocalNotification>()
        val cancelled = mutableListOf<String>()
        override suspend fun permission() = status
        override suspend fun request(): String { if (status == "undetermined") status = "granted"; return status }
        override suspend fun schedule(notification: LocalNotification) { scheduled += notification }
        override suspend fun cancel(id: String) { cancelled += id }
    }

    private val everything = mapOf("on" to listOf(mapOf("on" to "*", "do" to mapOf("track" to mapOf(Compute.RETURNS to mapOf("item" to emptyList<Any>()))))))

    private fun spellbook(
        store: FakeStore,
        events: MutableList<Pair<String, Map<String, Any?>>>,
        scope: CoroutineScope,
        steps: Map<String, StepHandler> = emptyMap(),
        keywords: Map<String, Keyword> = Compute.standard,
    ) = Spellbook(
        Reactive(store, keywords = keywords, settle = 10.milliseconds, scope = scope),
        stored = { store.stream(it) },
        write = { route, value -> store.set(route, value) },
        analytics = { event, properties -> events += event to properties },
        steps = steps,
        writeAll = { updates -> store.batches++; for ((r, v) in updates) store.set(r, v) },
        scope = scope,
    )

    private fun item(vararg path: String) = mapOf(Compute.RETURNS to mapOf("item" to path.toList()))

    @Test
    fun `an app's own step is given its values computed and can replace a built-in`() = runTest {
        val store = FakeStore(mapOf("cart" to mapOf("total" to 12)))
        val paid = mutableListOf<Pair<Map<*, *>, Any?>>()
        val steps = mapOf(
            "pay" to StepHandler { step, element ->
                paid += (step["pay"] as Map<*, *>) to element
                set(listOf("session", "receipt"), "r1")
            },
            "copy" to StepHandler { step, _ -> set(listOf("copied"), step["copy"]) },
        )
        val book = spellbook(store, mutableListOf(), backgroundScope, steps)
        book.perform(mapOf("do" to listOf(
            mapOf("pay" to mapOf("amount" to mapOf(Compute.RETURNS to mapOf("from" to listOf("cart", "total")))), "if" to true),
            mapOf("copy" to item("code")),
        )), mapOf("code" to "X1"))
        assertEquals(listOf<Pair<Map<*, *>, Any?>>(mapOf("amount" to 12) to mapOf("code" to "X1")), paid)
        assertEquals("r1", store.at(listOf("session", "receipt")))
        assertEquals("X1", store.at(listOf("copied")))
    }

    @Test
    fun `an app's own keywords compute in content`() = runTest {
        val shout = Keyword { spec -> (spec as String).uppercase() }
        val store = FakeStore(emptyMap())
        val book = spellbook(store, mutableListOf(), backgroundScope, keywords = keywords("shout" to shout))
        val computed = book.reactive.stream(mapOf(Compute.RETURNS to mapOf("shout" to "hi"))).first { it !is Computed.Loading }
        assertEquals(Computed.Value("HI"), computed)
    }

    @Test
    fun `share copy and openUrl go to the host`() = runTest {
        val book = spellbook(FakeStore(emptyMap()), mutableListOf(), backgroundScope)
        val host = FakeHost()
        book.host = host
        book.perform(mapOf("do" to listOf(
            mapOf("share" to mapOf("text" to item("title"), "url" to "https://example.com", "title" to "Look")),
            mapOf("copy" to "code"),
            mapOf("openUrl" to "https://example.com/terms"),
        )), mapOf("title" to "Low Tide"))
        assertEquals(listOf("share Low Tide https://example.com Look", "copy code", "open https://example.com/terms"), host.done)
    }

    @Test
    fun `device values are written key by key in one change and events carry them`() = runTest {
        val store = FakeStore(mapOf("device" to mapOf("darkMode" to true), "events" to everything))
        val events = mutableListOf<Pair<String, Map<String, Any?>>>()
        val book = spellbook(store, events, backgroundScope)
        book.updateDevice(mapOf("width" to widthClass(700f), "online" to false))
        assertEquals(mapOf("darkMode" to true, "width" to "medium", "online" to false), store.at(listOf("device")), "another writer's keys stay")
        assertEquals(1, store.batches)
        book.emit("ping")
        delay(100)
        assertEquals("medium", events.single().second["width"])
        assertEquals(listOf("compact", "medium", "expanded"), listOf(widthClass(400f), widthClass(600f), widthClass(840f)))
    }

    @Test
    fun `app state is written and emitted once for each change`() = runTest {
        val store = FakeStore(mapOf("events" to everything))
        val events = mutableListOf<Pair<String, Map<String, Any?>>>()
        val book = spellbook(store, events, backgroundScope)
        book.appState(true)
        book.appState(true)
        book.appState(false)
        delay(100)
        assertEquals(listOf("app.foreground", "app.background"), events.map { it.first })
        assertEquals("background", store.at(listOf("app", "state")))
    }

    @Test
    fun `asking for notifications writes and emits the answer and registers for push`() = runTest {
        val store = FakeStore(mapOf("events" to everything))
        val events = mutableListOf<Pair<String, Map<String, Any?>>>()
        val book = spellbook(store, events, backgroundScope)
        val notifications = FakeNotifications()
        var registered = 0
        book.notifications = notifications
        book.push = PushProvider { registered++ }
        book.perform(mapOf("notifications" to "request"))
        assertEquals("granted", store.at(listOf("device", "notifications")))
        delay(100)
        assertEquals("granted", events.single { it.first == "notification.permission" }.second["status"])
        assertEquals(1, registered)
        notifications.status = "denied"
        book.perform(mapOf("notifications" to "request"))
        assertEquals("denied", store.at(listOf("device", "notifications")))
        assertEquals(1, registered, "no push without permission")
    }

    @Test
    fun `notify schedules a local notification and cancelNotification takes it back`() = runTest {
        val book = spellbook(FakeStore(emptyMap()), mutableListOf(), backgroundScope)
        val notifications = FakeNotifications("granted")
        book.notifications = notifications
        book.perform(mapOf("do" to listOf(
            mapOf("notify" to mapOf("id" to "n1", "title" to "Hello", "body" to item("name"), "link" to "detail/1", "in" to 60, "channel" to "news")),
            mapOf("cancelNotification" to "n1"),
        )), mapOf("name" to "Ada"))
        val n = notifications.scheduled.single()
        assertEquals(listOf("n1", "Hello", "Ada", "detail/1", "news"), listOf(n.id, n.title, n.body, n.link, n.channel))
        assertTrue(n.at != null)
        assertEquals(listOf("n1"), notifications.cancelled)
        assertEquals(1_000L + 5_000L, localNotification(mapOf("in" to 5), now = 1_000L).at)
        assertEquals(0L, localNotification(mapOf("at" to "1970-01-01T00:00:00Z"), now = 1_000L).at)
    }

    @Test
    fun `push tokens messages and taps become state events and links`() = runTest {
        val store = FakeStore(mapOf(
            "events" to everything,
            "session" to mapOf("tab" to "home"),
            "nav" to mapOf("links" to listOf(mapOf("path" to "detail/{id}", "screen" to "detail")), "foreground" to true),
            "notifications" to mapOf("foreground" to true),
        ))
        val events = mutableListOf<Pair<String, Map<String, Any?>>>()
        val book = spellbook(store, events, backgroundScope)
        val notifications = FakeNotifications("granted")
        book.notifications = notifications
        book.pushToken("abc", "apns")
        assertEquals("abc", store.at(listOf("device", "pushToken")))
        book.notificationReceived(mapOf("title" to "Hi", "link" to "detail/9"))
        assertEquals("Hi", notifications.scheduled.single().title, "content asked for messages in the foreground to be shown")
        book.notificationOpened(mapOf("title" to "Hi", "link" to "conjure://detail/9"))
        assertEquals("detail", store.at(listOf("session", "screen")))
        delay(100)
        assertEquals("notification", events.single { it.first == "link.opened" }.second["source"])
        assertEquals(listOf("notification.token", "notification.received", "notification.opened"), events.map { it.first }.filter { it.startsWith("notification.") })
    }

    @Test
    fun `openUrl opens only the schemes allowed and the app's own`() = runTest {
        val store = FakeStore(mapOf("events" to mapOf("on" to listOf(mapOf("on" to "error", "do" to mapOf("track" to item()))))))
        val events = mutableListOf<Pair<String, Map<String, Any?>>>()
        val book = spellbook(store, events, backgroundScope)
        val host = FakeHost(own = "shop")
        book.host = host
        val urls = listOf("mailto:a@example.com", "tel:+440000", "intent://scan#Intent;scheme=zxing;end", "file:///data/secret", "javascript:alert(1)", "shop://basket", "partner://x", "no scheme")
        for (url in urls) book.perform(mapOf("openUrl" to url))
        assertEquals(listOf("open mailto:a@example.com", "open tel:+440000", "open shop://basket"), host.done)
        delay(100)
        assertEquals(listOf("intent://scan#Intent;scheme=zxing;end", "file:///data/secret", "javascript:alert(1)", "partner://x", "no scheme"), events.map { it.second["url"] })
        book.urlSchemes = DefaultUrlSchemes + "partner"
        book.perform(mapOf("openUrl" to "partner://x"))
        assertEquals("open partner://x", host.done.last(), "an app can allow more")
    }

    @Test
    fun `the window's size is whole dp with its width class`() {
        assertEquals(mapOf("windowWidth" to 448, "windowHeight" to 997, "widthClass" to "compact"), windowValues(447.6f, 997.3f))
        assertEquals("expanded", windowValues(1280f, 800f)["widthClass"])
    }
}

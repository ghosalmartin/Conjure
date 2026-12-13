package conjure

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import spellbook.Compute
import spellbook.reactive.Reactive
import spellbook.reactive.Route
import spellbook.reactive.Source
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.milliseconds

class LinksTest {

    /** A store of one map, read and written at routes into it. */
    private class FakeStore(initial: Map<String, Any?>) : Source {
        val root = MutableStateFlow<Map<String, Any?>>(initial)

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

    private val links = listOf(
        mapOf("path" to "tab/{name}", "tab" to true),
        mapOf("path" to "detail/{id}", "screen" to "detail", "tab" to "home", "stack" to listOf("category/{category}")),
        mapOf("path" to "category/{category}", "screen" to "category"),
        mapOf("path" to "share", "screen" to "share", "present" to "sheet"),
        mapOf("path" to "account", "screen" to "account", "guard" to mapOf(
            "if" to mapOf(Compute.RETURNS to mapOf("from" to listOf("session", "user")), Compute.DEFAULT to false),
            "else" to "signin?next=account",
        )),
        mapOf("path" to "signin", "screen" to "signin"),
    )

    private fun store(extra: Map<String, Any?> = emptyMap()) = FakeStore(mapOf(
        "session" to mapOf("tab" to "home"),
        "nav" to mapOf("links" to links),
        "ux" to mapOf("common" to listOf("home", "search", "account").associateWith { mapOf("type" to "text", "text" to it) }),
        // Every event, for the tests to see.
        "events" to mapOf("on" to listOf(mapOf("on" to "link.*", "do" to mapOf("track" to mapOf(Compute.RETURNS to mapOf("item" to emptyList<Any>())))))),
    ) + extra)

    private fun spellbook(store: FakeStore, events: MutableList<Pair<String, Map<String, Any?>>>, scope: CoroutineScope) = Spellbook(
        Reactive(store, settle = 10.milliseconds, scope = scope),
        stored = { store.stream(it) },
        write = { route, value -> store.set(route, value) },
        analytics = { event, properties -> events += event to properties },
        scope = scope,
    )

    private fun FakeStore.stack() = (at(listOf("session", "stack")) as List<*>).map { (it as Map<*, *>)["link"] }
    private fun FakeStore.session(key: String) = at(listOf("session", key))

    @Test
    fun `links strip schemes and hosts to a path and query`() {
        assertEquals("detail/42?from=mail", normalLink("conjure://detail/42?from=mail"))
        assertEquals("detail/42", normalLink("https://example.com/detail/42/"))
        assertEquals("detail/42", normalLink("/detail/42"))
        assertEquals("web?url=https://a.com/b", normalLink("web?url=https://a.com/b"), "a URL in the query is no scheme")
        assertEquals("web/x?url=https://a.com/b", normalLink("conjure://web/x?url=https://a.com/b"))
        assertEquals(listOf("a b", "c") to mapOf("q" to "x&y"), parseLink("a%20b/c?q=x%26y"))
        assertEquals(mapOf("id" to "42"), match("detail/{id}", listOf("detail", "42")))
        assertNull(match("detail/{id}", listOf("detail")))
        assertNull(match("detail/{id}", listOf("details", "42")))
        assertEquals("category/top%20picks", fill("category/{name}", mapOf("name" to "top picks")))
        assertNull(fill("category/{name}", emptyMap<String, Any?>()))
    }

    @Test
    fun `open resolves a pattern with its captures and query as arguments and says so`() = runTest {
        val store = store()
        val events = mutableListOf<Pair<String, Map<String, Any?>>>()
        val book = spellbook(store, events, backgroundScope)
        book.perform(mapOf("open" to "category/news?sort=new"))
        assertEquals(listOf("category/news?sort=new"), store.stack())
        assertEquals(mapOf("category" to "news", "sort" to "new"), store.session("with"))
        assertEquals("category", store.session("screen"))
        assertEquals("category/news?sort=new", store.session("link"))
        delay(100)
        val opened = events.single { it.first == "link.opened" }.second
        assertEquals("category/{category}", opened["pattern"])
        assertEquals(mapOf("sort" to "new", "category" to "news"), opened["params"])
        assertEquals("internal", opened["source"])
    }

    @Test
    fun `the app around Conjure has first say on links and gets those Conjure cannot resolve and going back past its screens`() = runTest {
        val store = store()
        val events = mutableListOf<Pair<String, Map<String, Any?>>>()
        val book = spellbook(store, events, backgroundScope)
        val opened = mutableListOf<Pair<String, Map<String, Any?>>>()
        val unmatched = mutableListOf<String>()
        var backs = 0
        book.hostNavigation = object : HostNavigation {
            override fun open(link: String, options: Map<String, Any?>) = link.startsWith("native/").also { if (it) opened += link to options }
            override fun unmatched(link: String) = true.also { unmatched += link }
            override fun back() = true.also { backs++ }
        }
        book.perform(mapOf("open" to "native/settings", "with" to mapOf("from" to "home")))
        assertEquals(listOf("native/settings" to mapOf<String, Any?>("with" to mapOf("from" to "home"))), opened)
        assertNull(store.session("stack"), "Conjure's own stack is left alone")
        delay(100)
        assertEquals(true, events.single { it.first == "link.opened" }.second["host"])
        book.perform(mapOf("open" to "nowhere/at/all"))
        assertEquals(listOf("nowhere/at/all"), unmatched)
        book.perform(mapOf("open" to "category/news"))
        assertEquals(listOf("category/news"), store.stack(), "what the app lets go, Conjure opens as ever")
        book.perform(mapOf("back" to true))
        assertEquals(0, backs, "Conjure goes back from its own screens")
        book.perform(mapOf("back" to true))
        assertEquals(1, backs, "and past them, the app does")
    }

    @Test
    fun `each tab keeps its own stack and reopening the current tab pops to its screen`() = runTest {
        val store = store()
        val book = spellbook(store, mutableListOf(), backgroundScope)
        book.perform(mapOf("do" to listOf(mapOf("open" to "category/a"), mapOf("open" to "category/b"))))
        book.perform(mapOf("open" to "tab/search"))
        assertEquals("search", store.session("tab"))
        assertEquals(emptyList<Any?>(), store.stack())
        assertEquals("search", store.session("screen"))
        book.perform(mapOf("open" to "category/c"))
        book.perform(mapOf("tab" to "home"))
        assertEquals(listOf("category/a", "category/b"), store.stack(), "home's stack is as it was left")
        book.perform(mapOf("open" to "tab/search"))
        assertEquals(listOf("category/c"), store.stack())
        book.perform(mapOf("open" to "tab/search"))
        assertEquals(emptyList<Any?>(), store.stack(), "the tab showing pops to its screen")
    }

    @Test
    fun `replace root and popTo work on links and patterns`() = runTest {
        val store = store()
        val book = spellbook(store, mutableListOf(), backgroundScope)
        book.perform(mapOf("do" to listOf(mapOf("open" to "category/a"), mapOf("open" to "category/b"), mapOf("open" to "category/c", "replace" to true))))
        assertEquals(listOf("category/a", "category/c"), store.stack())
        book.perform(mapOf("do" to listOf(mapOf("open" to "signin"), mapOf("popTo" to "category/{category}"))))
        assertEquals(listOf("category/a", "category/c"), store.stack())
        book.perform(mapOf("popTo" to "category/a"))
        assertEquals(listOf("category/a"), store.stack())
        book.perform(mapOf("open" to "signin", "root" to true))
        assertEquals(listOf("signin"), store.stack())
    }

    @Test
    fun `a sheet goes over the stack and dismiss takes it away`() = runTest {
        val store = store()
        val book = spellbook(store, mutableListOf(), backgroundScope)
        book.perform(mapOf("do" to listOf(mapOf("open" to "category/a"), mapOf("open" to "share"), mapOf("open" to "signin", "present" to "dialog"))))
        assertEquals("category", store.session("screen"), "the screen under the sheet and dialog still shows")
        assertEquals("signin", store.session("link"))
        book.perform(mapOf("dismiss" to true))
        assertEquals(listOf("category/a"), store.stack())
        book.perform(mapOf("dismiss" to true))
        assertEquals(emptyList<Any?>(), store.stack(), "with nothing presented, dismiss goes back")
    }

    @Test
    fun `a guard sends the link elsewhere until its condition holds`() = runTest {
        val store = store()
        val book = spellbook(store, mutableListOf(), backgroundScope)
        book.perform(mapOf("open" to "account"))
        assertEquals(listOf("signin?next=account"), store.stack())
        assertEquals(mapOf("next" to "account"), store.session("with"))
        store.set(listOf("session", "user"), true)
        book.perform(mapOf("open" to "account"))
        assertEquals(listOf("signin?next=account", "account"), store.stack())
    }

    @Test
    fun `a link from outside builds the stack under it in its own tab`() = runTest {
        val store = store()
        val book = spellbook(store, mutableListOf(), backgroundScope)
        book.perform(mapOf("open" to "tab/search"))
        book.open("conjure://detail/42?category=news", LinkSource.EXTERNAL)
        assertEquals("home", store.session("tab"))
        assertEquals(listOf("category/news", "detail/42?category=news"), store.stack())
        book.perform(mapOf("back" to true))
        assertEquals("category", store.session("screen"), "back from a deep link goes to its parent")
        // From inside the app, the same link is only pushed.
        book.perform(mapOf("open" to "detail/7?category=news"))
        assertEquals(listOf("category/news", "detail/7?category=news"), store.stack())
    }

    @Test
    fun `an unmatched link is said and shows the not found screen`() = runTest {
        val store = store(mapOf("nav" to mapOf("links" to links, "notFound" to "missing")))
        val events = mutableListOf<Pair<String, Map<String, Any?>>>()
        val book = spellbook(store, events, backgroundScope)
        book.open("nowhere/at/all", LinkSource.NOTIFICATION)
        delay(100)
        val unmatched = events.single { it.first == "link.unmatched" }.second
        assertEquals("nowhere/at/all", unmatched["link"])
        assertEquals("notification", unmatched["source"])
        assertEquals("missing", store.session("screen"))
        assertEquals(mapOf("link" to "nowhere/at/all"), store.session("with"))
    }

    @Test
    fun `a screen with no pattern is its own link when it has a template`() = runTest {
        val store = store(mapOf("ux" to mapOf("common" to mapOf("about" to mapOf("type" to "text")))))
        val book = spellbook(store, mutableListOf(), backgroundScope)
        book.perform(mapOf("open" to "about?from=menu"))
        assertEquals(listOf("about?from=menu"), store.stack())
        assertEquals(mapOf("from" to "menu"), store.session("with"))
        book.perform(mapOf("open" to "nothing"))
        assertEquals(listOf("about?from=menu"), store.stack(), "no template, no screen")
    }

    @Test
    fun `push makes its link from the screen's pattern`() = runTest {
        val store = store()
        val book = spellbook(store, mutableListOf(), backgroundScope)
        book.perform(mapOf("push" to "category", "with" to mapOf("category" to "news", "page" to 2.0, "data" to mapOf("x" to 1))))
        val entry = (store.at(listOf("session", "stack")) as List<*>).single() as Map<*, *>
        assertEquals("category/news?page=2", entry["link"])
        assertEquals("category/{category}", entry["pattern"])
        assertEquals(mapOf("category" to "news", "page" to 2.0, "data" to mapOf("x" to 1)), entry["with"], "arguments that aren't text stay as they are")
    }

    @Test
    fun `restoring resolves kept links again and drops those that no longer resolve`() = runTest {
        val kept = mapOf(
            "tab" to "home",
            "stacks" to mapOf("home" to listOf(
                mapOf("link" to "category/news", "screen" to "old name"),
                mapOf("link" to "gone/1", "screen" to "gone"),
                mapOf("link" to "share", "screen" to "share", "present" to "dialog"),
            )),
        )
        val store = store(mapOf("session" to kept))
        val book = spellbook(store, mutableListOf(), backgroundScope)
        book.restoreNavigation()
        val stack = store.at(listOf("session", "stack")) as List<*>
        assertEquals(listOf("category/news", "share"), store.stack())
        assertEquals("category", (stack[0] as Map<*, *>)["screen"], "the screen comes from content as it is now")
        assertEquals("dialog", (stack[1] as Map<*, *>)["present"], "how it was presented is kept")
        assertEquals("category", store.session("screen"))
    }

    @Test
    fun `restoring takes a stack kept from before there were stacks as the tab's`() = runTest {
        val store = store(mapOf("session" to mapOf("tab" to "home", "stack" to listOf(mapOf("screen" to "category", "with" to mapOf("category" to "x"))))))
        val book = spellbook(store, mutableListOf(), backgroundScope)
        store.set(listOf("ux", "common", "category"), mapOf("type" to "text"))
        book.restoreNavigation()
        assertEquals(listOf(null), store.stack(), "kept, without a link, as its screen has a template")
        assertEquals(listOf("home"), (store.session("stacks") as Map<*, *>).keys.toList())
    }

    @Test
    fun `links delivered before navigation is ready wait for it`() = runTest {
        val store = FakeStore(mapOf("nav" to mapOf("links" to links)))
        val events = mutableListOf<Pair<String, Map<String, Any?>>>()
        val book = spellbook(store, events, backgroundScope)
        val inbox = LinkInbox()
        inbox.deliver("conjure://category/early")
        backgroundScope.launch { inbox.drainInto(book) }
        delay(50)
        assertNull(store.at(listOf("session", "stack")), "nothing opens before there is a tab")
        store.set(listOf("session", "tab"), "home")
        delay(50)
        assertEquals(listOf("category/early"), store.stack())
        inbox.deliver("category/later", LinkSource.NOTIFICATION)
        delay(50)
        assertEquals(listOf("category/early", "category/later"), store.stack())
    }

    @Test
    fun `a screen a pattern names is reached only through the pattern, from inside or out`() = runTest {
        val vault = mapOf("path" to "vault/{id}", "screen" to "vault", "guard" to mapOf(
            "if" to mapOf(Compute.RETURNS to mapOf("from" to listOf("session", "user")), Compute.DEFAULT to false),
            "else" to "signin",
        ))
        val store = store(mapOf(
            "ux" to mapOf("common" to mapOf("vault" to mapOf("type" to "text"), "about" to mapOf("type" to "text"))),
            "nav" to mapOf("links" to links + vault, "notFound" to "missing"),
        ))
        val events = mutableListOf<Pair<String, Map<String, Any?>>>()
        val book = spellbook(store, events, backgroundScope)
        book.open("conjure://vault?id=1", LinkSource.EXTERNAL)
        book.open("vault?id=1", LinkSource.NOTIFICATION)
        book.perform(mapOf("open" to "vault?id=1"))
        assertEquals(List(3) { "missing" }, store.stack(), "the guarded vault is never opened round its guard")
        book.open("vault/1", LinkSource.EXTERNAL)
        assertEquals("signin", store.session("screen"), "but through its pattern, and so its guard")
        book.open("about?from=mail", LinkSource.EXTERNAL)
        assertEquals("about", store.session("screen"), "a screen no pattern names is still its own link")
        delay(100)
        assertEquals(3, events.count { it.first == "link.unmatched" })
    }

    @Test
    fun `navigations at once each take effect`() = runTest {
        val store = store()
        val book = spellbook(store, mutableListOf(), backgroundScope)
        (1..10).map { i -> launch { if (i % 2 == 0) book.open("category/$i", LinkSource.EXTERNAL) else book.perform(mapOf("push" to "category", "with" to mapOf("category" to "$i"))) } }
            .forEach { it.join() }
        assertEquals(10, store.stack().size, "none undone by another reading the stack before it was written")
    }

    @Test
    fun `restoring a tab content no longer has goes to the tab it starts with`() = runTest {
        val store = store(mapOf("session" to mapOf("tab" to "gone", "stacks" to mapOf(
            "gone" to listOf(mapOf("link" to "category/a")),
            "home" to listOf(mapOf("link" to "category/b")),
        ))))
        val book = spellbook(store, mutableListOf(), backgroundScope)
        book.restoreNavigation(fallback = "home")
        assertEquals("home", store.session("tab"))
        assertEquals(listOf("category/b"), store.stack())
        assertEquals(setOf("home"), (store.session("stacks") as Map<*, *>).keys)
    }

    @Test
    fun `one Spellbook at a time drains an inbox`() = runTest {
        val first = store()
        val second = store()
        val inbox = LinkInbox()
        val draining = backgroundScope.launch { inbox.drainInto(spellbook(first, mutableListOf(), backgroundScope)) }
        delay(50)
        backgroundScope.launch { inbox.drainInto(spellbook(second, mutableListOf(), backgroundScope)) }
        delay(50)
        repeat(4) { inbox.deliver("category/$it") }
        delay(100)
        assertEquals(4, first.stack().size, "all to the first")
        assertNull(second.session("stack"))
        draining.cancel()
        inbox.deliver("category/later")
        delay(100)
        assertEquals(listOf("category/later"), second.stack(), "and once it stops, the next")
    }

    @Test
    fun `what follows a guard hears when what it reads changes`() = runTest {
        val store = store()
        val book = spellbook(store, mutableListOf(), backgroundScope)
        val consulted = mutableListOf<Consulted>()
        assertEquals("signin", book.resolve("account", consulted = consulted)?.entry?.get("screen"))
        assertEquals(1, consulted.size)
        val changed = backgroundScope.launch { changeOf(book, consulted) }
        delay(100)
        assertEquals(false, changed.isCompleted)
        store.set(listOf("session", "user"), true)
        delay(100)
        assertEquals(true, changed.isCompleted)
        assertEquals("account", book.resolve("account")?.entry?.get("screen"))
    }

    @Test
    fun `a tab link opens only a screen there is, and never one a guard keeps`() = runTest {
        val store = store()
        val book = spellbook(store, mutableListOf(), backgroundScope)
        book.perform(mapOf("open" to "tab/account"))
        assertEquals("home", store.session("tab"), "account is reached only through its pattern and guard")
        book.perform(mapOf("open" to "tab/nonsense"))
        assertEquals("home", store.session("tab"), "a tab with nothing to draw")
        book.perform(mapOf("open" to "tab/search"))
        assertEquals("search", store.session("tab"))
    }
}

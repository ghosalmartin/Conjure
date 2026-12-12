package conjure

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import spellbook.reactive.Computed
import spellbook.reactive.Route

/*
 * Links are how Conjure navigates: every screen is addressed by one, and the same `open` takes a tap's link, a link from
 * outside the app, from a notification or from the last run.
 *
 * A link is a path with an optional query: `detail/42?from=rail`. Links from outside strip to the same form: a custom
 * scheme's `conjure://detail/42` to `detail/42`, and an https link, `https://example.com/detail/42`, to its path.
 *
 * Content maps links to screens at `nav.links`, a list of patterns, the first match winning:
 *
 * ```json
 * {"path": "detail/{id}", "screen": "detail", "present": "sheet", "transition": "slideUp",
 *  "tab": "home", "stack": ["category/{category}"],
 *  "guard": {"if": {"{returns}": {"from": ["session", "user"]}}, "else": "signin?next=detail/{id}"}}
 * ```
 *
 * - `path`: segments, `{name}` capturing one; the captures and the query are the screen's arguments, its `with`.
 * - `screen`: the screen drawn, a component of that name.
 * - `present` and `transition`: as for any entry; see [Navigator].
 * - `tab`: true makes the link a tab, the tab named by `screen` or else the first capture, as
 *   `{"path": "tab/{name}", "tab": true}`; a tab's name puts the screen in that tab, switching to it.
 * - `stack`: links of the entries under the screen, `{name}` filled from its arguments, put under it when it is opened
 *   from outside the app or with `root`, so going back from a deep-linked detail goes somewhere sensible.
 * - `guard`: `if`, computed with the arguments and the `link` as `item`; unless it is true, the link `else`, computed
 *   the same way, is opened instead, so a screen can require signing in.
 *
 * A link no pattern matches is still `tab/<name>`, a tab, or `<screen>?query`, the screen of that name if there is a
 * template for it. Otherwise it is unmatched: `link.unmatched` is emitted, and the screen `nav.notFound` names, if
 * any, is pushed, with the `link` as an argument.
 *
 * Steps:
 *
 * | Step | Does |
 * |---|---|
 * | `{"open": "detail/42", "with": {…}}` | Pushes what the link resolves to; `with` adds arguments that aren't text. |
 * | `{"open": link, "replace": true}` | Swaps the top entry for it. |
 * | `{"open": link, "root": true}` | Clears the tab's stack first, and puts the pattern's `stack` under it. |
 * | `{"open": link, "present": "sheet", "transition": …}` | Presents it, as the pattern would. |
 * | `{"open": link, "source": "external"}` | Opens it as if it came from outside, building the pattern's `stack`. |
 * | `{"open": "tab/home"}` | Switches tab, keeping each tab's stack; the current tab's pops to its screen. |
 * | `{"back": true}` | Removes the top entry. |
 * | `{"dismiss": true}` | Removes the sheets and dialogs on top, or the top entry if there are none. |
 * | `{"popTo": "detail/{id}"}` | Goes back to the last entry of that link, pattern or screen. |
 * | `{"root": true}` | Clears the tab's stack. |
 *
 * `push`, `replace`, `tab` and the other steps that name a screen still work: each makes a link of its screen and
 * arguments, from the pattern for that screen if there is one.
 *
 * Every open emits `link.opened` with `link`, `pattern`, `params` and `source`: "internal" for content's own,
 * "external" for links from outside, "notification", or "restored". Every step emits `navigate`, as before.
 */

internal val STACKS: Route = listOf("session", "stacks")
internal val LINK: Route = listOf("session", "link")

/** Where a link came from, for `link.opened` to say. */
public object LinkSource {
    public const val INTERNAL: String = "internal"
    public const val EXTERNAL: String = "external"
    public const val NOTIFICATION: String = "notification"
    public const val RESTORED: String = "restored"
    /** Drawn by the app around Conjure, with [ConjureScreen]. */
    public const val HOST: String = "host"
}

/** [link] as a path and query: the scheme and, for http and https, the host taken off. */
public fun normalLink(link: String): String {
    val trimmed = link.trim()
    val scheme = trimmed.substringBefore("://", "")
    val rest = if (scheme.isEmpty()) trimmed else trimmed.substringAfter("://")
    val path = if (scheme == "http" || scheme == "https") rest.substringAfter('/', "") else rest
    return path.trimStart('/').let { p -> if ('?' in p) p.substringBefore('?').trimEnd('/') + "?" + p.substringAfter('?') else p.trimEnd('/') }
}

/** A link's path segments and its query, decoded. */
internal fun parseLink(link: String): Pair<List<String>, Map<String, String>> {
    val normal = normalLink(link)
    val path = normal.substringBefore('?')
    val query = normal.substringAfter('?', "").split('&').filter { it.isNotEmpty() }
        .associate { decode(it.substringBefore('=')) to decode(it.substringAfter('=', "")) }
    return (if (path.isEmpty()) emptyList() else path.split('/').map(::decode)) to query
}

/** The arguments [pattern], as "detail/{id}", captures from [parts], or null if it doesn't match them. */
internal fun match(pattern: String, parts: List<String>): Map<String, String>? {
    val segments = pattern.trim('/').substringBefore('?').let { if (it.isEmpty()) emptyList() else it.split('/') }
    if (segments.size != parts.size) return null
    val captured = LinkedHashMap<String, String>()
    for ((i, s) in segments.withIndex()) {
        if (s.startsWith("{") && s.endsWith("}")) captured[s.removeSurrounding("{", "}")] = parts[i]
        else if (s != parts[i]) return null
    }
    return captured
}

/** [pattern] with each `{name}` filled from [values], or null if one is missing. */
internal fun fill(pattern: String, values: Map<*, *>): String? {
    var missing = false
    val filled = Regex("\\{([^}/]+)\\}").replace(pattern) { m ->
        val v = values[m.groupValues[1]]
        if (v == null) { missing = true; "" } else encode(scalar(v))
    }
    return if (missing) null else filled
}

/** What a link resolves to: the [entry] to push, or a tab when [tab] is set and [isTab]. */
internal class Resolved(
    val entry: Map<String, Any?>,
    val pattern: String?,
    val params: Map<String, Any?>,
    val tab: String?,
    val isTab: Boolean,
    val under: List<String>,
)

/** Resolves [link] against `nav.links`, guards and all, with [extra] arguments added; null if nothing matches. */
internal suspend fun Spellbook.resolve(link: String, extra: Map<*, *> = emptyMap<String, Any?>(), depth: Int = 0): Resolved? {
    if (depth > MAX_REDIRECTS) return null
    val normal = normalLink(link)
    val (parts, query) = parseLink(normal)
    for (spec in patterns()) {
        val path = spec["path"]?.toString() ?: continue
        val captured = match(path, parts) ?: continue
        val params: Map<String, Any?> = query + captured + extra.mapKeys { it.key.toString() }
        val guard = spec["guard"] as? Map<*, *>
        if (guard != null) {
            val item = params + ("link" to normal)
            if (evaluate(guard["if"], item) != true) {
                val elsewhere = evaluate(guard["else"], item)?.toString() ?: return null
                return resolve(fill(elsewhere, params) ?: elsewhere, emptyMap<String, Any?>(), depth + 1)
            }
        }
        val isTab = spec["tab"] == true
        val screen = spec["screen"]?.toString() ?: (if (isTab) captured.values.firstOrNull() else null) ?: parts.lastOrNull() ?: continue
        val entry = entry(normal, path, screen, params, spec["present"], spec["transition"])
        val under = (spec["stack"] as? List<*>).orEmpty().mapNotNull { it?.toString()?.let { u -> fill(u, params) } }
        return Resolved(entry, path, params, if (isTab) screen else spec["tab"] as? String, isTab, under)
    }
    if (parts.size == 2 && parts[0] == "tab") return Resolved(entry(normal, null, parts[1], query, null, null), null, query, parts[1], true, emptyList())
    if (parts.size == 1 && hasTemplate(parts[0])) {
        val params = query + extra.mapKeys { it.key.toString() }
        return Resolved(entry(normal, null, parts[0], params, null, null), null, params, null, false, emptyList())
    }
    return null
}

private fun entry(link: String, pattern: String?, screen: String, with: Map<String, Any?>, present: Any?, transition: Any?): Map<String, Any?> = buildMap {
    put("link", link)
    pattern?.let { put("pattern", it) }
    put("screen", screen)
    if (with.isNotEmpty()) put("with", with)
    present?.let { put("present", it) }
    transition?.let { put("transition", it) }
}

/**
 * Opens [link]: resolves it and puts what it resolves to on the stack, as the step `{"open": link}` does, with the
 * step's `replace`, `root`, `present`, `transition` and `with` in [options]. [source] says where it came from.
 */
public suspend fun Spellbook.open(link: String, source: String = LinkSource.INTERNAL, options: Map<*, *> = emptyMap<String, Any?>()) {
    val before = read(SCREEN)
    // The app around Conjure, if there is one, has first say; see HostNavigation.
    val host = hostNavigation
    if (host != null && host.open(normalLink(link), options.mapKeys { it.key.toString() } - "open")) {
        emit("link.opened", mapOf("link" to normalLink(link), "source" to source, "host" to true))
        return
    }
    val resolved = resolve(link, options["with"] as? Map<*, *> ?: emptyMap<String, Any?>())
    if (resolved == null) {
        emit("link.unmatched", mapOf("link" to normalLink(link), "source" to source))
        if (host?.unmatched(normalLink(link)) == true) return
        val notFound = read(listOf("nav", "notFound"))?.toString() ?: return
        val state = state()
        state.stacks[state.tab] = state.stack() + mapOf("link" to notFound, "screen" to notFound, "with" to mapOf("link" to normalLink(link)))
        commit(state)
        return
    }
    val state = state()
    if (resolved.isTab) {
        val tab = resolved.tab!!
        if (tab == state.tab) state.stacks[tab] = emptyList() else state.tab = tab
    } else {
        resolved.tab?.let { state.tab = it }
        var stack = state.stack()
        val root = options["root"] == true
        if (root) stack = emptyList()
        if (resolved.under.isNotEmpty() && (root || source != LinkSource.INTERNAL)) {
            stack = buildList {
                for (u in resolved.under) {
                    val r = resolve(u) ?: continue
                    if (r.isTab) r.tab?.let { state.tab = it } else add(r.entry)
                }
            }
        }
        if (options["replace"] == true) stack = stack.dropLast(1)
        var entry = resolved.entry
        options["present"]?.let { entry = entry + ("present" to it) }
        options["transition"]?.let { entry = entry + ("transition" to it) }
        state.stacks[state.tab] = stack + entry
    }
    commit(state)
    emit("link.opened", mapOf("link" to resolved.entry["link"], "pattern" to resolved.pattern, "params" to resolved.params, "source" to source))
    emit("navigate", mapOf("step" to "open", "screen" to read(SCREEN), "from" to before))
}

/** Performs one navigation step, if [step] is one; false if it isn't. */
internal suspend fun Spellbook.navigate(step: Map<*, *>): Boolean {
    if ("open" in step) {
        open(step["open"]?.toString() ?: return false, step["source"]?.toString() ?: LinkSource.INTERNAL, step)
        return true
    }
    val kind = NAVIGATION_STEPS.firstOrNull { it in step } ?: return false
    val before = read(SCREEN)
    val state = state()
    val stack = state.stack()
    // With nothing of Conjure's own to go back from, going back is the app's.
    if ((kind == "back" || kind == "dismiss") && stack.isEmpty() && hostNavigation?.back() == true) {
        emit("navigate", mapOf("step" to kind, "screen" to before, "from" to before, "host" to true))
        return true
    }
    when (kind) {
        "push", "replace" -> {
            val screen = step[kind]?.toString() ?: return false
            val with = (step["with"] as? Map<*, *>).orEmpty().mapKeys { it.key.toString() }
            val (link, pattern) = linkFor(screen, with)
            val entry = entry(link, pattern, screen, with, step["present"], step["transition"])
            state.stacks[state.tab] = (if (kind == "replace") stack.dropLast(1) else stack) + entry
        }
        "back" -> state.stacks[state.tab] = stack.dropLast(1)
        "dismiss" -> {
            val overlays = stack.takeLastWhile { presented(it) }.size
            state.stacks[state.tab] = stack.dropLast(if (overlays > 0) overlays else 1)
        }
        "popTo" -> {
            val target = step["popTo"]?.toString()
            val at = stack.indexOfLast { it["link"] == target || it["pattern"] == target || it["screen"] == target }
            if (at >= 0) state.stacks[state.tab] = stack.take(at + 1)
        }
        "root" -> state.stacks[state.tab] = emptyList()
        "tab" -> {
            // Switching tab used to clear the stack; the tab's own stack is kept now, as `open "tab/…"` keeps it.
            val tab = step["tab"]?.toString() ?: return false
            if (tab == state.tab) state.stacks[tab] = emptyList() else state.tab = tab
        }
    }
    commit(state)
    emit("navigate", mapOf("step" to kind, "screen" to read(SCREEN), "from" to before))
    return true
}

internal val NAVIGATION_STEPS = listOf("open", "push", "replace", "back", "dismiss", "popTo", "root", "tab")

/**
 * Resolves the links kept in `session.stacks` again, as at start after `session` is restored, so content that has
 * changed since still works: entries whose links no longer resolve are dropped. A `session.stack` kept from before
 * there were stacks becomes the current tab's.
 */
public suspend fun Spellbook.restoreNavigation() {
    val state = state()
    if (state.stacks.isEmpty()) {
        val old = typed(read(STACK))
        if (old.isNotEmpty()) state.stacks[state.tab] = old
    }
    for ((tab, entries) in state.stacks.toMap()) {
        state.stacks[tab] = entries.mapNotNull { kept ->
            val link = kept["link"]?.toString()
            if (link == null) return@mapNotNull kept.takeIf { hasTemplate(kept["screen"]?.toString() ?: return@mapNotNull null) }
            val r = resolve(link, (kept["with"] as? Map<*, *>).orEmpty()) ?: return@mapNotNull null
            if (r.isTab) return@mapNotNull null
            r.entry + kept.filterKeys { it == "present" || it == "transition" }.mapKeys { it.key.toString() }
        }
    }
    commit(state)
}

/** The tab and every tab's stack, to change and [commit]. */
internal class NavState(var tab: String, val stacks: MutableMap<String, List<Map<String, Any?>>>) {
    fun stack(): List<Map<String, Any?>> = stacks[tab].orEmpty()
}

private suspend fun Spellbook.state(): NavState {
    val tab = read(TAB)?.toString() ?: ""
    val stacks = LinkedHashMap<String, List<Map<String, Any?>>>()
    (read(STACKS) as? Map<*, *>)?.forEach { (k, v) -> stacks[k.toString()] = typed(v) }
    if (tab !in stacks) {
        // Before there were stacks, `session.stack` was the only one.
        val old = typed(read(STACK))
        if (old.isNotEmpty() && stacks.isEmpty()) stacks[tab] = old
    }
    return NavState(tab, stacks)
}

/** Writes [state], with the current tab's stack, screen, arguments and link, as one change. */
private suspend fun Spellbook.commit(state: NavState) {
    val stack = state.stack()
    setAll(listOf(
        TAB to state.tab,
        STACKS to state.stacks.toMap(),
        STACK to stack,
        SCREEN to (stack.lastOrNull { !presented(it) }?.get("screen") ?: state.tab),
        WITH to stack.lastOrNull()?.get("with"),
        LINK to (stack.lastOrNull()?.get("link") ?: "tab/${state.tab}"),
    ))
}

private fun presented(entry: Map<*, *>) = entry["present"] != null && entry["present"] != "screen"

@Suppress("UNCHECKED_CAST")
private fun typed(value: Any?): List<Map<String, Any?>> =
    (value as? List<*>).orEmpty().filterIsInstance<Map<*, *>>().map { it as Map<String, Any?> }

private suspend fun Spellbook.patterns(): List<Map<*, *>> =
    (read(listOf("nav", "links")) as? List<*>).orEmpty().filterIsInstance<Map<*, *>>()

/** The link for [screen] with [with]: from its pattern, if one fills from them, with the rest as a query. */
private suspend fun Spellbook.linkFor(screen: String, with: Map<String, Any?>): Pair<String, String?> {
    for (spec in patterns()) {
        if (spec["screen"] != screen || spec["tab"] == true || spec["guard"] != null) continue
        val path = spec["path"]?.toString() ?: continue
        val filled = fill(path.substringBefore('?'), with) ?: continue
        val used = Regex("\\{([^}/]+)\\}").findAll(path).map { it.groupValues[1] }.toSet()
        return withQuery(filled.trim('/'), with - used) to path
    }
    return withQuery(screen, with) to null
}

private fun withQuery(path: String, values: Map<String, Any?>): String {
    val query = values.filterValues { it is String || it is Number || it is Boolean }.entries
        .joinToString("&") { (k, v) -> encode(k) + "=" + encode(scalar(v)) }
    return if (query.isEmpty()) path else "$path?$query"
}

private suspend fun Spellbook.hasTemplate(screen: String): Boolean =
    stored(listOf("ux", "common", screen)).first() != null || platform?.let { stored(listOf("ux", it, screen)).first() } != null

/** What [expression] computes to with [item], or null if it fails. */
private suspend fun Spellbook.evaluate(expression: Any?, item: Any?): Any? =
    (reactive.stream(expression, item).first { it !is Computed.Loading } as? Computed.Value)?.value

private fun scalar(value: Any?): String = when (value) {
    is Double -> if (value % 1.0 == 0.0) value.toLong().toString() else value.toString()
    else -> value.toString()
}

private const val UNRESERVED = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~"

private fun encode(text: String): String = buildString {
    for (byte in text.encodeToByteArray()) {
        val c = byte.toInt().toChar()
        if (byte >= 0 && c in UNRESERVED) append(c) else append('%').append(((byte.toInt() and 0xFF) + 0x100).toString(16).substring(1).uppercase())
    }
}

private fun decode(text: String): String {
    if ('%' !in text && '+' !in text) return text
    val bytes = ArrayList<Byte>()
    var i = 0
    while (i < text.length) {
        val c = text[i]
        if (c == '%' && i + 2 < text.length) {
            text.substring(i + 1, i + 3).toIntOrNull(16)?.let { bytes += it.toByte(); i += 3; continue }
        }
        if (c == '+') bytes += ' '.code.toByte() else bytes.addAll(c.toString().encodeToByteArray().toList())
        i++
    }
    return bytes.toByteArray().decodeToString()
}

private const val MAX_REDIRECTS = 4

/**
 * Links waiting to be opened, from outside the app: a system deep link, a tapped notification, a launch argument. They
 * are kept until [SpellbookProvider] is drawn and navigation is ready, then each is opened in turn, so a link that
 * started the app, cold, goes where it says once there is somewhere to go.
 */
public class LinkInbox {
    private val waiting = Channel<Pair<String, String>>(Channel.UNLIMITED)

    /** Queues [link] to be opened, saying it came from [source]. Safe to call from any thread, before anything is ready. */
    public fun deliver(link: String, source: String = LinkSource.EXTERNAL) {
        waiting.trySend(link to source)
    }

    /** Opens every link delivered, now and from now on, once `session.tab` says navigation is ready; until cancelled. */
    public suspend fun drainInto(spellbook: Spellbook) {
        spellbook.stored(TAB).first { it != null }
        for ((link, source) in waiting) spellbook.open(link, source)
    }
}

/** The links the platform hands the app: Android's intents, iOS's URLs and user activities, desktop's arguments. */
public val SystemLinks: LinkInbox = LinkInbox()

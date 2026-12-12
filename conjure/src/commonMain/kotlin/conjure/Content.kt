package conjure

import kotlinx.coroutines.flow.first
import spellbook.Compute
import spellbook.Keyword
import spellbook.Shape
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

/*
 * Content delivery: where content comes from, and the checks it passes before the app uses it.
 *
 * A delivery is a map of dotted routes to values, `{"ux.common.card": {...}, "themes.common": {...}}`, as the files of
 * the bundle are. Sources are layered: the bundle first, then, over it, what a server delivers, so anything a server
 * doesn't deliver stays as the bundle has it, and a delivery that fails leaves the last good content in place.
 *
 * A delivery may say which content it is and which app it needs, at `content`: `{"version": "2.3.0", "minimumApp":
 * "1.4.0"}` (semantic versions). Before it is applied, [ContentLoader] checks that:
 * - the app is at least `content.minimumApp`;
 * - every expression names a keyword the [spellbook.reactive.Reactive] knows, with a spec of the shape its signature
 *   gives, as Spellbook's schema says;
 * - every component type the `ux.*` templates name is a primitive or a template, delivered or already in the store.
 *
 * If any check fails, nothing of the delivery is applied and `content.rejected` is emitted, with the `source`,
 * `version` and `reasons`; then the source's last good delivery, if it kept one, is applied instead, so a bad delivery
 * from a server leaves the content that passed before rather than going back to the bundle. Otherwise it is applied as one change, so nothing is drawn from half of it, and
 * `content.applied` is emitted, with the `source`, `version` and `routes`. Either way `app.content` says what is in
 * use: {version, source, at, rejected}.
 */

/** Content to apply, from [source]: dotted routes and their values. */
public class Delivery(public val values: Map<String, Any?>, public val source: String)

/** Somewhere content comes from. */
public interface ContentSource {
    /** The content, or null if there is none to apply now. */
    public suspend fun load(): Delivery?

    /** Told when [delivery] has passed every check and been applied, to keep it as the last good. */
    public suspend fun applied(delivery: Delivery) {}

    /** What to apply instead when [rejected], what [load] gave, fails a check: the last good, or null for nothing. */
    public suspend fun lastGood(rejected: Delivery): Delivery? = null
}

/**
 * Content bundled with the app: [files], each a dotted route and its JSON text, as the gallery's content directory is.
 * A file that isn't JSON fails the whole bundle.
 */
public class BundledContent(private val files: Map<String, String>) : ContentSource {
    override suspend fun load(): Delivery = Delivery(files.mapValues { (_, text) -> parseJson(text) }, "bundled")
}

/** What [HttpContent]'s fetch is asked for: the [url], and the [etag] of the content kept, if any. */
public class ContentRequest(public val url: String, public val etag: String?)

/** What a fetch answers: its [status], 304 for not modified, the [body] and the new [etag]. */
public class ContentResponse(public val status: Int, public val body: String?, public val etag: String?)

/**
 * Content from a server, fetched with [fetch], so the app brings its own HTTP client: a JSON object of routes and
 * values at [url]. What passed last time is kept in [cache], with its ETag, and is what [load] gives when the server
 * says it hasn't changed, or can't be reached, or answers with something that isn't JSON.
 */
public class HttpContent(
    private val url: String,
    private val cache: Storage,
    private val fetch: suspend (ContentRequest) -> ContentResponse,
) : ContentSource {
    private var fetched: Pair<String?, Delivery>? = null
    private var last: Delivery? = null

    override suspend fun load(): Delivery? {
        val kept = runCatching { cache.read()?.let { parseJson(it) as? Map<*, *> } }.getOrNull()
        val keptValues = (kept?.get("values") as? Map<*, *>)?.mapKeys { it.key.toString() }
        val keptEtag = kept?.get("etag") as? String
        val last = keptValues?.let { Delivery(it, "cache") }
        this.last = last
        val response = runCatching { fetch(ContentRequest(url, keptEtag.takeIf { last != null })) }.getOrNull() ?: return last
        if (response.status == 304) return last
        if (response.status !in 200..299) return last
        val values = runCatching { parseJson(response.body.orEmpty()) as? Map<*, *> }.getOrNull() ?: return last
        return Delivery(values.mapKeys { it.key.toString() }, "remote").also { fetched = response.etag to it }
    }

    override suspend fun applied(delivery: Delivery) {
        val (etag, latest) = fetched ?: return
        if (latest !== delivery) return
        runCatching { cache.write(mapOf("etag" to etag, "values" to delivery.values).pretty()) }
    }

    /** What passed last time, when the server's new content doesn't. */
    override suspend fun lastGood(rejected: Delivery): Delivery? = last?.takeIf { it !== rejected }
}

/**
 * Loads content from [sources], in order, each over the last, checking each delivery first; see the top of this file.
 * [appVersion] is the app's, for `content.minimumApp`; [platforms] are those whose templates to count as defined.
 */
public class ContentLoader(
    private val spellbook: Spellbook,
    private val appVersion: String,
    private val sources: List<ContentSource>,
    private val validate: Boolean = true,
) {
    /**
     * Loads every source in turn; says, for each, whether its delivery was applied, or, if that was rejected, the last
     * good delivery the source kept.
     */
    public suspend fun load(): List<Boolean> = sources.map { source ->
        val delivery = runCatching { source.load() }.getOrNull() ?: return@map false
        if (apply(delivery)) return@map true.also { source.applied(delivery) }
        val last = runCatching { source.lastGood(delivery) }.getOrNull() ?: return@map false
        apply(last)
    }

    /** Checks [delivery] and applies it if it passes, as one change; false, with `content.rejected`, if not. */
    @OptIn(ExperimentalTime::class)
    public suspend fun apply(delivery: Delivery): Boolean {
        val version = contentValue(delivery.values, "version")?.toString()
        val reasons = check(delivery)
        val now = Clock.System.now().toString()
        if (reasons.isNotEmpty()) {
            spellbook.set(listOf("app", "content", "rejected"), mapOf("source" to delivery.source, "version" to version, "reasons" to reasons, "at" to now))
            spellbook.emit("content.rejected", mapOf("source" to delivery.source, "version" to version, "reasons" to reasons))
            return false
        }
        spellbook.setAll(delivery.values.map { (path, value) -> route(path) to value })
        spellbook.setAll(listOf(
            listOf("app", "content", "version") to version,
            listOf("app", "content", "source") to delivery.source,
            listOf("app", "content", "at") to now,
        ))
        spellbook.emit("content.applied", mapOf("source" to delivery.source, "version" to version, "routes" to delivery.values.keys.sorted()))
        return true
    }

    /** Why [delivery] mustn't be applied; empty if it may. */
    public suspend fun check(delivery: Delivery): List<String> {
        val reasons = ArrayList<String>()
        contentValue(delivery.values, "minimumApp")?.toString()?.let { minimum ->
            if (compareVersions(appVersion, minimum) < 0) reasons += "Needs app $minimum or later; this is $appVersion"
        }
        if (!validate || reasons.isNotEmpty()) return reasons
        val existing = (spellbook.stored(listOf("ux")).first() as? Map<*, *>).orEmpty()
            .values.filterIsInstance<Map<*, *>>().flatMap { it.keys.map(Any?::toString) }
        val delivered = delivery.values.keys.mapNotNull { key -> route(key).takeIf { it.size == 3 && it[0] == "ux" }?.get(2)?.toString() } +
            delivery.values.flatMap { (key, value) -> if (key == "ux") (value as? Map<*, *>).orEmpty().values.filterIsInstance<Map<*, *>>().flatMap { it.keys.map(Any?::toString) } else if (route(key).size == 2 && route(key)[0] == "ux") (value as? Map<*, *>).orEmpty().keys.map(Any?::toString) else emptyList() }
        val types = (builtInPrimitiveTypes + spellbook.primitives.keys + existing + delivered).toSet()
        reasons += ContentValidator(spellbook.reactive.vocabulary, types).check(delivery.values)
        return reasons
    }
}

/** The value at `content.<key>` in [values], given as `content` or as `content.<key>`. */
private fun contentValue(values: Map<String, Any?>, key: String): Any? =
    values["content.$key"] ?: (values["content"] as? Map<*, *>)?.get(key)

/** The types the framework draws itself. */
internal val builtInPrimitiveTypes: Set<String> get() = primitives.keys

/**
 * Compares semantic versions, "1.4.0" and "1.10.2": negative if [a] is older than [b], zero if the same, positive if
 * newer. Missing parts count as 0, and anything after a `-` or `+` is ignored.
 */
public fun compareVersions(a: String, b: String): Int {
    fun parts(v: String) = v.trim().removePrefix("v").substringBefore('-').substringBefore('+').split('.').map { it.toIntOrNull() ?: 0 }
    val x = parts(a)
    val y = parts(b)
    for (i in 0 until maxOf(x.size, y.size)) {
        val c = (x.getOrElse(i) { 0 }).compareTo(y.getOrElse(i) { 0 })
        if (c != 0) return c
    }
    return 0
}

/**
 * Checks content before it is applied: every expression against [vocabulary], the keywords and their signatures, and
 * every component type the `ux.*` templates name against [types], the primitives and templates there are.
 */
public class ContentValidator(private val vocabulary: Map<String, Keyword>, private val types: Set<String>) {

    /** What is wrong with [values], dotted routes and their values, each reason saying where. */
    public fun check(values: Map<String, Any?>): List<String> {
        val problems = ArrayList<String>()
        for ((path, value) in values) {
            val templates = path == "ux" || path.startsWith("ux.")
            walk(value, path, templates, problems)
        }
        return problems
    }

    private fun walk(value: Any?, path: String, components: Boolean, problems: MutableList<String>) {
        when (value) {
            is List<*> -> value.forEachIndexed { i, v -> walk(v, "$path[$i]", components, problems) }
            is Map<*, *> -> {
                if (Compute.RETURNS in value) return expression(value, path, components, problems)
                if (components) {
                    (value["type"] as? String)?.let { if (it !in types) problems += "$path: no component \"$it\", neither a primitive nor a template" }
                    (value["each"] as? String)?.let { if (it !in types) problems += "$path.each: no component \"$it\", neither a primitive nor a template" }
                }
                for ((k, v) in value) walk(v, "$path.$k", components && holdsComponents(k), problems)
            }
        }
    }

    private fun expression(value: Map<*, *>, path: String, components: Boolean, problems: MutableList<String>) {
        val extra = value.keys.filter { it != Compute.RETURNS && it != Compute.DEFAULT }
        if (extra.isNotEmpty()) problems += "$path: an expression has only {returns} and default, not $extra"
        value[Compute.DEFAULT]?.let { walk(it, "$path.default", components, problems) }
        val returns = value[Compute.RETURNS] as? Map<*, *>
        if (returns == null || returns.size != 1) return run { problems += "$path: {returns} names exactly one keyword" }
        val (name, spec) = returns.entries.first()
        val keyword = vocabulary[name.toString()] ?: return run { problems += "$path: unknown keyword \"$name\"" }
        val signature = keyword.signature
        val at = "$path.{returns}.$name"
        if (signature == null) return walk(spec, at, components, problems)
        if (signature.computed && spec is Map<*, *> && Compute.RETURNS in spec) return expression(spec, at, components, problems)
        shape(signature.shape, spec, at, components, problems)
    }

    private fun shape(shape: Shape, value: Any?, path: String, components: Boolean, problems: MutableList<String>, computed: Boolean = true) {
        if (computed && value is Map<*, *> && Compute.RETURNS in value) return expression(value, path, components, problems)
        fun wrong(what: String) { problems += "$path: expected $what, not ${short(value)}" }
        when (shape) {
            Shape.Anything -> walk(value, path, components, problems)
            Shape.Bool -> if (value !is Boolean) wrong("true or false")
            is Shape.Integer -> {
                val n = value as? Number
                if (n == null || n.toDouble() % 1.0 != 0.0) wrong("a whole number")
                else if ((shape.minimum != null && n.toLong() < shape.minimum!!) || (shape.maximum != null && n.toLong() > shape.maximum!!)) wrong("a number from ${shape.minimum ?: "any"} to ${shape.maximum ?: "any"}")
            }
            Shape.Number -> if (value !is Number) wrong("a number")
            Shape.Text -> if (value !is String) wrong("text")
            Shape.Date -> if (value !is String && value !is Number) wrong("a date")
            is Shape.Choice -> if (value !in shape.values) wrong("one of ${shape.values}")
            is Shape.ListOf -> {
                if (value !is List<*>) return wrong("a list")
                if (value.size < shape.minItems) wrong("at least ${shape.minItems} items")
                value.forEachIndexed { i, v -> shape(shape.element, v, "$path[$i]", components, problems, shape.computed) }
            }
            is Shape.MapOf -> {
                if (value !is Map<*, *>) return wrong("a map")
                // An `object`'s fields are a component's values when it makes one, so the same keys hold none.
                for ((k, v) in value) shape(shape.element, v, "$path.$k", components && holdsComponents(k), problems, shape.computed)
            }
            is Shape.Fields -> {
                if (value !is Map<*, *>) return wrong("a map")
                val known = shape.fields.associateBy { it.name }
                for (field in shape.fields) if (field.required && field.name !in value) problems += "$path: missing \"${field.name}\""
                for ((k, v) in value) {
                    val field = known[k.toString()] ?: run { problems += "$path: no field \"$k\"; it takes ${known.keys.sorted()}"; null } ?: continue
                    shape(field.shape, v, "$path.$k", components, problems, field.computed)
                }
            }
            is Shape.OneOf -> {
                // The first option it fits, with no problems; otherwise the problems of the closest.
                val attempts = shape.options.map { option -> ArrayList<String>().also { shape(option, value, path, components, it, computed) } }
                if (attempts.none { it.isEmpty() }) problems += attempts.minBy { it.size }
            }
        }
    }

    private fun short(value: Any?): String = value?.pretty()?.replace(Regex("\\s+"), " ")?.let { if (it.length > 60) it.take(57) + "..." else it } ?: "null"

    /** Whether a component's value at [key] may hold components: not its actions, `onTap` and the like, nor [NOT_COMPONENTS]. */
    private fun holdsComponents(key: Any?): Boolean {
        val k = key.toString()
        return k !in NOT_COMPONENTS && !(k.length > 2 && k.startsWith("on") && k[2].isUpperCase())
    }

    private companion object {
        /** Values of components that hold no components, though their maps may have a `type`: shapes, transitions... */
        // Values that are maps with a `type` of their own, a kind of swap or gradient, say, rather than a component.
        val NOT_COMPONENTS = setOf(
            "shape", "transition", "gradient", "fill", "stroke", "draw", "border", "shadow", "analytics", "with", "style",
            "swap", "enter", "exit", "loop", "timeline", "animate", "onScroll", "draggable", "a11y", "options",
        )
    }
}

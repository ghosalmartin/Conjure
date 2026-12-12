package conjure

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.withLock

/*
 * Steps that change a list in the store, for baskets, favourites, history and the like, without content having to
 * compute the whole list again:
 *
 * | Step | Does |
 * |---|---|
 * | `{"add": "basket", "value": {…}}` | Puts `value` at the end of the list, or at the start with `"at": "start"`. |
 * | `{"add": "basket", "value": {"id": 7, …}, "key": "id"}` | Replaces the element with the same `id`, or adds it if there is none. |
 * | `{"add": "basket", "value": {"id": 7, …}, "key": "id", "count": "quantity", "by": 1}` | Counts: adds `by`, 1 if absent, to the `quantity` of the element with that `id`, or adds `value` with `quantity` of `by`. When `by` takes it to 0 or below the element goes. |
 * | `{"remove": "basket", "key": "id", "value": 7}` | Removes the elements whose `id` is 7. |
 * | `{"remove": "basket", "at": 0}` | Removes the element at that position. |
 * | `{"add": …, "limit": 20}` | Keeps at most that many, dropping from the other end: the last 20 things seen. |
 *
 * The route is dotted text or a list, as `set`'s is, and what isn't a list there counts as an empty one. Each change is
 * made whole, one at a time, so two taps at once each count.
 */

private fun routeOf(target: Any?): List<Any>? = if (target is String) route(target) else (target as? List<*>)?.map { it as Any }

internal suspend fun Spellbook.addStep(step: Map<*, *>) = lists.withLock {
    val route = routeOf(step["add"]) ?: return@withLock
    val value = step["value"]
    val key = step["key"]?.toString()
    val list = (stored(route).first() as? List<*>).orEmpty().toMutableList()
    val at = if (key != null && value is Map<*, *>) list.indexOfFirst { (it as? Map<*, *>)?.get(key) == value[key] && value[key] != null } else -1
    val count = step["count"]?.toString()
    if (count != null && value is Map<*, *>) {
        val by = (step["by"] as? Number)?.toDouble() ?: 1.0
        val before = if (at >= 0) ((list[at] as? Map<*, *>)?.get(count) as? Number)?.toDouble() ?: 0.0 else 0.0
        val now = before + by
        val element = (if (at >= 0) list[at] as Map<*, *> else value) + (count to whole(now))
        when {
            now <= 0 -> if (at >= 0) list.removeAt(at)
            at >= 0 -> list[at] = element
            else -> insert(list, element, step)
        }
    } else if (at >= 0) list[at] = value else insert(list, value, step)
    (step["limit"] as? Number)?.toInt()?.let { limit ->
        while (list.size > limit.coerceAtLeast(0)) if (step["at"] == "start") list.removeAt(list.lastIndex) else list.removeAt(0)
    }
    set(route, list)
}

internal suspend fun Spellbook.removeStep(step: Map<*, *>) = lists.withLock {
    val route = routeOf(step["remove"]) ?: return@withLock
    val list = (stored(route).first() as? List<*>).orEmpty().toMutableList()
    val key = step["key"]?.toString()
    val at = (step["at"] as? Number)?.toInt()
    when {
        at != null -> if (at in list.indices) list.removeAt(at) else return@withLock
        key != null -> if (!list.removeAll { (it as? Map<*, *>)?.get(key) == step["value"] }) return@withLock
        else -> if (!list.remove(step["value"])) return@withLock
    }
    set(route, list)
}

private fun insert(list: MutableList<Any?>, value: Any?, step: Map<*, *>) = if (step["at"] == "start") list.add(0, value) else list.add(value)

/** A whole number as a Long, so a count of 2 stays 2 rather than 2.0. */
private fun whole(n: Double): Number = if (n % 1.0 == 0.0) n.toLong() else n

package conjure

import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import androidx.compose.runtime.DisposableEffect
import androidx.compose.foundation.gestures.FlingBehavior
import androidx.compose.foundation.gestures.ScrollableDefaults
import androidx.compose.foundation.gestures.snapping.SnapPosition
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridItemScope
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlin.time.TimeSource

/*
 * Lists that move. The `list` primitive also takes:
 *
 * - `animateItems`: true for elements to move to their new places, fade in and fade out as the list changes, when
 *   every element has its own `id`.
 * - `scrollState`: a route, where it writes {index, offset, atTop, atEnd, direction} as it scrolls: the first element
 *   showing, how far it has scrolled past it in dp, whether it is at either end, and "forward" or "backward". It writes
 *   at most every `scrollThrottle` milliseconds (100), but at once when atTop, atEnd or direction change, so content
 *   can collapse a header as soon as the list leaves the top. A list of `pages` writes `settled` too, below.
 * - `snap`: true to settle with an element at the start after a fling, for carousels.
 * - `pages`: true, or a length, to draw the list as a pager: one element at a time, each a page, moving a page with
 *   each swipe and settling with it at the start. A length makes every page that long, along the list, the next
 *   showing after it; true makes them fill the list. Its `scrollState` says, as `index`, the page nearest the start,
 *   which changes halfway through a swipe, and as `settled` the page it last came to rest on, as when only the video
 *   on the page landed on should play. `animateItems`, `dismissible`, `sticky`, `onRefresh` and the item sizes don't
 *   apply to pages.
 * - `startAt`: the index of the element to show first, when the list is first drawn, as a pager opened at the page
 *   tapped.
 * - `id`: a list with one can be scrolled by actions: `{"scroll": "<id>", "to": 3}` brings the element at that index
 *   to the start, moving there unless `animated` is false; `"to": "end"` goes to the last.
 * - `sticky`: true on an element, in a column or row, keeps it at the top while those after it scroll under it.
 * - `onEndReached`: an action performed when the last element is within `endThreshold` elements (3) of showing, again
 *   whenever more are added, with {count, context} as `item`, for paging.
 * - `onRefresh` and `refreshing`: pulling down performs `onRefresh`, with the list's `context` as `item`, and shows
 *   progress for as long as `refreshing` is true.
 * - `dismissible`: {onDismiss, background, direction: "start", "end" or "both"}: elements swipe away, showing the
 *   `background` component behind them, and `onDismiss` is performed with the element as `item`, and `direction`
 *   in it. An element can have its own `dismissible`, or false.
 *
 * Elements, and anything in a scrolling column or row, can take `parallax` and `onScroll`: see Motion.
 */

/** Where an element of a lazy list is drawn: its outermost primitive takes [extra], its item animation. */
internal data class InLazy(private val extra: Modifier) : Slot {
    override fun Modifier.place(node: Map<*, *>): Modifier = then(extra)
}

/** What a list's state says, read as it is, for whichever kind of list it is. */
internal class Scrolling(
    val scrollTo: suspend (index: Int, animated: Boolean) -> Unit,
    val index: () -> Int,
    val offset: () -> Int,
    val back: () -> Boolean,
    val forward: () -> Boolean,
    val last: () -> Int,
    val total: () -> Int,
    val average: () -> Float,
    /** The page last settled on, for a pager; null for a list. */
    val settled: (() -> Int)? = null,
)

internal fun LazyListState.scrolling() = Scrolling(
    { i, animated -> if (animated) animateScrollToItem(i) else scrollToItem(i) },
    { firstVisibleItemIndex }, { firstVisibleItemScrollOffset }, { canScrollBackward }, { canScrollForward },
    { layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }, { layoutInfo.totalItemsCount },
    { layoutInfo.visibleItemsInfo.let { v -> if (v.isEmpty()) 0f else v.sumOf { it.size }.toFloat() / v.size + layoutInfo.mainAxisItemSpacing } },
)

internal fun PagerState.scrolling() = Scrolling(
    { i, animated -> if (animated) animateScrollToPage(i) else scrollToPage(i) },
    { currentPage }, { (currentPageOffsetFraction * (layoutInfo.pageSize + layoutInfo.pageSpacing)).toInt() }, { canScrollBackward }, { canScrollForward },
    { layoutInfo.visiblePagesInfo.lastOrNull()?.index ?: -1 }, { pageCount },
    { (layoutInfo.pageSize + layoutInfo.pageSpacing).toFloat() },
    { settledPage },
)

internal fun LazyGridState.scrolling() = Scrolling(
    { i, animated -> if (animated) animateScrollToItem(i) else scrollToItem(i) },
    { firstVisibleItemIndex }, { firstVisibleItemScrollOffset }, { canScrollBackward }, { canScrollForward },
    { layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }, { layoutInfo.totalItemsCount },
    { layoutInfo.visibleItemsInfo.let { v -> if (v.isEmpty()) 0f else v.sumOf { it.size.height }.toFloat() / v.size + layoutInfo.mainAxisItemSpacing } },
)

/** How far [s] has scrolled from the top, in px: exact over the first element, estimated beyond it. */
internal fun Scrolling.px(): Float = index().let { i -> if (i == 0) offset().toFloat() else i * average() + offset() }

/** A list's place, as `scrollState` writes it. */
internal data class ScrollReport(val index: Int, val offset: Int, val atTop: Boolean, val atEnd: Boolean, val direction: String, val settled: Int? = null) {
    fun values(density: Float): Map<String, Any?> =
        mapOf("index" to index, "offset" to (offset / density).toDouble(), "atTop" to atTop, "atEnd" to atEnd, "direction" to direction) +
            (if (settled != null) mapOf("settled" to settled) else emptyMap())

    /** Whether this says something [previous] didn't that content should know at once: a page settled on included. */
    fun urgent(previous: ScrollReport?): Boolean =
        previous == null || atTop != previous.atTop || atEnd != previous.atEnd || direction != previous.direction || settled != previous.settled
}

/** Where the list is now, scrolled from where it was, [previous]; a pager says too the page it [settled] on. */
internal fun report(previous: ScrollReport?, index: Int, offset: Int, back: Boolean, forward: Boolean, settled: Int? = null): ScrollReport {
    val direction = when {
        previous == null -> "none"
        index > previous.index || (index == previous.index && offset > previous.offset) -> "forward"
        index < previous.index || (index == previous.index && offset < previous.offset) -> "backward"
        else -> previous.direction
    }
    return ScrollReport(index, offset, !back, !forward, direction, settled)
}

/** Whether the last of [total] elements, [last] being the last showing, is within [threshold] of showing. */
internal fun nearEnd(last: Int, total: Int, threshold: Int): Boolean = total > 0 && last >= total - 1 - threshold

/** Writes [s] at the list's `scrollState` and performs its `onEndReached`, as [node] asks. */
@Composable
internal fun ListEffects(node: Map<*, *>, s: Scrolling) {
    val spellbook = LocalSpellbook.current
    val density = LocalDensity.current.density
    val id = node["id"]?.toString()
    if (id != null) DisposableEffect(spellbook, id, s) {
        spellbook.scrollers += id to s
        onDispose { if (spellbook.scrollers[id] === s) spellbook.scrollers -= id }
    }
    val path = node["scrollState"]?.toString()
    if (path != null) {
        val throttle = (node["scrollThrottle"] as? Number)?.toLong() ?: 100L
        LaunchedEffect(path, throttle) {
            var last: ScrollReport? = null
            var written: ScrollReport? = null
            var at = TimeSource.Monotonic.markNow()
            var trailing: Job? = null
            suspend fun write(r: ScrollReport) {
                written = r
                at = TimeSource.Monotonic.markNow()
                spellbook.set(route(path), r.values(density))
            }
            snapshotFlow { listOf(s.index(), s.offset(), s.back(), s.forward(), s.settled?.invoke()) }.distinctUntilChanged().collect { (i, o, b, f, settled) ->
                val r = report(last, i as Int, o as Int, b as Boolean, f as Boolean, settled as Int?)
                last = r
                trailing?.cancel()
                if (r.urgent(written) || at.elapsedNow().inWholeMilliseconds >= throttle) write(r)
                else trailing = launch {
                    delay(throttle - at.elapsedNow().inWholeMilliseconds)
                    write(r)
                }
            }
        }
    }
    val end = node["onEndReached"]
    if (end != null) {
        val perform = rememberPerform()
        val action by rememberUpdatedState(end)
        val context = node["context"]
        val threshold = (node["endThreshold"] as? Number)?.toInt() ?: 3
        LaunchedEffect(threshold) {
            snapshotFlow { nearEnd(s.last(), s.total(), threshold) to s.total() }.distinctUntilChanged().collect { (near, total) ->
                if (near) perform(action, mapOf("count" to total, "context" to context))
            }
        }
    }
}

/** How a list flings: snapping to elements with `snap`. */
@Composable
internal fun fling(node: Map<*, *>, state: LazyListState): FlingBehavior =
    if (node["snap"] == true) rememberSnapFlingBehavior(state, SnapPosition.Start) else ScrollableDefaults.flingBehavior()

/** Draws a list with [list], given its modifier, inside a pull to refresh when it has `onRefresh`. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun Refreshable(node: Map<*, *>, modifier: Modifier, list: @Composable (Modifier) -> Unit) {
    val action = node["onRefresh"] ?: return list(modifier)
    val perform = rememberPerform()
    PullToRefreshBox(isRefreshing = node["refreshing"] == true, onRefresh = { perform(action, node["context"]) }, modifier = modifier) {
        list(Modifier.fillMaxSize())
    }
}

private fun sticky(node: Any?): Boolean = (node as? Map<*, *>)?.get("sticky") == true

/** The elements of a column or row, [sticky] ones as sticky headers, each drawn by [content] with its item animation. */
internal fun LazyListScope.elements(
    nodes: List<Any?>,
    key: (Int, Any?) -> Any,
    contentType: (Int, Any?) -> Any?,
    animate: Boolean,
    content: @Composable (Int, Any?, Modifier) -> Unit,
) {
    @Composable
    fun LazyItemScope.extra() = if (animate) Modifier.animateItem() else Modifier
    if (nodes.none(::sticky)) itemsIndexed(nodes, key = key, contentType = contentType) { i, n -> content(i, n, extra()) }
    else nodes.forEachIndexed { i, n ->
        if (sticky(n)) stickyHeader(key(i, n), contentType(i, n)) { content(i, n, Modifier) }
        else item(key(i, n), contentType(i, n)) { content(i, n, extra()) }
    }
}

/** The elements of a grid, each drawn by [content] with its item animation. */
internal fun LazyGridScope.elements(
    nodes: List<Any?>,
    key: (Int, Any?) -> Any,
    contentType: (Int, Any?) -> Any?,
    animate: Boolean,
    content: @Composable (Int, Any?, Modifier) -> Unit,
) {
    @Composable
    fun LazyGridItemScope.extra() = if (animate) Modifier.animateItem() else Modifier
    itemsIndexed(nodes, key = key, contentType = contentType) { i, n -> content(i, n, extra()) }
}

/**
 * An element that swipes away, as [spec] says, its outermost primitive taking [modifier] and drawn by [content];
 * or just drawn, without one.
 */
@Composable
internal fun Dismissible(spec: Any?, element: Any?, modifier: Modifier, content: @Composable (Modifier) -> Unit) {
    if (spec !is Map<*, *>) return content(modifier)
    val perform = rememberPerform()
    // Its own for each element: where elements are known by their place, the next one takes this place once one goes,
    // and mustn't take on its having gone.
    val state = key(listKey(element) ?: element) { rememberSwipeToDismissBoxState() }
    // If the element stays, as content may want, it comes back: also when it was scrolled away before it had.
    LaunchedEffect(state) {
        snapshotFlow { state.currentValue }.collectLatest {
            if (it == SwipeToDismissBoxValue.Settled) return@collectLatest
            delay(600)
            state.reset()
        }
    }
    val direction = spec["direction"]?.toString() ?: "both"
    SwipeToDismissBox(
        state = state,
        backgroundContent = {
            Box(Modifier.fillMaxSize()) {
                CompositionLocalProvider(LocalSlot provides Slot.InBox(this), LocalPending provides null, LocalCarried provides null, LocalReserved provides null) { Render(spec["background"]) }
            }
        },
        modifier = modifier,
        enableDismissFromStartToEnd = direction != "end",
        enableDismissFromEndToStart = direction != "start",
        onDismiss = { value ->
            val went = if (value == SwipeToDismissBoxValue.StartToEnd) "end" else "start"
            val item = if (element is Map<*, *>) element + ("direction" to went) else mapOf("value" to element, "direction" to went)
            perform(spec["onDismiss"], item)
        },
    ) { content(Modifier) }
}

/** The list's [ScrollPosition], for `parallax` and `onScroll` below it. */
internal fun Scrolling.position(vertical: Boolean) = ScrollPosition(vertical) { px() }

/** The start of a list, for staggering its elements' entrances. */
@Composable
internal fun rememberStart() = remember { TimeSource.Monotonic.markNow() }

/** Does a `scroll` step: brings the element at `to` to the start of the list with that id, if one is drawn. */
internal suspend fun Spellbook.scroll(step: Map<*, *>) {
    val list = scrollers[step["scroll"]?.toString()] ?: return
    val to = scrollIndex(step["to"], list.total()) ?: return
    withContext(Dispatchers.Main) { list.scrollTo(to, step["animated"] != false) }
}

/** The index a `scroll` step's [to] names in a list of [total] elements: a number, "start" or "end", kept in range. */
internal fun scrollIndex(to: Any?, total: Int): Int? {
    if (total <= 0) return null
    return when (to) {
        "end" -> total - 1
        "start" -> 0
        is Number -> to.toInt()
        else -> return null
    }.coerceIn(0, total - 1)
}

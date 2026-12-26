package conjure

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PageSize
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/*
 * The primitives: everything the framework draws itself. They know how to lay out and paint, and nothing about any
 * app. Every value they take is generic: sizes in dp, colours, shapes and text styles, each given as itself or as
 * the name of a token in the theme (see [Look]), and actions as data.
 *
 * Every primitive takes:
 * - `width`, `height`, `fill` (true, "width" or "height"), `aspect`, `weight` in a row or column, `align` in a box;
 * - `margin` outside and `padding` inside, a size or {horizontal, vertical, start, top, end, bottom};
 * - `background` or `gradient` {colors, direction: "vertical" or "horizontal"}, `shape` (or just `corners`),
 *   `border` {width, color}, `shadow`, an elevation in dp or {elevation, color}, and `alpha`;
 * - `insets`: "all", "top", "bottom" or "horizontal", to keep clear of system bars;
 * - `onTap`, an action, and `inspect`, a route for long presses in debug builds to show;
 * - `onAppear`, an action performed once when it is first drawn and has stayed drawn `appearAfter` milliseconds;
 * - `label` and `a11y`, for screen readers; see Accessibility.
 *
 * The inputs, `field`, `form` and the controls, are in Controls.
 */
internal val primitives: Map<String, Renderer> = mapOf<String, Renderer>(
    "box" to { node ->
        Box(node.modifier(), contentAlignment = alignment(node["contentAlign"])) {
            Children(node, Slot.InBox(this))
        }
    },
    "column" to { node ->
        val scroll = if (node["scroll"] == true) rememberScrollState() else null
        val modifier = node.modifier().let { if (scroll != null) it.mouseDrag(scroll, Orientation.Vertical).verticalScroll(scroll) else it }
        Column(modifier, verticalArrangement = arrangement(node, LocalLook.current), horizontalAlignment = horizontal(node["align"])) {
            Scrolled(scroll?.let { s -> remember(s) { ScrollPosition(true) { s.value.toFloat() } } }) { Children(node, Slot.InColumn(this)) }
        }
    },
    "row" to { node ->
        val scroll = if (node["scroll"] == true) rememberScrollState() else null
        val modifier = node.modifier().let { if (scroll != null) it.mouseDrag(scroll, Orientation.Horizontal).horizontalScroll(scroll) else it }
        Row(modifier, horizontalArrangement = arrangement(node, LocalLook.current), verticalAlignment = vertical(node["align"])) {
            Scrolled(scroll?.let { s -> remember(s) { ScrollPosition(false) { s.value.toFloat() } } }) { Children(node, Slot.InRow(this)) }
        }
    },
    "text" to { node ->
        val look = LocalLook.current
        val values = look.textValues(node)
        val text = counted(node, text(node["text"])).let { if (values["uppercase"] == true) it.uppercase() else it }
        if (node["roll"] == true) Rolling(text, node.modifier(), look.textStyle(values)) else Text(
            text,
            modifier = node.modifier(),
            style = look.textStyle(values),
            maxLines = (values["maxLines"] as? Number)?.toInt() ?: Int.MAX_VALUE,
            overflow = TextOverflow.Ellipsis,
        )
    },
    "spacer" to { node ->
        val size = LocalLook.current.dp(node["size"])
        Spacer(node.modifier().let { if (size != null) it.width(size).height(size) else it })
    },
    "progress" to { node ->
        val look = LocalLook.current
        val value = node.number("value")?.toFloat()?.coerceIn(0f, 1f) ?: 0f
        Box(node.modifier().background(look.colour(node["track"]) ?: Color.White.copy(alpha = 0.25f), RoundedCornerShape(50))) {
            Box(Modifier.fillMaxWidth(value).fillMaxHeight().background(look.colour(node["color"]) ?: Color.White, RoundedCornerShape(50)))
        }
    },
    "list" to { node -> LazyList(node) },
    "navigator" to { node -> Navigator(node) },
    "canvas" to { node -> ContentCanvas(node, node.modifier()) },
    "image" to { node -> ContentImage(node) },
    "video" to { node -> Video(node) },
    "audio" to { node -> Audio(node) },
    "animation" to { node -> LottieAnimation(node) },
    "payButton" to { node -> PayButton(node) },
    "crossfade" to { node ->
        // What is drawn for the key coming in and the one going out, so that one keeps drawing what it drew; no more,
        // or every key ever shown would be kept.
        val drawn = remember { LinkedHashMap<Any?, Any?>() }
        drawn.remove(node["key"])
        drawn[node["key"]] = node["child"]
        while (drawn.size > 2) drawn.remove(drawn.keys.first())
        Box(node.modifier()) {
            CompositionLocalProvider(LocalSlot provides Slot.InBox(this)) {
                AnimatedContent(node["key"], transitionSpec = { fadeIn() togetherWith fadeOut() }) { key ->
                    Box(Modifier.fillMaxSize()) { CompositionLocalProvider(LocalSlot provides Slot.InBox(this), LocalPending provides null, LocalCarried provides null) { Render(drawn[key]) } }
                }
            }
        }
    },
) + inputs

/**
 * A long list, drawing only what is on screen: `items`, each a component, or data drawn as the component named by
 * `each`. `direction` is "column", "row" or "grid", with `columns` or a `minWidth` for each. `spacing` between them and
 * `contentPadding` around. `itemWidth`, `itemHeight` and `itemAspect` size each cell, for its component to fill. A tap
 * on one performs `onItemTap` with the element as `item`, and one scrolling into view performs `onItemAppear`, once
 * it has stayed `itemAppearAfter` milliseconds, at most once for each element. With a `context`, the element is given
 * it as `context`, so its actions can say which list it was in. Nested lists are flattened and nulls dropped, so a list can
 * be put together from parts. It also takes `animateItems`, `scrollState`, `snap`, `onEndReached`, `onRefresh` and
 * `dismissible`, and its elements `sticky`: see Lists.
 */
@Composable
private fun LazyList(node: Map<*, *>) {
    val each = node["each"]?.toString()
    val look = LocalLook.current
    val lineage = LocalLineage.current
    // Components marked `inline` give up their children to this list, so they are drawn lazily too, in a column only,
    // as that is how a component lays out its children; see Inline.
    val inlining = each == null && node["onItemTap"] == null && node["direction"].let { it == null || it == "column" }
    val laid = remember(node["items"], look, lineage, inlining, node["spacing"]) {
        val flat = flatten(node["items"])
        if (inlining) inlined(flat, look, lineage, node["spacing"]) else Laid(flat, null)
    }
    val items = laid.items
    val nodes = remember(items, each) {
        items.map { element ->
            when {
                each == null -> element
                element is Map<*, *> -> element + ("type" to each)
                else -> mapOf("type" to each, "value" to element)
            }
        }
    }
    val ids = remember(items) { items.map(::listKey) }
    // An element with an `id` keeps its place as others come and go, so it isn't drawn again; one without is known
    // by its position. If two share an id, every element is known by its position.
    val unique = remember(ids) { ids.filterNotNull().let { it.toSet().size == it.size } }
    val key: (Int, Any?) -> Any = { i, _ -> ids[i]?.takeIf { unique }?.let { "id:$it" } ?: "at:$i" }
    // Elements of the same kind share drawn compositions as they scroll: a component's own type, or its `recycle`.
    val contentType: (Int, Any?) -> Any? = { _, n -> (n as? Map<*, *>)?.let { it["recycle"] ?: it["type"] } }
    val spacing = if (laid.spaced != null) 0.dp else look.dp(node["spacing"]) ?: 0.dp
    val padding = look.padding(node["contentPadding"])
    val action = node["onItemTap"]
    val appear = node["onItemAppear"]
    val after = node.number("itemAppearAfter")?.toLong() ?: 0L
    val context = node["context"]

    val cellWidth = look.dp(node["itemWidth"])
    val cellHeight = look.dp(node["itemHeight"])
    val cellAspect = node.number("itemAspect")
    val sized = cellWidth != null || cellHeight != null || cellAspect != null

    // Motion: see Lists.
    val animate = node["animateItems"] == true && unique
    val dismissible = node["dismissible"]
    val start = rememberStart()
    val startAt = node.number("startAt")?.toInt()?.coerceIn(0, (nodes.size - 1).coerceAtLeast(0)) ?: 0
    // The room its elements take, for those with nothing to draw yet to keep; see Room.
    val room = remember(node["direction"]) { Room(vertical = node["direction"] != "row") }

    @Composable
    fun Item(index: Int, child: Any?, extra: Modifier, reserves: Boolean = true) {
        val kind = contentType(index, child)
        val reserved = if (reserves && !sized) remember(room, kind) { Reserved(room, kind) } else null
        val measured = if (reserved == null) extra else remember(reserved, extra) {
            extra.onSizeChanged { room.measured(kind, if (room.vertical) it.height else it.width) }
        }
        val pending = if (action != null || appear != null) {
            val element = items[index].let { e ->
                if (context == null) e else if (e is Map<*, *>) e + ("context" to context) else mapOf("value" to e, "context" to context)
            }
            Pending(null, action, element, appear, after)
        } else null
        val item = ListItem(index, context)
        val swipes = (items[index] as? Map<*, *>)?.let { if ("dismissible" in it) it["dismissible"] else null } ?: dismissible
        Within(items[index]) { Dismissible(swipes, items[index], measured) { outer ->
            if (!sized) CompositionLocalProvider(LocalSlot provides InLazy(outer), LocalPending provides pending, LocalListItem provides item, LocalCarried provides null, LocalStagger provides Stagger(start, index), LocalInLazy provides true, LocalReserved provides reserved) { Render(child) }
            else {
                var cell: Modifier = outer
                cellWidth?.let { cell = cell.width(it) }
                cellHeight?.let { cell = cell.height(it) }
                cellAspect?.let { cell = cell.fillMaxWidth().aspectRatio(it.toFloat()) }
                Box(cell) { CompositionLocalProvider(LocalSlot provides Slot.InBox(this), LocalPending provides pending, LocalListItem provides item, LocalCarried provides null, LocalStagger provides Stagger(start, index), LocalInLazy provides true) { Render(child) } }
            }
        } }
    }

    val pages = node["pages"]
    if (pages != null && pages != false) {
        // A pager: see Lists.
        val state = rememberPagerState(startAt) { nodes.size }
        val scrolling = remember(state) { state.scrolling() }
        ListEffects(node, scrolling)
        val size = look.dp(pages)?.let { PageSize.Fixed(it) } ?: PageSize.Fill
        val pageKey = { i: Int -> key(i, nodes[i]) }
        if (node["direction"] == "row") HorizontalPager(state, node.modifier().wheelSteps(remember(state) { state.stepping() }, Orientation.Horizontal).mouseDrag(state, Orientation.Horizontal, PagerDefaults.flingBehavior(state)), contentPadding = padding, pageSize = size, pageSpacing = spacing, verticalAlignment = vertical(node["align"]), key = pageKey) { i -> Item(i, nodes[i], Modifier, reserves = false) }
        else VerticalPager(state, node.modifier().wheelSteps(remember(state) { state.stepping() }, Orientation.Vertical).mouseDrag(state, Orientation.Vertical, PagerDefaults.flingBehavior(state)), contentPadding = padding, pageSize = size, pageSpacing = spacing, horizontalAlignment = horizontal(node["align"]), key = pageKey) { i -> Item(i, nodes[i], Modifier, reserves = false) }
        return
    }

    when (node["direction"]) {
        "row" -> {
            val state = rememberLazyListState(startAt)
            val scrolling = remember(state) { state.scrolling() }
            val position = remember(scrolling) { scrolling.position(false) }
            ListEffects(node, scrolling)
            Refreshable(node, node.modifier()) { modifier ->
                val flings = fling(node, state)
                LazyRow(modifier.snapSteps(node, state, Orientation.Horizontal).mouseDrag(state, Orientation.Horizontal, flings), state, contentPadding = padding, horizontalArrangement = Arrangement.spacedBy(spacing), verticalAlignment = vertical(node["align"]), flingBehavior = flings) {
                    elements(nodes, key, contentType, animate) { i, child, extra -> Scrolled(position) { Item(i, child, extra) } }
                }
            }
        }
        "grid" -> {
            val cells = node.number("columns")?.let { GridCells.Fixed(it.toInt().coerceAtLeast(1)) } ?: GridCells.Adaptive(look.dp(node["minWidth"]) ?: 120.dp)
            val state = rememberLazyGridState(startAt)
            val scrolling = remember(state) { state.scrolling() }
            val position = remember(scrolling) { scrolling.position(true) }
            ListEffects(node, scrolling)
            Refreshable(node, node.modifier()) { modifier ->
                LazyVerticalGrid(cells, modifier.mouseDrag(state, Orientation.Vertical), state, contentPadding = padding, horizontalArrangement = Arrangement.spacedBy(spacing), verticalArrangement = Arrangement.spacedBy(spacing)) {
                    elements(nodes, key, contentType, animate) { i, child, extra -> Scrolled(position) { Item(i, child, extra) } }
                }
            }
        }
        else -> {
            val state = rememberLazyListState(startAt)
            val scrolling = remember(state) { state.scrolling() }
            val position = remember(scrolling) { scrolling.position(true) }
            ListEffects(node, scrolling)
            Refreshable(node, node.modifier()) { modifier ->
                val flings = fling(node, state)
                LazyColumn(modifier.snapSteps(node, state, Orientation.Vertical).mouseDrag(state, Orientation.Vertical, flings), state, contentPadding = padding, verticalArrangement = Arrangement.spacedBy(spacing), horizontalAlignment = horizontal(node["align"]), flingBehavior = flings) {
                    elements(nodes, key, contentType, animate) { i, child, extra -> Scrolled(position) { Item(i, child, extra) } }
                }
            }
        }
    }
}

internal fun flatten(value: Any?): List<Any?> = when (value) {
    null -> emptyList()
    is List<*> -> value.flatMap { if (it is List<*>) flatten(it) else if (it == null) emptyList() else listOf(it) }
    else -> listOf(value)
}

@Composable
private fun Children(node: Map<*, *>, slot: Slot) {
    val children = flatten(node["children"])
    // An only child keeps the room an element of a lazy list is to take until it has something to draw; see Room.
    val reserved = if (children.size == 1) LocalReserved.current else null
    CompositionLocalProvider(LocalSlot provides slot, LocalPending provides null, LocalCarried provides null, LocalReserved provides reserved) {
        MovingChildren(children) { Render(it) }
    }
}

/**
 * Where a primitive is being drawn, for the modifiers only a parent's scope can give: `weight` and `align`. Slots are
 * equal when their scopes are, so a parent composed again, as each frame of its own motion may, gives its children the
 * same slot, and they aren't composed again with it.
 */
internal sealed interface Slot {
    fun Modifier.place(node: Map<*, *>): Modifier

    object None : Slot {
        override fun Modifier.place(node: Map<*, *>) = this
    }

    data class InBox(private val scope: BoxScope) : Slot {
        override fun Modifier.place(node: Map<*, *>) = if (node["align"] == null) this else with(scope) { align(alignment(node["align"])) }
    }

    data class InColumn(private val scope: ColumnScope) : Slot {
        override fun Modifier.place(node: Map<*, *>) = with(scope) {
            val weight = node.number("weight")?.toFloat()
            if (weight != null && weight > 0) weight(weight) else this@place
        }
    }

    data class InRow(private val scope: RowScope) : Slot {
        override fun Modifier.place(node: Map<*, *>) = with(scope) {
            val weight = node.number("weight")?.toFloat()
            if (weight != null && weight > 0) weight(weight) else this@place
        }
    }
}

internal val LocalSlot = staticCompositionLocalOf<Slot> { Slot.None }

/** Every primitive's own modifiers, from its node, taking on the tap and the inspection its component or list gave it. */
/** Every primitive's own modifiers, for primitives drawn elsewhere. */
@Composable
internal fun Map<*, *>.modifierFor(): Modifier = modifier()

@Composable
private fun Map<*, *>.modifier(): Modifier {
    val slot = LocalSlot.current
    val pending = LocalPending.current
    val look = LocalLook.current
    // Motion: what its component carried to it, its states over its own values, and those values moving; see Motion.
    val carried = LocalCarried.current
    val interactions = if (interactive(carried?.values.orEmpty())) remember { MutableInteractionSource() } else null
    val visual = visual(look, carried?.values.orEmpty(), interactions)
    val node = visual.node
    var m: Modifier = with(slot) { Modifier.place(node) }
    m = m.padding(look.padding(node["margin"]))
    m = m.shared(carried?.values.orEmpty())
    when (node["fill"]) {
        true -> m = m.fillMaxSize()
        "width" -> m = m.fillMaxWidth()
        "height" -> m = m.fillMaxHeight()
    }
    m = m.extent(visual.width, horizontal = true).extent(visual.height, horizontal = false)
    node.number("aspect")?.let { m = m.aspectRatio(it.toFloat()) }
    insets(node["insets"])?.let { m = m.windowInsetsPadding(it) }
    m = m.moving(visual, carried)
    // Dragging and swiping move it, shadow, shape, background and all, so they come before them; see Gestures.
    val gestures = carried?.values.orEmpty()
    m = m.gestures(gestures, pending?.element ?: node, visual.disabled)
    val shape = look.shape(node["shape"], visual.corners?.value ?: node["corners"])
    // A shadow is an elevation, or {elevation, color} for a shadow that shows on dark backgrounds too.
    val shadow = node["shadow"]
    val fill = shape ?: RectangleShape
    val tint = (shadow as? Map<*, *>)?.let { look.colour(it["color"]) } ?: Color.Black
    val elevation = visual.elevation
    val movingElevation = visual.movingElevation
    // What moves is read as it is drawn, so a shadow or a background moving doesn't compose anything again.
    if (movingElevation != null) m = m.graphicsLayer {
        shadowElevation = movingElevation.value.toPx()
        this.shape = fill
        clip = false
        ambientShadowColor = tint
        spotShadowColor = tint
    } else if (elevation != null && elevation.value > 0) {
        m = m.shadow(elevation, fill, clip = false, ambientColor = tint, spotColor = tint)
    }
    if (shape != null) m = m.clip(shape)
    val gradient = look.gradient(node["gradient"])
    val movingBackground = visual.movingBackground
    when {
        gradient != null -> m = m.background(gradient, fill)
        movingBackground != null -> m = m.drawWithCache {
            val outline = fill.createOutline(size, layoutDirection, this)
            onDrawBehind { drawOutline(outline, movingBackground.value) }
        }
        visual.background != null -> m = m.background(visual.background, fill)
    }
    (node["border"] as? Map<*, *>)?.let { border ->
        m = m.border(look.dp(border["width"]) ?: 1.dp, look.colour(border["color"]) ?: Color.White, fill)
    }
    val action = if (visual.disabled) null else node["onTap"] ?: pending?.action
    val element = tapOwner(node, pending?.owner) ?: pending?.element
    val appear = node["onAppear"] ?: pending?.appear
    if (appear != null) Appear(appear, if (node["onAppear"] != null) node else pending?.element, node.number("appearAfter")?.toLong() ?: pending?.after ?: 0L)
    val tracked = pending?.tracked.orEmpty()
    m = m.tracking(tracked)
    m = m.accessible(node)
    val held = if (visual.disabled) null else gestures["onLongPress"]
    val twice = if (visual.disabled) null else gestures["onDoubleTap"]
    m = m.then(Modifier.component(node, pending?.target, element, action, tracked, interactions, held, twice))
    if (interactions != null) m = m.hoverable(interactions).pressable(interactions, action == null)
    return m.padding(look.padding(node["padding"]))
}

/**
 * Performs [action] once [after] milliseconds drawn: not if it goes before then, as on a fast scroll, and not again
 * when it comes back, in a lazy list, which keeps what is saved here for each element.
 */
@Composable
private fun Appear(action: Any, element: Any?, after: Long) {
    val perform = rememberPerform()
    var done by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (done) return@LaunchedEffect
        if (after > 0) delay(after)
        done = true
        perform(action, element)
    }
}

private fun Map<*, *>.number(key: String): Double? = (this[key] as? Number)?.toDouble()

private fun text(value: Any?): String = when (value) {
    null -> ""
    is List<*> -> value.joinToString("") { text(it) }
    is Map<*, *> -> (value["percent"] as? Number)?.let { "${(it.toDouble() * 100).toInt()}%" } ?: ""
    is Double -> if (value % 1.0 == 0.0) value.toLong().toString() else value.toString()
    else -> value.toString()
}

@Composable
private fun insets(value: Any?): WindowInsets? = when (value) {
    "all", true -> WindowInsets.safeDrawing
    "top" -> WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
    "bottom" -> WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)
    "horizontal" -> WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)
    else -> null
}

private fun alignment(value: Any?): Alignment = when (value) {
    "top", "topCenter" -> Alignment.TopCenter
    "topEnd" -> Alignment.TopEnd
    "start", "centerStart" -> Alignment.CenterStart
    "center" -> Alignment.Center
    "end", "centerEnd" -> Alignment.CenterEnd
    "bottomStart" -> Alignment.BottomStart
    "bottom", "bottomCenter" -> Alignment.BottomCenter
    "bottomEnd" -> Alignment.BottomEnd
    else -> Alignment.TopStart
}

private fun horizontal(value: Any?): Alignment.Horizontal = when (value) {
    "center" -> Alignment.CenterHorizontally
    "end" -> Alignment.End
    else -> Alignment.Start
}

private fun vertical(value: Any?): Alignment.Vertical = when (value) {
    "center" -> Alignment.CenterVertically
    "bottom" -> Alignment.Bottom
    else -> Alignment.Top
}

private fun arrangement(node: Map<*, *>, look: Look): Arrangement.HorizontalOrVertical = when (node["arrange"]) {
    "center" -> Arrangement.Center
    "spaceBetween" -> Arrangement.SpaceBetween
    "spaceAround" -> Arrangement.SpaceAround
    "spaceEvenly" -> Arrangement.SpaceEvenly
    else -> Arrangement.spacedBy(look.dp(node["spacing"]) ?: 0.dp)
}

/**
 * Makes a drawn component respond as content says: a tap performs [action] with [element] as `item`, and in debug
 * builds a long press shows what is behind it: [target]'s route, the component, and what its template computes to.
 */
private fun Modifier.component(node: Map<*, *>, target: Target?, element: Any?, action: Any?, tracked: List<Tracked> = emptyList(), interactions: MutableInteractionSource? = null, held: Any? = null, twice: Any? = null): Modifier = composed {
    val perform = rememberPerform()
    val emit = rememberEmit()
    val screen = LocalScreen.current
    // A tap inside a component, not on its outermost primitive, is still that component's.
    val tappedIn = tracked.ifEmpty { listOfNotNull(LocalTracked.current) }
    val inspector = LocalInspector.current
    val own = when (val inspect = node["inspect"]) {
        is String -> route(inspect)
        is List<*> -> inspect.map { it as Any }
        else -> null
    }
    val inspectable = inspector != null && (own != null || target != null)
    // A long press or double tap performs its action with what was pressed as `item`, as a tap does.
    val pressedOn = element ?: node
    if (action == null && held == null && twice == null && !inspectable) this
    else clickable(
        onClickLabel = Accessible.of(node).hint,
        interactions = interactions,
        onClick = {
            if (action != null) {
                tapped(emit, tappedIn, action, screen, node, element)
                perform(action, element)
            }
        },
        onDoubleClick = twice?.let { { tapped(emit, tappedIn, it, screen, node, pressedOn); perform(it, pressedOn) } },
        onLongClick = if (held != null) {
            { tapped(emit, tappedIn, held, screen, node, pressedOn); perform(held, pressedOn) }
        } else if (inspectable) {
            { if (own != null) inspector!!.show(own, node, null) else inspector!!.show(target!!.route, target.value, target.element) }
        } else null,
    )
}

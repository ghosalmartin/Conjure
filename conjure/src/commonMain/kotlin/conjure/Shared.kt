package conjure

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier

/*
 * Shared elements: a primitive, or a component, with `shared`, a key, on the screen going and the screen coming, moves
 * from where it was on one to where it is on the other as the navigator changes screens, growing or shrinking on the
 * way. `shared` is the key, or {key, bounds: true} for things that look different on each screen, which then crossfade
 * as their bounds move. Sheets and dialogs don't share.
 */

@OptIn(ExperimentalSharedTransitionApi::class)
private val LocalSharedTransition = compositionLocalOf<SharedTransitionScope?> { null }

private val LocalScreenVisibility = compositionLocalOf<AnimatedVisibilityScope?> { null }

/** Where screens share elements as they change: around the navigator's screens. */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
internal fun SharedScreens(modifier: Modifier, content: @Composable () -> Unit) {
    SharedTransitionLayout(modifier) { CompositionLocalProvider(LocalSharedTransition provides this) { content() } }
}

/** A screen, coming or going as this scope says, whose elements can share. */
@Composable
internal fun AnimatedVisibilityScope.SharedScreen(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalScreenVisibility provides this) { content() }
}

/** Makes a primitive one end of a shared element, if [carried] has a `shared` key and it is on a screen. */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
internal fun Modifier.shared(carried: Map<*, *>): Modifier {
    val spec = carried["shared"] ?: return this
    val key = (if (spec is Map<*, *>) spec["key"] else spec) ?: return this
    val transition = LocalSharedTransition.current ?: return this
    val visibility = LocalScreenVisibility.current ?: return this
    return with(transition) {
        val state = rememberSharedContentState(key)
        if ((spec as? Map<*, *>)?.get("bounds") == true) sharedBounds(state, visibility) else sharedElement(state, visibility)
    }
}

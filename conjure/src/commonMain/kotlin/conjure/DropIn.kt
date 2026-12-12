package conjure

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import spellbook.reactive.Computed

/*
 * Conjure in an app that already exists. An app need not be Conjure's from the top: any screen of it can draw a
 * Conjure screen, by its link, and keep its own navigation, store, analytics, network and theme.
 *
 * - Draw one: [Conjure], with a [Spellbook], or [ConjureScreen] inside a [SpellbookProvider] already there. On Android
 *   a ConjureView puts one in a View layout, and on iOS ConjureViewController in UIKit or SwiftUI.
 * - Navigation: give [Spellbook.hostNavigation], and the links content opens go to the app first, to push its own
 *   screen, a native one or another Conjure screen, or to let Conjure have them. Links Conjure can't resolve go to it too.
 * - The store: [Spellbook] reads and writes through the functions it is given, so it can be the app's own store.
 * - Analytics: [Spellbook.analytics] sends tracked events wherever the app sends its own.
 * - Network: [Network] takes the app's own Ktor client, with its auth, logging and certificate pinning.
 * - The theme: the app's MaterialTheme is the theme called "host", which content can choose at `themes.current` or
 *   `extend`; with no themes in content at all, it is used as it is.
 *
 * Nothing of this is global: each Spellbook is its own, so two parts of an app can draw from two stores.
 */

/**
 * How links go to the app around Conjure, as [Spellbook.hostNavigation]. Each returns true when the app has dealt with
 * it, and false to let Conjure do as it would without an app around it.
 */
public interface HostNavigation {
    /** Opens [link], with the step's `with`, `present` and such in [options]: the app's own screen for it, say. */
    public fun open(link: String, options: Map<String, Any?>): Boolean = false

    /** Goes back, as a `back` or `dismiss` step asks, when Conjure has no screen of its own to go back from. */
    public fun back(): Boolean = false

    /** A link nothing in content resolves: the app's own, perhaps. */
    public fun unmatched(link: String): Boolean = false
}

/**
 * Draws the screen [link] resolves to, without a navigator: content's own `nav.links`, guards and all, with its
 * arguments. For an app that navigates itself: give [Spellbook.hostNavigation] for the links the screen opens.
 * Draws nothing until the link is resolved, and nothing if it never is.
 *
 * It follows the link's guard, as a navigator's screen would be guarded each time it is opened: when what the guards
 * consulted compute to changes, or the patterns do, the link is resolved again, so signing out of a guarded screen
 * shows its `else` in its place.
 */
@Composable
public fun ConjureScreen(link: String, modifier: Modifier = Modifier) {
    val spellbook = LocalSpellbook.current
    val resolved by produceState<Map<*, *>?>(null, spellbook, link) {
        var first = true
        while (true) {
            val consulted = mutableListOf<Consulted>()
            val found = spellbook.resolve(link, consulted = consulted)
            if (first || found?.entry != value) {
                first = false
                value = found?.entry
                if (found == null) {
                    spellbook.emit("link.unmatched", mapOf("link" to normalLink(link), "source" to LinkSource.HOST))
                    spellbook.hostNavigation?.unmatched(normalLink(link))
                } else spellbook.emit("screen.shown", mapOf("screen" to found.entry["screen"], "link" to found.entry["link"], "pattern" to found.pattern, "source" to LinkSource.HOST))
            }
            changeOf(spellbook, consulted)
        }
    }
    val entry = resolved ?: return
    Box(modifier) {
        CompositionLocalProvider(LocalScreen provides entry["screen"]) {
            Render(((entry["with"] as? Map<*, *>).orEmpty()) + ("type" to entry["screen"]))
        }
    }
}

/** Returns once the patterns, or what one of the guards [consulted] computes to, changes. */
internal suspend fun changeOf(spellbook: Spellbook, consulted: List<Consulted>) {
    val guards = consulted.map { guard ->
        spellbook.reactive.stream(guard.condition, guard.item).filter { it !is Computed.Loading }
            .map { (it as? Computed.Value)?.value }.distinctUntilChanged().drop(1)
    }
    merge(spellbook.stored(listOf("nav", "links")).distinctUntilChanged().drop(1), *guards.toTypedArray()).first()
}

/**
 * Conjure as one composable, for any screen of any app: [spellbook]'s content drawn for [platform], showing what
 * [link] resolves to, or with no link the component `app`, navigator and all.
 */
@Composable
public fun Conjure(spellbook: Spellbook, link: String? = null, platform: String = currentPlatform(), modifier: Modifier = Modifier, debug: Boolean = false) {
    SpellbookProvider(spellbook, platform, debug) {
        if (link != null) ConjureScreen(link, modifier) else Box(modifier) { Render(mapOf("type" to "app")) }
    }
}

/** The platform's name, for templates at `ux.<platform>`: "android", "ios" or "desktop". */
public expect fun currentPlatform(): String

/** The app's MaterialTheme as Conjure tokens, for the theme called "host". */
@Composable
internal fun hostTheme(): Map<String, Any?> {
    val scheme = MaterialTheme.colorScheme
    return remember(scheme) { hostColours(scheme) }
}

internal fun hostColours(c: ColorScheme): Map<String, Any?> {
    fun hex(color: Color) = "#" + (color.toArgb().toLong() and 0xFFFFFFFFL).toString(16).padStart(8, '0').uppercase()
    return mapOf("colors" to mapOf(
        "ink" to hex(c.background), "background" to hex(c.background),
        "surface" to hex(c.surface), "raised" to hex(c.surfaceContainerHigh), "line" to hex(c.outlineVariant),
        "text" to hex(c.onSurface), "muted" to hex(c.onSurfaceVariant), "faint" to hex(c.outline),
        "accent" to hex(c.primary), "onAccent" to hex(c.onPrimary), "accentSoft" to hex(c.primaryContainer),
        "secondary" to hex(c.secondary), "onSecondary" to hex(c.onSecondary), "tertiary" to hex(c.tertiary),
        "danger" to hex(c.error), "onDanger" to hex(c.onError), "scrim" to hex(c.scrim.copy(alpha = 0.6f)),
    ))
}

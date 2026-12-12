package conjure

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/*
 * `payButton` draws the platform's own payment button: Google Pay's on Android and Apple Pay's on iOS, as their
 * guidelines ask. On desktop, and wherever there is none, it draws a plain button in its place.
 *
 * ```json
 * {"type": "payButton", "kind": "buy", "style": "dark", "corners": 12, "onTap": {"pay": {…}}}
 * ```
 *
 * - `onTap`: what a tap does, normally a `pay` step;
 * - `kind`: what the button says, `buy` (the default), `checkout`, `pay`, `plain`, `book`, `donate`, `order` or
 *   `subscribe` (`type` names the primitive, so it can't);
 * - `style`: `dark` (the default), `light`, `outline` (a light button with a border) or `automatic`, to follow dark mode
 *   where the platform can;
 * - `corners`: its corner radius;
 * - `networks`: the card networks Google Pay's button is to show, as a `pay` step's;
 * - `enabled`: false to draw it and ignore taps;
 * - `text`: the words on the plain button, where it is drawn.
 *
 * Without a height or an aspect it is 48 high, and without a width it fills the width it has. Use
 * `payments.available` to choose whether to show it.
 */

/** Whether this platform draws its own payment button. */
internal expect val nativePayButtons: Boolean

/** The platform's payment button, filling [modifier], calling [onTap] when tapped. */
@Composable
internal expect fun NativePayButton(kind: String, style: String, corners: Double?, networks: List<String>, enabled: Boolean, onTap: () -> Unit, modifier: Modifier)

/** Draws a `payButton`. */
@Composable
internal fun PayButton(node: Map<*, *>) {
    val sized = buildMap<Any?, Any?> {
        putAll(node)
        if (node["height"] == null && node["aspect"] == null && node["fill"] != true && node["fill"] != "height") put("height", 48)
        if (node["width"] == null && node["fill"] == null) put("fill", "width")
    }
    val enabled = node["enabled"] != false
    if (!nativePayButtons) {
        Render(plainPayButton(sized, enabled))
        return
    }
    val action = node["onTap"]
    val perform = rememberPerform()
    val emit = rememberEmit()
    val tracked = LocalTracked.current
    val screen = LocalScreen.current
    // The platform's button takes the tap, so it is said and done here, as a tap on any primitive is.
    val tap = {
        if (action != null && enabled) {
            tapped(emit, listOfNotNull(tracked), action, screen, node, node)
            perform(action, node)
        }
    }
    val networks = (node["networks"] as? List<*>)?.map { it.toString() } ?: PaymentRequest.DEFAULT_NETWORKS
    Box((sized - "onTap").modifierFor()) {
        NativePayButton(
            kind = node["kind"]?.toString() ?: "buy",
            style = node["style"]?.toString() ?: "dark",
            corners = (node["corners"] as? Number)?.toDouble(),
            networks = networks,
            enabled = enabled,
            onTap = tap,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

/** A plain button standing in for a platform's payment button: dark or light, saying what its `kind` does. */
internal fun plainPayButton(node: Map<*, *>, enabled: Boolean = true): Map<Any?, Any?> {
    val light = node["style"] == "light" || node["style"] == "outline"
    val words = node["text"]?.toString() ?: when (node["kind"]) {
        "checkout" -> "Check out"
        "book" -> "Book"
        "donate" -> "Donate"
        "order" -> "Order"
        "subscribe" -> "Subscribe"
        "pay", "plain" -> "Pay"
        else -> "Buy"
    }
    return buildMap {
        putAll(node)
        put("type", "box")
        put("contentAlign", "center")
        put("background", node["background"] ?: if (light) "#FFFFFF" else "#000000")
        if (node["shape"] == null && node["corners"] == null) put("corners", 12)
        if (node["style"] == "outline" && node["border"] == null) put("border", mapOf("width" to 1, "color" to "#000000"))
        if (!enabled) {
            remove("onTap")
            put("alpha", 0.5)
        }
        put("a11y", ((node["a11y"] as? Map<*, *>).orEmpty()) + ("role" to "button"))
        put("children", listOf(mapOf("type" to "text", "text" to words, "size" to 17, "weight" to 600, "color" to (node["color"] ?: if (light) "#000000" else "#FFFFFF"))))
    }
}

package conjure

import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalDensity

/*
 * What the device says about how its person wants things, kept in the store at `device` for content to read:
 *
 * - `device.darkMode`: whether the system is in dark mode;
 * - `device.fontScale`: the system's text size, 1 for the default, more for larger text;
 * - `device.reducedMotion`: whether the person has asked for less motion: on Android, animations turned off; on iOS,
 *   Reduce Motion; on desktop, never;
 * - `device.windowWidth` and `device.windowHeight`: the window's size in dp, and `device.widthClass`, "compact",
 *   "medium" or "expanded", for sizes that are a share of the screen, such as pages 80% of its height.
 *
 * They are written as they change, so content can choose a layout for large text, or skip an animation.
 */

/** Keeps `device.*` up to date with the system, for as long as it is drawn. */
@Composable
internal fun DeviceTraits() {
    val spellbook = LocalSpellbook.current
    val dark = isSystemInDarkTheme()
    val fontScale = LocalDensity.current.fontScale
    val reducedMotion = systemReducedMotion()
    val density = LocalDensity.current.density
    val window = LocalWindowInfo.current.containerSize
    LaunchedEffect(spellbook, dark, fontScale, reducedMotion) {
        spellbook.set(listOf("device", "darkMode"), dark)
        spellbook.set(listOf("device", "fontScale"), fontScale.toDouble())
        spellbook.set(listOf("device", "reducedMotion"), reducedMotion)
    }
    LaunchedEffect(spellbook, window, density) {
        if (window.width > 0 && window.height > 0) spellbook.updateDevice(windowValues(window.width / density, window.height / density))
    }
}

/** Whether the system asks for less motion. */
@Composable
internal expect fun systemReducedMotion(): Boolean

/** The window's size as `device` holds it: whole dp, and its width class. */
internal fun windowValues(width: Float, height: Float): Map<String, Any?> =
    mapOf("windowWidth" to kotlin.math.round(width).toInt(), "windowHeight" to kotlin.math.round(height).toInt(), "widthClass" to widthClass(width))

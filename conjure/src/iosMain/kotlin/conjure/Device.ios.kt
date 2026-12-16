package conjure

import androidx.compose.runtime.Composable
import platform.UIKit.UIAccessibilityIsReduceMotionEnabled

/** Reduce Motion, in the accessibility settings. */
@Composable
internal actual fun systemReducedMotion(): Boolean = UIAccessibilityIsReduceMotionEnabled()

internal actual val scrollsByMouseDrag: Boolean = false

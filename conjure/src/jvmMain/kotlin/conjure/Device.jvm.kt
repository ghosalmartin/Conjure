package conjure

import androidx.compose.runtime.Composable

/** Desktops don't say, so never. */
@Composable
internal actual fun systemReducedMotion(): Boolean = false

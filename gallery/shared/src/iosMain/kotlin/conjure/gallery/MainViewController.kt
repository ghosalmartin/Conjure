package conjure.gallery

import androidx.compose.ui.window.ComposeUIViewController
import platform.UIKit.UIViewController
import kotlin.experimental.ExperimentalNativeApi

/** The gallery for iOS, with the inspector in debug builds only. */
@OptIn(ExperimentalNativeApi::class)
fun MainViewController(): UIViewController = ComposeUIViewController { GalleryApp("ios", debug = Platform.isDebugBinary) }

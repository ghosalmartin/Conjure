package conjure.gallery

import androidx.compose.ui.window.ComposeUIViewController
import platform.Foundation.NSBundle
import platform.Foundation.NSLocale
import platform.Foundation.currentLocale
import platform.Foundation.localeIdentifier
import platform.UIKit.UIDevice
import platform.UIKit.UIViewController
import kotlin.experimental.ExperimentalNativeApi

/** The gallery for iOS, with the inspector in debug builds only. */
@OptIn(ExperimentalNativeApi::class)
fun MainViewController(): UIViewController = ComposeUIViewController {
    val device = UIDevice.currentDevice
    GalleryApp("ios", debug = Platform.isDebugBinary, device = mapOf(
        "os" to "${device.systemName} ${device.systemVersion}",
        "model" to device.model,
        "locale" to (NSLocale.currentLocale.localeIdentifier),
        "appVersion" to (NSBundle.mainBundle.infoDictionary?.get("CFBundleShortVersionString") as? String),
    ))
}

package conjure.gallery

import androidx.compose.ui.window.ComposeUIViewController
import conjure.ApnsPush
import conjure.ConjureIos
import platform.Foundation.NSBundle
import platform.Foundation.NSData
import platform.Foundation.NSError
import platform.UIKit.UIViewController
import kotlin.experimental.ExperimentalNativeApi

/** The gallery for iOS, with the inspector in debug builds only, registering with APNs once notifications are allowed. */
@OptIn(ExperimentalNativeApi::class)
fun MainViewController(): UIViewController = ComposeUIViewController {
    GalleryApp(
        "ios", debug = Platform.isDebugBinary,
        device = mapOf("appVersion" to (NSBundle.mainBundle.infoDictionary?.get("CFBundleShortVersionString") as? String)),
        configure = { it.push = ApnsPush() },
    )
}

/*
 * What the SwiftUI app and its delegate call, handing the platform's links and notifications to Conjure.
 */

/** As the app finishes launching: sees notifications tapped while it wasn't running. */
fun installNotifications() = ConjureIos.install()

/** A link from `onOpenURL` or a universal link. */
fun openLink(url: String) = ConjureIos.open(url)

/** The APNs device token. */
fun registeredForPush(deviceToken: NSData) = ConjureIos.registered(deviceToken)

fun failedToRegisterForPush(error: NSError) = ConjureIos.failedToRegister(error)

/** A remote notification arriving while the app is open. */
fun receivedPush(userInfo: Map<Any?, *>) = ConjureIos.received(userInfo)

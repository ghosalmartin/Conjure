package conjure

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.get
import kotlinx.cinterop.reinterpret
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import platform.Foundation.NSBundle
import platform.Foundation.NSData
import platform.Foundation.NSError
import platform.Foundation.NSTimeZone
import platform.Foundation.NSURL
import platform.Foundation.localTimeZone
import platform.Network.nw_path_get_status
import platform.Network.nw_path_monitor_cancel
import platform.Network.nw_path_monitor_create
import platform.Network.nw_path_monitor_set_queue
import platform.Network.nw_path_monitor_set_update_handler
import platform.Network.nw_path_monitor_start
import platform.Network.nw_path_status_satisfied
import platform.UIKit.UIActivityViewController
import platform.UIKit.UIApplication
import platform.UIKit.UIDevice
import platform.UIKit.UIPasteboard
import platform.UIKit.UIViewController
import platform.UIKit.popoverPresentationController
import platform.UIKit.registerForRemoteNotifications
import platform.UserNotifications.UNAuthorizationOptionAlert
import platform.UserNotifications.UNAuthorizationOptionBadge
import platform.UserNotifications.UNAuthorizationOptionSound
import platform.UserNotifications.UNAuthorizationStatusAuthorized
import platform.UserNotifications.UNAuthorizationStatusDenied
import platform.UserNotifications.UNAuthorizationStatusEphemeral
import platform.UserNotifications.UNAuthorizationStatusProvisional
import platform.UserNotifications.UNMutableNotificationContent
import platform.UserNotifications.UNNotification
import platform.UserNotifications.UNNotificationPresentationOptionBanner
import platform.UserNotifications.UNNotificationPresentationOptionList
import platform.UserNotifications.UNNotificationPresentationOptionSound
import platform.UserNotifications.UNNotificationPresentationOptions
import platform.UserNotifications.UNNotificationRequest
import platform.UserNotifications.UNNotificationResponse
import platform.UserNotifications.UNPushNotificationTrigger
import platform.UserNotifications.UNTimeIntervalNotificationTrigger
import platform.UserNotifications.UNUserNotificationCenter
import platform.UserNotifications.UNUserNotificationCenterDelegateProtocol
import platform.darwin.NSObject
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

@Composable
internal actual fun platformDevice(): Map<String, Any?> = remember {
    val device = UIDevice.currentDevice
    mapOf(
        "os" to "${device.systemName} ${device.systemVersion}",
        "model" to device.model,
        "timezone" to NSTimeZone.localTimeZone.name,
    )
}

@Composable
internal actual fun rememberOnline(): Flow<Boolean> = remember {
    callbackFlow {
        val monitor = nw_path_monitor_create()
        nw_path_monitor_set_update_handler(monitor) { path -> trySend(nw_path_get_status(path) == nw_path_status_satisfied) }
        nw_path_monitor_set_queue(monitor, dispatch_get_main_queue())
        nw_path_monitor_start(monitor)
        awaitClose { nw_path_monitor_cancel(monitor) }
    }.distinctUntilChanged()
}

@Composable
internal actual fun rememberHost(openUrl: (String) -> Unit): Host = remember(openUrl) {
    object : Host {
        override fun openUrl(url: String) = openUrl(url)

        override fun ownsUrl(url: String): Boolean {
            val scheme = url.substringBefore(':', "").lowercase()
            return scheme.isNotEmpty() && scheme in ownSchemes
        }

        override fun copy(text: String) = onMain { UIPasteboard.generalPasteboard.string = text }

        override fun share(text: String?, url: String?, title: String?) = onMain {
            val items = listOfNotNull(text, url?.let { NSURL.URLWithString(it) ?: it })
            val sheet = UIActivityViewController(items, null)
            val top = topController() ?: return@onMain
            sheet.popoverPresentationController?.sourceView = top.view
            top.presentViewController(sheet, animated = true, completion = null)
        }
    }
}

/** The URL schemes the app declares as its own, at `CFBundleURLTypes` in its Info.plist. */
private val ownSchemes: Set<String> by lazy {
    (NSBundle.mainBundle.objectForInfoDictionaryKey("CFBundleURLTypes") as? List<*>).orEmpty()
        .flatMap { ((it as? Map<*, *>)?.get("CFBundleURLSchemes") as? List<*>).orEmpty() }
        .mapNotNull { (it as? String)?.lowercase() }.toSet()
}

private fun topController(): UIViewController? {
    @Suppress("DEPRECATION")
    var top = UIApplication.sharedApplication.keyWindow?.rootViewController
    while (top?.presentedViewController != null) top = top.presentedViewController
    return top
}

private fun onMain(block: () -> Unit) = dispatch_async(dispatch_get_main_queue()) { block() }

@Composable
internal actual fun rememberNotifications(): Notifications = remember { IosNotifications.also { ConjureIos.install() } }

/** iOS's notifications, through the UNUserNotificationCenter. */
internal object IosNotifications : Notifications {
    private val center get() = UNUserNotificationCenter.currentNotificationCenter()

    override suspend fun permission(): String = suspendCoroutine { done ->
        center.getNotificationSettingsWithCompletionHandler { settings ->
            done.resume(when (settings?.authorizationStatus) {
                UNAuthorizationStatusAuthorized, UNAuthorizationStatusProvisional, UNAuthorizationStatusEphemeral -> "granted"
                UNAuthorizationStatusDenied -> "denied"
                else -> "undetermined"
            })
        }
    }

    override suspend fun request(): String {
        if (permission() != "undetermined") return permission()
        suspendCoroutine { done ->
            center.requestAuthorizationWithOptions(UNAuthorizationOptionAlert or UNAuthorizationOptionSound or UNAuthorizationOptionBadge) { _, _ -> done.resume(Unit) }
        }
        return permission()
    }

    override suspend fun schedule(notification: LocalNotification) {
        val content = UNMutableNotificationContent().apply {
            notification.title?.let { setTitle(it) }
            notification.body?.let { setBody(it) }
            setUserInfo(mapOf<Any?, Any?>(PAYLOAD to notification.payload().pretty()))
        }
        val seconds = notification.at?.let { (it - kotlin.time.Clock.System.now().toEpochMilliseconds()) / 1000.0 }
        val trigger = seconds?.takeIf { it >= 1 }?.let { UNTimeIntervalNotificationTrigger.triggerWithTimeInterval(it, repeats = false) }
        center.addNotificationRequest(UNNotificationRequest.requestWithIdentifier(notification.id, content, trigger), withCompletionHandler = null)
    }

    override suspend fun cancel(id: String) {
        center.removePendingNotificationRequestsWithIdentifiers(listOf(id))
        center.removeDeliveredNotificationsWithIdentifiers(listOf(id))
    }

    const val PAYLOAD = "conjure.payload"
}

/**
 * Conjure's connection to iOS, for the app delegate and the SwiftUI app to call: [install] as the app finishes
 * launching, so a notification tapped while the app wasn't running is seen; [open] for `onOpenURL` and universal
 * links; and the remote notification callbacks, for APNs.
 */
public object ConjureIos {
    private var delegate: NotificationDelegate? = null

    /**
     * Becomes the notification centre's delegate, to see notifications arrive in the foreground and be tapped, unless
     * the app has a delegate of its own, which is left as it is.
     */
    public fun install() {
        if (delegate != null) return
        val center = UNUserNotificationCenter.currentNotificationCenter()
        if (center.delegate != null) return
        val made = NotificationDelegate()
        delegate = made
        center.delegate = made
    }

    /** Opens [url], from `onOpenURL` or a universal link's user activity, once navigation is ready. */
    public fun open(url: String): Unit = SystemLinks.deliver(url, LinkSource.EXTERNAL)

    /** From `application(_:didRegisterForRemoteNotificationsWithDeviceToken:)`: the APNs token, as hex. */
    @OptIn(ExperimentalForeignApi::class)
    public fun registered(deviceToken: NSData) {
        val bytes = deviceToken.bytes?.reinterpret<UByteVar>() ?: return
        val hex = buildString { for (i in 0 until deviceToken.length.toInt()) append(bytes[i].toString(16).padStart(2, '0')) }
        PushInbox.token(hex, "apns")
    }

    /** From `application(_:didFailToRegisterForRemoteNotificationsWithError:)`. */
    public fun failedToRegister(error: NSError) {
        println("Conjure: no APNs token: ${error.localizedDescription}")
    }

    /** From `application(_:didReceiveRemoteNotification:)`, for a message arriving with the app open. */
    public fun received(userInfo: Map<Any?, *>): Unit = PushInbox.received(payload(userInfo))

    internal fun payload(userInfo: Map<Any?, *>?): Map<String, Any?> {
        val info = userInfo.orEmpty()
        (info[IosNotifications.PAYLOAD] as? String)?.let { text -> return (runCatching { parseJson(text) as? Map<*, *> }.getOrNull()).orEmpty().mapKeys { it.key.toString() } }
        val alert = ((info["aps"] as? Map<*, *>)?.get("alert"))
        return info.filterKeys { it != "aps" }.mapKeys { it.key.toString() } + when (alert) {
            is Map<*, *> -> listOfNotNull(alert["title"]?.let { "title" to it.toString() }, alert["body"]?.let { "body" to it.toString() }).toMap()
            is String -> mapOf("body" to alert)
            else -> emptyMap()
        }
    }
}

/** Registers with APNs once notifications are allowed; the token comes back through [ConjureIos.registered]. */
public class ApnsPush : PushProvider {
    override fun register(): Unit = onMain { UIApplication.sharedApplication.registerForRemoteNotifications() }
}

private class NotificationDelegate : NSObject(), UNUserNotificationCenterDelegateProtocol {
    override fun userNotificationCenter(
        center: UNUserNotificationCenter,
        willPresentNotification: UNNotification,
        withCompletionHandler: (UNNotificationPresentationOptions) -> Unit,
    ) {
        val remote = willPresentNotification.request.trigger is UNPushNotificationTrigger
        if (remote) {
            // Content decides whether a message arriving in the foreground is shown; see Spellbook.notificationReceived.
            PushInbox.received(ConjureIos.payload(willPresentNotification.request.content.userInfo))
            withCompletionHandler(0u)
        } else {
            withCompletionHandler(UNNotificationPresentationOptionBanner or UNNotificationPresentationOptionSound or UNNotificationPresentationOptionList)
        }
    }

    override fun userNotificationCenter(
        center: UNUserNotificationCenter,
        didReceiveNotificationResponse: UNNotificationResponse,
        withCompletionHandler: () -> Unit,
    ) {
        PushInbox.opened(ConjureIos.payload(didReceiveNotificationResponse.notification.request.content.userInfo))
        withCompletionHandler()
    }
}

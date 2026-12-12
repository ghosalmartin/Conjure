package conjure.push.fcm

import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import conjure.PushInbox
import conjure.PushProvider

/**
 * Registers with Firebase Cloud Messaging once notifications are allowed: `spellbook.push = FcmPush()`. The token is
 * written to `device.pushToken`. Without Firebase set up in the app, it does nothing.
 *
 * A message tapped while the app was in the background starts its launch activity with the message's data as extras;
 * give the data a `link`, and `ConjureAndroid.intent` opens it, as a link from outside: any app can start the activity
 * with the same extras, so they can't be told from a tapped notification.
 */
public class FcmPush : PushProvider {
    override fun register() {
        runCatching {
            FirebaseMessaging.getInstance().token.addOnSuccessListener { token -> PushInbox.token(token, "fcm") }
        }.onFailure { println("Conjure: Firebase isn't set up in this app, so there is no FCM token: ${it.message}") }
    }
}

/**
 * Hands FCM's new tokens and the messages that arrive while the app is in the foreground to Conjure, as
 * `notification.token` and `notification.received`. The manifest registers it; an app needs to do nothing more.
 */
public class ConjureMessagingService : FirebaseMessagingService() {
    override fun onNewToken(token: String) {
        PushInbox.token(token, "fcm")
    }

    override fun onMessageReceived(message: RemoteMessage) {
        val payload = buildMap<String, Any?> {
            putAll(message.data)
            message.notification?.title?.let { put("title", it) }
            message.notification?.body?.let { put("body", it) }
            message.messageId?.let { put("id", it) }
        }
        PushInbox.received(payload)
    }
}

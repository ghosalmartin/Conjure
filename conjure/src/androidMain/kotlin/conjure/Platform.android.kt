package conjure

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import java.util.TimeZone

/**
 * Conjure's connection to an Android activity, made with one call to [attach] in `onCreate`, and [intent] in
 * `onNewIntent`: it lets `{"notifications": "request"}` ask for the permission, and hands links from intents, a deep
 * link or a tapped notification, to [SystemLinks] and [PushInbox].
 *
 * The launch activity is exported, so any app can start it with any extras. Only Conjure's own notifications are
 * taken as notifications: they carry a secret made once for each install and kept in the app's private preferences,
 * which no other app can read. A link in an intent without it, as from another app, or from a push provider's message
 * tapped in the background, is opened as a link from outside, never as a tapped notification.
 */
public object ConjureAndroid {
    internal const val EXTRA_LINK: String = "conjure.link"
    internal const val EXTRA_PAYLOAD: String = "conjure.payload"
    internal const val EXTRA_SECRET: String = "conjure.secret"
    private var context: Context? = null
    private var launcher: ActivityResultLauncher<String>? = null
    private var answer: CompletableDeferred<Boolean>? = null

    /** Connects [activity]: call in `onCreate`, before it starts. It also handles the intent that started it. */
    public fun attach(activity: ComponentActivity) {
        useFilesOf(activity)
        context = activity.applicationContext
        // The answer reaches whichever activity is registered when it comes, as after a rotation, and whoever waits for it.
        val registered = activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted -> answer?.complete(granted) }
        launcher = registered
        // An activity that has gone can't ask, and mustn't be kept from the garbage collector.
        activity.lifecycle.addObserver(LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_DESTROY && launcher === registered) launcher = null
        })
        intent(activity.intent)
    }

    /**
     * Hands [intent]'s link to Conjure: a tapped notification's, with what it carried, or a deep link's, a VIEW intent's
     * data. Call in `onNewIntent` too. Each intent is handled once, and one the system gives again from the recent apps,
     * after the process had ended, not at all.
     */
    public fun intent(intent: Intent?) {
        intent ?: return
        if (intent.getBooleanExtra(HANDLED, false)) return
        intent.putExtra(HANDLED, true)
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        val payload = intent.getStringExtra(EXTRA_PAYLOAD)
        val secret = context?.let { secret(it) }
        val ours = secret != null && secret == intent.getStringExtra(EXTRA_SECRET)
        if (payload != null && ours) {
            val values = runCatching { parseJson(payload) as? Map<*, *> }.getOrNull().orEmpty().mapKeys { it.key.toString() }
            PushInbox.opened(values)
            return
        }
        // A remote notification tapped while the app was in the background starts it with the message's data as extras;
        // anyone can send those, so its link is only a link.
        val link = intent.getStringExtra(EXTRA_LINK) ?: intent.extras?.getString("link")?.takeIf { intent.action == Intent.ACTION_MAIN }
        if (link != null) return SystemLinks.deliver(link, LinkSource.EXTERNAL)
        if (intent.action == Intent.ACTION_VIEW) intent.dataString?.let { SystemLinks.deliver(it, LinkSource.EXTERNAL) }
    }

    internal suspend fun requestPermission(): Boolean = withContext(Dispatchers.Main.immediate) {
        // A second request while the first is waiting waits for the same answer.
        answer?.takeIf { !it.isCompleted }?.let { return@withContext it.await() }
        val launcher = launcher ?: return@withContext false
        val waiting = CompletableDeferred<Boolean>()
        answer = waiting
        if (runCatching { launcher.launch(Manifest.permission.POST_NOTIFICATIONS) }.isFailure) {
            answer = null
            return@withContext false
        }
        waiting.await()
    }

    /** This install's secret, which Conjure's own notifications carry: made the first time, kept privately. */
    @Synchronized
    internal fun secret(context: Context): String {
        val preferences = context.getSharedPreferences(SECRETS, Context.MODE_PRIVATE)
        preferences.getString("notifications", null)?.let { return it }
        val made = java.util.UUID.randomUUID().toString()
        preferences.edit().putString("notifications", made).commit()
        return made
    }

    private const val HANDLED = "conjure.handled"
    private const val SECRETS = "conjure.secrets"
}

@Composable
internal actual fun platformDevice(): Map<String, Any?> = remember {
    mapOf(
        "os" to "Android ${Build.VERSION.RELEASE}",
        "api" to Build.VERSION.SDK_INT,
        "model" to "${Build.MANUFACTURER} ${Build.MODEL}",
        "timezone" to TimeZone.getDefault().id,
    )
}

@Composable
internal actual fun rememberOnline(): Flow<Boolean> {
    val context = LocalContext.current.applicationContext
    return remember(context) {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return@remember flowOf(true)
        callbackFlow {
            val online = HashSet<Network>()
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) { online += network; trySend(true) }
                override fun onLost(network: Network) { online -= network; trySend(online.isNotEmpty()) }
            }
            val registered = runCatching {
                manager.registerNetworkCallback(NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), callback)
            }.isSuccess
            trySend(runCatching { manager.getNetworkCapabilities(manager.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true }.getOrDefault(true))
            awaitClose { if (registered) runCatching { manager.unregisterNetworkCallback(callback) } }
        }.distinctUntilChanged()
    }
}

@Composable
internal actual fun rememberHost(openUrl: (String) -> Unit): Host {
    val context = LocalContext.current
    return remember(context, openUrl) {
        object : Host {
            override fun openUrl(url: String) = openUrl(url)

            override fun ownsUrl(url: String): Boolean = runCatching {
                val view = Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)).setPackage(context.packageName)
                context.packageManager.resolveActivity(view, 0) != null
            }.getOrDefault(false)

            override fun copy(text: String) {
                context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("text", text))
            }

            override fun share(text: String?, url: String?, title: String?) {
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, listOfNotNull(text, url).joinToString("\n"))
                    title?.let { putExtra(Intent.EXTRA_TITLE, it); putExtra(Intent.EXTRA_SUBJECT, it) }
                }
                val chooser = Intent.createChooser(send, title)
                if (context !is android.app.Activity) chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { context.startActivity(chooser) }
            }
        }
    }
}

@Composable
internal actual fun rememberNotifications(): Notifications {
    val context = LocalContext.current.applicationContext
    return remember(context) { AndroidNotifications(context) }
}

/**
 * Android's notifications: posted by the [NotificationManager], in content's channels, and later ones set with the
 * [AlarmManager], inexactly, to be posted by [NotificationReceiver]. Tapping one opens the app's launch activity, with
 * what the notification carries, for [ConjureAndroid.intent] to hand on.
 */
public class AndroidNotifications(private val context: Context) : Notifications {
    private val manager get() = context.getSystemService(NotificationManager::class.java)

    override suspend fun permission(): String = when {
        Build.VERSION.SDK_INT < 33 -> if (manager.areNotificationsEnabled()) "granted" else "denied"
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED -> "granted"
        asked(context) -> "denied"
        else -> "undetermined"
    }

    override suspend fun request(): String {
        if (Build.VERSION.SDK_INT < 33 || permission() == "granted") return permission()
        val granted = ConjureAndroid.requestPermission()
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).edit().putBoolean("asked", true).apply()
        return if (granted) "granted" else permission()
    }

    override suspend fun channels(channels: List<Map<*, *>>) {
        ensureDefault(context)
        for (c in channels) {
            val id = c["id"]?.toString() ?: continue
            val importance = when (c["importance"]) {
                "low" -> NotificationManager.IMPORTANCE_LOW
                "high" -> NotificationManager.IMPORTANCE_HIGH
                "min" -> NotificationManager.IMPORTANCE_MIN
                else -> NotificationManager.IMPORTANCE_DEFAULT
            }
            manager.createNotificationChannel(NotificationChannel(id, c["name"]?.toString() ?: id, importance).apply {
                description = c["description"]?.toString()
            })
        }
    }

    override suspend fun schedule(notification: LocalNotification) {
        val payload = notification.payload().pretty()
        val at = notification.at
        if (at == null || at <= System.currentTimeMillis()) return post(context, notification.id, notification.channel, payload)
        val intent = Intent(context, NotificationReceiver::class.java).putExtra(ConjureAndroid.EXTRA_PAYLOAD, payload)
            .putExtra(CHANNEL, notification.channel).setAction(notification.id)
        val pending = PendingIntent.getBroadcast(context, notification.id.hashCode(), intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        context.getSystemService(AlarmManager::class.java)?.set(AlarmManager.RTC_WAKEUP, at, pending)
    }

    override suspend fun cancel(id: String) {
        manager.cancel(id, 0)
        val intent = Intent(context, NotificationReceiver::class.java).setAction(id)
        PendingIntent.getBroadcast(context, id.hashCode(), intent, PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE)
            ?.let { context.getSystemService(AlarmManager::class.java)?.cancel(it) }
    }

    internal companion object {
        const val CHANNEL = "conjure.channel"
        private const val PREFERENCES = "conjure.notifications"

        fun asked(context: Context) = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).getBoolean("asked", false)

        fun ensureDefault(context: Context) {
            val manager = context.getSystemService(NotificationManager::class.java)
            if (manager.getNotificationChannel("default") == null) {
                manager.createNotificationChannel(NotificationChannel("default", "Notifications", NotificationManager.IMPORTANCE_DEFAULT))
            }
        }

        /** Posts the notification [payload] describes, in [channel], tapping it opening the app with it. */
        fun post(context: Context, id: String, channel: String?, payload: String) {
            if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
            ensureDefault(context)
            val values = runCatching { parseJson(payload) as? Map<*, *> }.getOrNull().orEmpty()
            val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)?.apply {
                putExtra(ConjureAndroid.EXTRA_PAYLOAD, payload)
                putExtra(ConjureAndroid.EXTRA_SECRET, ConjureAndroid.secret(context))
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            val tap = launch?.let { PendingIntent.getActivity(context, id.hashCode(), it, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE) }
            val built = android.app.Notification.Builder(context, channel ?: "default")
                .setSmallIcon(context.applicationInfo.icon.takeIf { it != 0 } ?: android.R.drawable.ic_dialog_info)
                .setContentTitle(values["title"]?.toString())
                .setContentText(values["body"]?.toString())
                .setAutoCancel(true)
                .apply { tap?.let { setContentIntent(it) } }
                .build()
            context.getSystemService(NotificationManager::class.java).notify(id, 0, built)
        }
    }
}

/** Posts a notification [AndroidNotifications] set for later, when its time comes. */
public class NotificationReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val payload = intent.getStringExtra(ConjureAndroid.EXTRA_PAYLOAD) ?: return
        AndroidNotifications.post(context, intent.action ?: return, intent.getStringExtra(AndroidNotifications.CHANNEL), payload)
    }
}

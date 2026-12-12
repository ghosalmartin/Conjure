package conjure

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/*
 * Notifications, as content's steps and events. Conjure keeps no push provider of its own: a [PushProvider] registers
 * the device with one, and hands what arrives to [PushInbox].
 *
 * Steps:
 * - `{"notifications": "request"}` asks for permission, if it hasn't been given or refused; the answer, "granted",
 *   "denied" or "undetermined", is written to `device.notifications` and emitted as `notification.permission`, with
 *   `status`. Once granted, the [Spellbook.push] provider registers for remote notifications.
 * - `{"notify": {"title", "body", "link", "at", "in", "id", "channel", "data"}}` shows a local notification: `at` an ISO
 *   8601 time, or `in` seconds from now, or now. Tapping it opens its `link`.
 * - `{"cancelNotification": id}` takes one back, shown or waiting.
 *
 * Content declares Android's channels at `notifications.channels`: [{id, name, description, importance: "low",
 * "default" or "high"}]. A notification without a `channel` goes in "default".
 *
 * Events, each with the notification's `payload` (its `title`, `body`, `link` and data):
 * - `notification.token`, with `token` and `provider`, when a provider gives the device's token, also written to
 *   `device.pushToken`;
 * - `notification.received`, when one arrives while the app is in the foreground; shown too if
 *   `notifications.foreground` is true;
 * - `notification.opened`, when one is tapped, after which its `link`, if it has one, is opened, from a cold start too.
 */

/** A local notification, for [Notifications.schedule]: [at] epoch milliseconds, or now when null. */
public class LocalNotification(
    public val id: String,
    public val title: String?,
    public val body: String?,
    public val link: String?,
    public val at: Long?,
    public val channel: String?,
    public val data: Map<String, Any?> = emptyMap(),
) {
    /** What the notification carries, for `notification.opened` to give as its `payload`. */
    public fun payload(): Map<String, Any?> = data + buildMap {
        put("id", id)
        title?.let { put("title", it) }
        body?.let { put("body", it) }
        link?.let { put("link", it) }
    }
}

/** The platform's notifications: the permission to show them, and local ones shown now or later. */
public interface Notifications {
    /** "granted", "denied" or "undetermined". */
    public suspend fun permission(): String

    /** Asks for permission if it is undetermined, and says what it is after. */
    public suspend fun request(): String

    public suspend fun schedule(notification: LocalNotification)

    public suspend fun cancel(id: String)

    /** Content's channels, for the platforms that have them. */
    public suspend fun channels(channels: List<Map<*, *>>) {}

    public companion object {
        /** No notifications: the permission is never given. */
        public val None: Notifications = object : Notifications {
            override suspend fun permission() = "denied"
            override suspend fun request() = "denied"
            override suspend fun schedule(notification: LocalNotification) {}
            override suspend fun cancel(id: String) {}
        }
    }
}

/**
 * Registers the device for remote notifications with a provider, such as APNs or Firebase Cloud Messaging. What the
 * provider delivers, the token, messages and taps, goes to [PushInbox]. Conjure calls [register] once notifications
 * are allowed.
 */
public fun interface PushProvider {
    public fun register()

    public companion object {
        public val None: PushProvider = PushProvider { }
    }
}

/**
 * Where push providers and the platform's notifications hand over what happens, from any thread and before anything is
 * ready: it is kept until [SpellbookProvider] is drawn and navigation is ready, then emitted in turn. As with
 * [LinkInbox], one Spellbook at a time takes what arrives: the first ready, until it stops.
 */
public object PushInbox {
    private sealed interface Delivery
    private class Token(val token: String, val provider: String) : Delivery
    private class Received(val payload: Map<String, Any?>) : Delivery
    private class Opened(val payload: Map<String, Any?>) : Delivery

    private val waiting = Channel<Delivery>(Channel.UNLIMITED)
    private val draining = Mutex()

    /** The device's token from [provider], such as "apns" or "fcm". */
    public fun token(token: String, provider: String) { waiting.trySend(Token(token, provider)) }

    /** A notification arrived while the app was in the foreground. */
    public fun received(payload: Map<String, Any?>) { waiting.trySend(Received(payload)) }

    /** A notification was tapped: its `link`, if any, is opened once navigation is ready. */
    public fun opened(payload: Map<String, Any?>) { waiting.trySend(Opened(payload)) }

    internal suspend fun drainInto(spellbook: Spellbook) {
        spellbook.stored(TAB).first { it != null }
        draining.withLock {
            for (delivery in waiting) when (delivery) {
                is Token -> spellbook.pushToken(delivery.token, delivery.provider)
                is Received -> spellbook.notificationReceived(delivery.payload)
                is Opened -> spellbook.notificationOpened(delivery.payload)
            }
        }
    }
}

/** Writes [token] to `device.pushToken` and emits `notification.token`. */
public suspend fun Spellbook.pushToken(token: String, provider: String) {
    updateDevice(mapOf("pushToken" to token, "pushProvider" to provider))
    emit("notification.token", mapOf("token" to token, "provider" to provider))
}

/** Emits `notification.received`, and shows it if content says to at `notifications.foreground`. */
public suspend fun Spellbook.notificationReceived(payload: Map<String, Any?>) {
    emit("notification.received", mapOf("payload" to payload))
    if (read(listOf("notifications", "foreground")) == true) {
        notifications.schedule(LocalNotification(
            payload["id"]?.toString() ?: randomId(), payload["title"]?.toString(), payload["body"]?.toString(),
            payload["link"]?.toString(), null, payload["channel"]?.toString(), payload,
        ))
    }
}

/** Emits `notification.opened`, then opens the notification's `link`, if it has one. */
public suspend fun Spellbook.notificationOpened(payload: Map<String, Any?>) {
    emit("notification.opened", mapOf("payload" to payload))
    payload["link"]?.toString()?.takeIf { it.isNotBlank() }?.let { open(it, LinkSource.NOTIFICATION) }
}

/** Asks for permission and says what it is, as the step `{"notifications": "request"}` does. */
public suspend fun Spellbook.requestNotifications(): String {
    val status = notifications.request()
    updateDevice(mapOf("notifications" to status))
    emit("notification.permission", mapOf("status" to status))
    if (status == "granted") push.register()
    return status
}

/** [spec], a `notify` step's values, as a [LocalNotification]; [now] in epoch milliseconds. */
@OptIn(ExperimentalTime::class)
internal fun localNotification(spec: Map<*, *>, now: Long): LocalNotification {
    val at = (spec["at"] as? String)?.let { runCatching { Instant.parse(it).toEpochMilliseconds() }.getOrNull() }
        ?: (spec["in"] as? Number)?.let { now + (it.toDouble() * 1000).toLong() }
    return LocalNotification(
        id = spec["id"]?.toString() ?: randomId(),
        title = spec["title"]?.toString(),
        body = spec["body"]?.toString(),
        link = spec["link"]?.toString(),
        at = at,
        channel = spec["channel"]?.toString(),
        data = (spec["data"] as? Map<*, *>).orEmpty().mapKeys { it.key.toString() },
    )
}

@OptIn(ExperimentalTime::class)
internal val notificationSteps: Map<String, StepHandler> = mapOf(
    "notifications" to StepHandler { step, _ -> if (step["notifications"] == "request") requestNotifications() },
    "notify" to StepHandler { step, _ ->
        val spec = step["notify"] as? Map<*, *> ?: return@StepHandler
        notifications.schedule(localNotification(spec, Clock.System.now().toEpochMilliseconds()))
    },
    "cancelNotification" to StepHandler { step, _ -> step["cancelNotification"]?.toString()?.let { notifications.cancel(it) } },
)

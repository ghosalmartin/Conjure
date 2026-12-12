package conjure

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import java.awt.SystemTray
import java.awt.Toolkit
import java.awt.TrayIcon
import java.awt.datatransfer.StringSelection
import java.awt.image.BufferedImage
import java.util.TimeZone

@Composable
internal actual fun platformDevice(): Map<String, Any?> = remember {
    mapOf(
        "os" to "${System.getProperty("os.name")} ${System.getProperty("os.version")}",
        "model" to System.getProperty("os.arch"),
        "timezone" to TimeZone.getDefault().id,
    )
}

/** Desktop assumes it is online. */
@Composable
internal actual fun rememberOnline(): Flow<Boolean> = remember { flowOf(true) }

/** On desktop, sharing copies the text and URL, as there is no share sheet. */
@Composable
internal actual fun rememberHost(openUrl: (String) -> Unit): Host = remember(openUrl) {
    object : Host {
        override fun openUrl(url: String) = openUrl(url)

        override fun copy(text: String) {
            runCatching { Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null) }
        }

        override fun share(text: String?, url: String?, title: String?) = copy(listOfNotNull(text, url).joinToString("\n"))
    }
}

@Composable
internal actual fun rememberNotifications(): Notifications = remember { DesktopNotifications }

/**
 * Notifications on desktop: messages from an icon in the system tray, where there is one, and none where there isn't.
 * Later ones wait in a coroutine, so they are shown only while the app runs. Clicking one opens its link.
 */
internal object DesktopNotifications : Notifications {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val waiting = HashMap<String, Job>()
    private var icon: TrayIcon? = null
    private var last: LocalNotification? = null

    private val supported get() = runCatching { SystemTray.isSupported() }.getOrDefault(false)

    override suspend fun permission() = if (supported) "granted" else "denied"
    override suspend fun request() = permission()

    override suspend fun schedule(notification: LocalNotification) {
        if (!supported) return
        val wait = (notification.at ?: 0L) - System.currentTimeMillis()
        synchronized(waiting) { waiting.remove(notification.id)?.cancel() }
        val job = scope.launch {
            if (wait > 0) delay(wait)
            show(notification)
        }
        synchronized(waiting) { waiting[notification.id] = job }
    }

    override suspend fun cancel(id: String) {
        synchronized(waiting) { waiting.remove(id)?.cancel() }
    }

    private fun show(notification: LocalNotification) = runCatching {
        val tray = icon ?: TrayIcon(BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB), "Conjure").also { made ->
            made.isImageAutoSize = true
            made.addActionListener { last?.let { PushInbox.opened(it.payload()) } }
            SystemTray.getSystemTray().add(made)
            icon = made
        }
        last = notification
        tray.displayMessage(notification.title.orEmpty(), notification.body.orEmpty(), TrayIcon.MessageType.INFO)
    }
}

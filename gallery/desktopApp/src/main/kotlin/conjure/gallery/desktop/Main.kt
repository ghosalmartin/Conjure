package conjure.gallery.desktop

import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import conjure.Back
import conjure.FakePayments
import conjure.LinkSource
import conjure.SystemLinks
import conjure.gallery.GalleryApp

/**
 * The gallery in a desktop window, laid out as content says desktops are, with the inspector unless run with
 * -Dconjure.debug=false. Escape goes back through the screens content has pushed. A link given as an argument,
 * `conjure://colour/pink`, is opened once navigation is ready.
 * Desktop has no payments, so a payment fails, unless run with -Dconjure.payments=fake, when each succeeds with a
 * fake token.
 */
fun main(args: Array<String>) = application {
    remember { args.filter { "://" in it }.forEach { SystemLinks.deliver(it, LinkSource.EXTERNAL) } }
    val back = remember { arrayOfNulls<Back>(1) }
    Window(
        onCloseRequest = ::exitApplication,
        title = "Conjure",
        state = rememberWindowState(width = 1100.dp, height = 760.dp),
        onPreviewKeyEvent = { event ->
            val now = back[0]
            if (event.key == Key.Escape && event.type == KeyEventType.KeyDown && now != null && now.possible) {
                now.go()
                true
            } else false
        },
    ) {
        GalleryApp("desktop", debug = System.getProperty("conjure.debug") != "false", device = mapOf("os" to "${System.getProperty("os.name")} ${System.getProperty("os.version")}", "locale" to java.util.Locale.getDefault().toLanguageTag(), "appVersion" to "0.1.0"), payments = if (System.getProperty("conjure.payments") == "fake") FakePayments() else null) { now -> SideEffect { back[0] = now } }
    }
}

package conjure.gallery.android

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import conjure.gallery.DebugPushes
import conjure.useFilesOf
import conjure.gallery.GalleryApp
import java.io.File

/**
 * The gallery for Android, with the inspector in debuggable builds only. Those builds also take content pushes, as
 * new content would arrive: a JSON file of routes and values, pushed to the app's files and announced with
 * `adb shell am broadcast -a conjure.gallery.PUSH --es file content.json`. The system back goes back through the
 * screens content has pushed, and from the first one leaves the app.
 */
class MainActivity : ComponentActivity() {
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val name = intent.getStringExtra("file") ?: return
            val file = File(getExternalFilesDir(null), name)
            if (file.exists()) DebugPushes.pushes.tryEmit(file.readText())
        }
    }
    private var listening = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Where the gallery keeps what content asks to persist.
        useFilesOf(this)
        val debug = applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        if (debug) {
            val filter = IntentFilter("conjure.gallery.PUSH")
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED) else @Suppress("UnspecifiedRegisterReceiverFlag") registerReceiver(receiver, filter)
            listening = true
        }
        // Back goes back through content's screens while there are any, and otherwise leaves the app, as usual.
        val device = mapOf(
            "os" to "Android ${Build.VERSION.RELEASE}",
            "api" to Build.VERSION.SDK_INT,
            "model" to "${Build.MANUFACTURER} ${Build.MODEL}",
            "appVersion" to packageManager.getPackageInfo(packageName, 0).versionName,
            "locale" to resources.configuration.locales[0].toLanguageTag(),
            "screenWidth" to resources.configuration.screenWidthDp,
            "screenHeight" to resources.configuration.screenHeightDp,
            "fontScale" to resources.configuration.fontScale,
            "darkMode" to ((resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES),
        )
        setContent { GalleryApp("android", debug, device) { back -> BackHandler(back.possible, back.go) } }
    }

    override fun onDestroy() {
        if (listening) unregisterReceiver(receiver)
        super.onDestroy()
    }
}

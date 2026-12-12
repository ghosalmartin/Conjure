package conjure

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Where [fileStorage] keeps files on Android: set it to the app's files directory, with [useFilesOf], at start. */
public object AndroidFiles {
    internal var directory: File? = null
}

/** Keeps [fileStorage]'s files in [context]'s own files directory. */
public fun useFilesOf(context: Context) {
    AndroidFiles.directory = context.filesDir
}

public actual fun fileStorage(name: String): Storage = directoryStorage(name) { AndroidFiles.directory ?: error("Call useFilesOf(context) before fileStorage on Android") }

/** A [Storage] in the file called [name] in [context]'s own files directory, needing nothing set up first. */
public fun fileStorage(context: Context, name: String): Storage {
    val directory = context.applicationContext.filesDir
    return directoryStorage(name) { directory }
}

private fun directoryStorage(name: String, directory: () -> File): Storage = object : Storage {
    private val file get() = File(directory(), name)

    override suspend fun read(): String? = withContext(Dispatchers.IO) { file.takeIf { it.exists() }?.readText() }

    override suspend fun write(text: String): Unit = withContext(Dispatchers.IO) {
        val target = file
        val temporary = File(target.parentFile, target.name + ".tmp")
        temporary.writeText(text)
        if (!temporary.renameTo(target)) { target.delete(); temporary.renameTo(target) }
    }
}

package conjure

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Where [fileStorage] keeps files on Android: set it to the app's files directory, with [useFilesOf], at start. */
public object AndroidFiles {
    internal var directory: File? = null
    internal var caches: File? = null
}

/** Keeps [fileStorage]'s files in [context]'s own files directory. */
public fun useFilesOf(context: Context) {
    AndroidFiles.directory = context.filesDir
    AndroidFiles.caches = context.cacheDir
}

public actual fun httpCacheStore(name: String): HttpCacheStore =
    DirectoryCacheStore { File(AndroidFiles.caches ?: error("Call useFilesOf(context) before httpCacheStore on Android"), name) }

/** An [HttpCacheStore] in the directory called [name] in [context]'s cache directory, needing nothing set up first. */
public fun httpCacheStore(context: Context, name: String = "http"): HttpCacheStore {
    val caches = context.applicationContext.cacheDir
    return DirectoryCacheStore { File(caches, name) }
}

/** An [HttpCacheStore] of files in a directory, each written through a temporary file. */
internal class DirectoryCacheStore(private val directory: () -> File) : HttpCacheStore {
    override suspend fun read(key: String): String? = withContext(Dispatchers.IO) { File(directory(), key).takeIf { it.exists() }?.readText() }

    override suspend fun write(key: String, text: String?): Unit = withContext(Dispatchers.IO) {
        val dir = directory().apply { mkdirs() }
        val target = File(dir, key)
        if (text == null) { target.delete(); return@withContext }
        val temporary = File(dir, "$key.tmp")
        temporary.writeText(text)
        if (!temporary.renameTo(target)) { target.delete(); temporary.renameTo(target) }
    }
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

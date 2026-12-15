package conjure

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSCachesDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.NSUserDomainMask
import platform.Foundation.create
import platform.Foundation.stringWithContentsOfFile
import platform.Foundation.writeToFile

/** On iOS, a file in the app's Application Support directory. */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
public actual fun fileStorage(name: String): Storage = object : Storage {
    private val path: String by lazy {
        val directory = NSSearchPathForDirectoriesInDomains(NSApplicationSupportDirectory, NSUserDomainMask, true).first() as String
        NSFileManager.defaultManager.createDirectoryAtPath(directory, true, null, null)
        "$directory/$name"
    }

    override suspend fun read(): String? = NSString.stringWithContentsOfFile(path, NSUTF8StringEncoding, null)

    override suspend fun write(text: String) {
        val written = NSString.create(string = text).writeToFile(path, atomically = true, encoding = NSUTF8StringEncoding, error = null)
        check(written) { "Couldn't write $path" }
    }
}

/** On iOS, files in a directory called [name] in the app's Caches. */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
public actual fun httpCacheStore(name: String): HttpCacheStore = object : HttpCacheStore {
    private val directory: String by lazy {
        val caches = NSSearchPathForDirectoriesInDomains(NSCachesDirectory, NSUserDomainMask, true).first() as String
        "$caches/$name".also { NSFileManager.defaultManager.createDirectoryAtPath(it, true, null, null) }
    }

    override suspend fun read(key: String): String? = NSString.stringWithContentsOfFile("$directory/$key", NSUTF8StringEncoding, null)

    override suspend fun write(key: String, text: String?) {
        val path = "$directory/$key"
        if (text == null) { NSFileManager.defaultManager.removeItemAtPath(path, null); return }
        NSString.create(string = text).writeToFile(path, atomically = true, encoding = NSUTF8StringEncoding, error = null)
    }
}

package conjure

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** On desktop, a file in ~/.conjure. */
public actual fun fileStorage(name: String): Storage = FileStorage(File(File(System.getProperty("user.home"), ".conjure"), name))

/** A [Storage] in [file], written whole each time, through a temporary file so a crash never leaves half of it. */
public class FileStorage(private val file: File) : Storage {
    override suspend fun read(): String? = withContext(Dispatchers.IO) { if (file.exists()) file.readText() else null }

    override suspend fun write(text: String): Unit = withContext(Dispatchers.IO) {
        file.parentFile?.mkdirs()
        val temporary = File(file.parentFile, file.name + ".tmp")
        temporary.writeText(text)
        if (!temporary.renameTo(file)) { file.delete(); temporary.renameTo(file) }
    }
}

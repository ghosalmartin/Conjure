package conjure

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class FileKeyCipherTest {
    private val directory = Files.createTempDirectory("conjure-keys").toFile().apply { deleteOnExit() }

    @Test
    fun `sealed bytes open with the same key, kept in its file, and differ each time`() = runTest {
        val keyFile = File(directory, "test.key")
        val cipher = FileKeyCipher(keyFile)
        val plain = "a token".encodeToByteArray()
        val first = cipher.seal(plain)
        val second = cipher.seal(plain)
        assertFalse(first.contentEquals(second), "a fresh IV each time")
        assertContentEquals(plain, cipher.open(first))
        assertEquals(32, keyFile.readBytes().size)
        assertContentEquals(plain, FileKeyCipher(keyFile).open(second), "the key is read back from its file")
        if (Files.getFileStore(keyFile.toPath()).supportsFileAttributeView("posix")) {
            assertEquals("rw-------", java.nio.file.attribute.PosixFilePermissions.toString(Files.getPosixFilePermissions(keyFile.toPath())))
        }
    }

    @Test
    fun `changed bytes, or another key, don't open`() = runTest {
        val cipher = FileKeyCipher(File(directory, "one.key"))
        val sealed = cipher.seal("kept".encodeToByteArray())
        val changed = sealed.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }
        assertFailsWith<Exception> { cipher.open(changed) }
        assertFailsWith<Exception> { FileKeyCipher(File(directory, "two.key")).open(sealed) }
        assertFailsWith<IllegalArgumentException> { cipher.open(ByteArray(4)) }
    }

    @Test
    fun `an encrypted file storage keeps nothing readable on disk`() = runTest {
        val file = File(directory, "app.json")
        val storage = FileStorage(file).encrypted(FileKeyCipher(File(directory, "app.key")))
        storage.write("""{"account": {"token": "secret"}}""")
        assertTrue(file.readText().startsWith("conjure-sealed:1:"))
        assertFalse("secret" in file.readText())
        assertEquals("""{"account": {"token": "secret"}}""", storage.read())
    }
}

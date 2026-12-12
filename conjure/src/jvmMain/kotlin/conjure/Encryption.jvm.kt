package conjure

import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** On desktop, AES-256-GCM with its key in `~/.conjure/<name>.key`. */
public actual fun platformCipher(name: String): StorageCipher = FileKeyCipher(File(File(System.getProperty("user.home"), ".conjure"), "$name.key"))

/**
 * AES-256-GCM with its key in [keyFile], made the first time and readable only by its owner where the file system
 * says who may read. A desktop has no key store every platform shares, so this keeps what's stored from being read
 * by other users and from being read off a copy of the file alone, not from the user's own programs.
 */
public class FileKeyCipher(private val keyFile: File) : StorageCipher {
    private val random = SecureRandom()

    override suspend fun seal(plain: ByteArray): ByteArray = withContext(Dispatchers.IO) {
        val iv = ByteArray(IV).also(random::nextBytes)
        val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, iv)) }
        iv + cipher.doFinal(plain)
    }

    override suspend fun open(sealed: ByteArray): ByteArray = withContext(Dispatchers.IO) {
        require(sealed.size > IV) { "Too short to have been sealed" }
        val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, sealed, 0, IV)) }
        cipher.doFinal(sealed, IV, sealed.size - IV)
    }

    private fun key(): SecretKeySpec = synchronized(this) {
        val bytes = if (keyFile.exists()) keyFile.readBytes() else ByteArray(32).also { made ->
            random.nextBytes(made)
            keyFile.parentFile?.mkdirs()
            keyFile.writeBytes(made)
            runCatching { Files.setPosixFilePermissions(keyFile.toPath(), PosixFilePermissions.fromString("rw-------")) }
        }
        require(bytes.size == 32) { "Expected a 256-bit key in $keyFile" }
        SecretKeySpec(bytes, "AES")
    }

    private companion object {
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV = 12
        const val TAG_BITS = 128
    }
}

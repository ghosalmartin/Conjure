package conjure

import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/**
 * Seals and opens bytes with a key the platform keeps: [platformCipher] gives each platform's, and [encrypted] uses one
 * to keep a [Storage] encrypted. [open] fails if the bytes were changed or sealed with another key.
 */
public interface StorageCipher {
    public suspend fun seal(plain: ByteArray): ByteArray
    public suspend fun open(sealed: ByteArray): ByteArray
}

/**
 * The platform's cipher, its key made the first time and kept where the platform keeps keys, under [name]:
 *
 * - Android: AES-256-GCM, the key in the Android Keystore, which never lets it out;
 * - iOS: ECIES with AES-GCM, the key in the Keychain, on this device only and readable once it has been unlocked;
 * - desktop: AES-256-GCM, the key in `~/.conjure/<name>.key`, readable only by its owner, for want of a key store.
 */
public expect fun platformCipher(name: String = "conjure"): StorageCipher

/**
 * This storage with what it holds sealed by [cipher]: the text is encrypted before it's written and opened as it's
 * read. What was kept before, as plain text, is read as it is and sealed there and then, so it doesn't wait for the
 * next change to leave the disk readable, unless [readPlain] is false, when it reads as nothing. What can't be opened, because its key has gone, as when a backup is restored to another device
 * or the app is installed again, reads as nothing, so the app starts afresh rather than failing.
 */
public fun Storage.encrypted(cipher: StorageCipher = platformCipher(), readPlain: Boolean = true): Storage = EncryptedStorage(this, cipher, readPlain)

@OptIn(ExperimentalEncodingApi::class)
internal class EncryptedStorage(private val storage: Storage, private val cipher: StorageCipher, private val readPlain: Boolean) : Storage {
    override suspend fun read(): String? {
        val text = storage.read() ?: return null
        if (!text.startsWith(SEALED)) {
            if (!readPlain) return null
            runCatching { write(text) }
            return text
        }
        return runCatching { cipher.open(Base64.decode(text.substring(SEALED.length))).decodeToString() }.getOrNull()
    }

    override suspend fun write(text: String) {
        storage.write(SEALED + Base64.encode(cipher.seal(text.encodeToByteArray())))
    }

    companion object {
        /** What sealed text starts with, and the version of how it was sealed. */
        const val SEALED = "conjure-sealed:1:"
    }
}

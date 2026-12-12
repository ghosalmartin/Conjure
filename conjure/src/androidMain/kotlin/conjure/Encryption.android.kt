package conjure

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** On Android, AES-256-GCM with its key in the Android Keystore. */
public actual fun platformCipher(name: String): StorageCipher = KeystoreCipher("conjure.$name")

/** AES-256-GCM, the key made in the Android Keystore under [alias] and never out of it; sealed is the IV, then the rest. */
public class KeystoreCipher(private val alias: String) : StorageCipher {
    override suspend fun seal(plain: ByteArray): ByteArray = withContext(Dispatchers.Default) {
        val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key()) }
        cipher.iv + cipher.doFinal(plain)
    }

    override suspend fun open(sealed: ByteArray): ByteArray = withContext(Dispatchers.Default) {
        require(sealed.size > IV) { "Too short to have been sealed" }
        val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, sealed, 0, IV)) }
        cipher.doFinal(sealed, IV, sealed.size - IV)
    }

    private fun key(): SecretKey = synchronized(KeystoreCipher::class) {
        val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (store.getKey(alias, null) as? SecretKey) ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).run {
            init(
                KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
            generateKey()
        }
    }

    private companion object {
        const val KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV = 12
        const val TAG_BITS = 128
    }
}

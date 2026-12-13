package conjure

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.CoreFoundation.CFDataCreate
import platform.CoreFoundation.CFDataGetBytePtr
import platform.CoreFoundation.CFDataGetLength
import platform.CoreFoundation.CFDataRef
import platform.CoreFoundation.CFDictionaryAddValue
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFErrorRefVar
import platform.CoreFoundation.CFMutableDictionaryRef
import platform.CoreFoundation.CFNumberCreate
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFTypeRefVar
import platform.CoreFoundation.kCFBooleanTrue
import platform.CoreFoundation.kCFNumberIntType
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.Security.SecItemCopyMatching
import platform.Security.SecKeyCopyPublicKey
import platform.Security.SecKeyCreateDecryptedData
import platform.Security.SecKeyCreateEncryptedData
import platform.Security.SecKeyCreateRandomKey
import platform.Security.SecKeyRef
import platform.Security.errSecItemNotFound
import platform.Security.errSecSuccess
import platform.Security.kSecAttrAccessible
import platform.Security.kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
import platform.Security.kSecAttrApplicationTag
import platform.Security.kSecAttrIsPermanent
import platform.Security.kSecAttrKeySizeInBits
import platform.Security.kSecAttrKeyType
import platform.Security.kSecAttrKeyTypeECSECPrimeRandom
import platform.Security.kSecClass
import platform.Security.kSecClassKey
import platform.Security.kSecKeyAlgorithmECIESEncryptionCofactorVariableIVX963SHA256AESGCM
import platform.Security.kSecPrivateKeyAttrs
import platform.Security.kSecReturnRef
import platform.Foundation.CFBridgingRelease
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** On iOS, ECIES with AES-GCM, its key in the Keychain. */
public actual fun platformCipher(name: String): StorageCipher = KeychainCipher("conjure.$name")

/**
 * ECIES with AES-GCM, as the Security framework does it, with a P-256 key made in the Keychain under [tag]: kept on
 * this device only, readable once it has been unlocked after starting, and never in a backup.
 */
@OptIn(ExperimentalForeignApi::class)
public class KeychainCipher(private val tag: String) : StorageCipher {
    private val algorithm = kSecKeyAlgorithmECIESEncryptionCofactorVariableIVX963SHA256AESGCM

    override suspend fun seal(plain: ByteArray): ByteArray {
        val private = key()
        val public = SecKeyCopyPublicKey(private) ?: error("The key has no public key")
        try {
            return crypt(plain) { data, error -> SecKeyCreateEncryptedData(public, algorithm, data, error) }
        } finally {
            CFRelease(public)
            CFRelease(private)
        }
    }

    override suspend fun open(sealed: ByteArray): ByteArray {
        val private = key()
        try {
            return crypt(sealed) { data, error -> SecKeyCreateDecryptedData(private, algorithm, data, error) }
        } finally {
            CFRelease(private)
        }
    }

    private fun crypt(input: ByteArray, operation: (CFDataRef?, kotlinx.cinterop.CPointer<CFErrorRefVar>) -> CFDataRef?): ByteArray = memScoped {
        val data = input.toCFData()
        val error = alloc<CFErrorRefVar>()
        val output = operation(data, error.ptr)
        CFRelease(data)
        if (output == null) {
            val reason = error.value?.let { CFBridgingRelease(it)?.toString() } ?: "unknown"
            error("The Keychain couldn't do it: $reason")
        }
        output.toByteArray().also { CFRelease(output) }
    }

    private val making = Mutex()

    /** The key, found in the Keychain or made there the first time, one caller at a time so it's made once. */
    private suspend fun key(): SecKeyRef = making.withLock { findOrMake() }

    private fun findOrMake(): SecKeyRef = memScoped {
        val tagData = tag.encodeToByteArray().toCFData()
        val query = dictionary().apply {
            CFDictionaryAddValue(this, kSecClass, kSecClassKey)
            CFDictionaryAddValue(this, kSecAttrApplicationTag, tagData)
            CFDictionaryAddValue(this, kSecAttrKeyType, kSecAttrKeyTypeECSECPrimeRandom)
            CFDictionaryAddValue(this, kSecReturnRef, kCFBooleanTrue)
        }
        val found = alloc<CFTypeRefVar>()
        val status = SecItemCopyMatching(query, found.ptr)
        CFRelease(query)
        if (status == errSecSuccess && found.value != null) {
            CFRelease(tagData)
            return@memScoped found.value!!.reinterpret()
        }
        // Only a key that isn't there is made; one that can't be read now, as before the device is first unlocked,
        // is still there, and replacing it would lose what it sealed.
        if (status != errSecItemNotFound) {
            CFRelease(tagData)
            error("The key $tag can't be read now: $status")
        }
        val bits = alloc<kotlinx.cinterop.IntVar>().apply { value = 256 }
        val size = CFNumberCreate(null, kCFNumberIntType, bits.ptr)
        val privateAttributes = dictionary().apply {
            CFDictionaryAddValue(this, kSecAttrIsPermanent, kCFBooleanTrue)
            CFDictionaryAddValue(this, kSecAttrApplicationTag, tagData)
            CFDictionaryAddValue(this, kSecAttrAccessible, kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly)
        }
        val attributes = dictionary().apply {
            CFDictionaryAddValue(this, kSecAttrKeyType, kSecAttrKeyTypeECSECPrimeRandom)
            CFDictionaryAddValue(this, kSecAttrKeySizeInBits, size)
            CFDictionaryAddValue(this, kSecPrivateKeyAttrs, privateAttributes)
        }
        val error = alloc<CFErrorRefVar>()
        val made = SecKeyCreateRandomKey(attributes, error.ptr)
        CFRelease(attributes)
        CFRelease(privateAttributes)
        CFRelease(size)
        CFRelease(tagData)
        made ?: error("The Keychain couldn't make a key: ${error.value?.let { CFBridgingRelease(it)?.toString() } ?: "unknown"}")
    }

    private fun dictionary(): CFMutableDictionaryRef? = CFDictionaryCreateMutable(null, 0, kCFTypeDictionaryKeyCallBacks.ptr, kCFTypeDictionaryValueCallBacks.ptr)
}

@OptIn(ExperimentalForeignApi::class)
private fun ByteArray.toCFData(): CFDataRef? =
    if (isEmpty()) CFDataCreate(null, null, 0) else usePinned { CFDataCreate(null, it.addressOf(0).reinterpret(), size.convert()) }

@OptIn(ExperimentalForeignApi::class)
private fun CFDataRef.toByteArray(): ByteArray {
    val length = CFDataGetLength(this).toInt()
    return if (length == 0) ByteArray(0) else CFDataGetBytePtr(this)!!.readBytes(length)
}

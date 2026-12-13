package conjure

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class EncryptionTest {
    private class Memory(var text: String? = null) : Storage {
        override suspend fun read(): String? = text
        override suspend fun write(text: String) { this.text = text }
    }

    /** Reversible, and fails on anything it didn't seal, as an authenticated cipher does. */
    private class Flip(private val key: Byte = 0x5A) : StorageCipher {
        override suspend fun seal(plain: ByteArray): ByteArray = byteArrayOf(key) + plain.map { (it.toInt() xor key.toInt()).toByte() }
        override suspend fun open(sealed: ByteArray): ByteArray {
            require(sealed.firstOrNull() == key) { "Sealed with another key" }
            return sealed.drop(1).map { (it.toInt() xor key.toInt()).toByte() }.toByteArray()
        }
    }

    @Test
    fun `what's written is sealed and reads back as it was`() = runTest {
        val disk = Memory()
        val storage = disk.encrypted(Flip())
        storage.write("""{"account": {"token": "secret"}}""")
        assertTrue(disk.text!!.startsWith("conjure-sealed:1:"))
        assertFalse("secret" in disk.text!!)
        assertEquals("""{"account": {"token": "secret"}}""", storage.read())
    }

    @Test
    fun `plain text kept before is read and sealed at once, unless plain text isn't read`() = runTest {
        val disk = Memory("""{"session": 1}""")
        val storage = disk.encrypted(Flip())
        assertEquals("""{"session": 1}""", storage.read())
        assertTrue(disk.text!!.startsWith("conjure-sealed:"))
        assertEquals("""{"session": 1}""", storage.read())
        assertNull(Memory("""{"session": 1}""").encrypted(Flip(), readPlain = false).read())
    }

    @Test
    fun `what can't be opened reads as nothing`() = runTest {
        val disk = Memory()
        disk.encrypted(Flip(0x11)).write("kept")
        assertNull(disk.encrypted(Flip(0x22)).read(), "another key")
        disk.text = "conjure-sealed:1:not base64!"
        assertNull(disk.encrypted(Flip()).read(), "not what was written")
        assertNull(Memory().encrypted(Flip()).read(), "nothing kept")
    }

    @Test
    fun `what can't be opened for a while is never written over`() = runTest {
        val disk = Memory()
        var locked = false
        val cipher = object : StorageCipher {
            val flip = Flip()
            override suspend fun seal(plain: ByteArray) = flip.seal(plain)
            override suspend fun open(sealed: ByteArray): ByteArray {
                check(!locked) { "Not unlocked yet" }
                return flip.open(sealed)
            }
        }
        disk.encrypted(cipher).write("kept")
        locked = true
        val storage = disk.encrypted(cipher)
        assertNull(storage.read())
        locked = false

        assertTrue(runCatching { storage.write("afresh") }.isFailure)
        assertEquals("kept", disk.encrypted(cipher).read())
    }

    @Test
    fun `what can't ever be opened is written over`() = runTest {
        val disk = Memory()
        disk.encrypted(Flip(0x11)).write("kept")
        val storage = disk.encrypted(Flip(0x22))
        assertNull(storage.read())
        storage.write("afresh")
        assertEquals("afresh", storage.read())
    }
}

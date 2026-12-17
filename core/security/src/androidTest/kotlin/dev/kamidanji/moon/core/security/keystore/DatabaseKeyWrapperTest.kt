package dev.kamidanji.moon.core.security.keystore

import dev.kamidanji.moon.core.security.pure.WrapPurpose
import dev.kamidanji.moon.core.security.pure.WrappedKeyBlob
import java.security.SecureRandom
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class DatabaseKeyWrapperTest {
    @get:Rule internal val env = KeystoreTestRule()
    private val wrapper = DatabaseKeyWrapper()
    private val generator = DatabaseKeyGenerator()

    @Before fun createKeys() {
        env.keys.createPinWrapKey()
        env.otherKeys.createPinWrapKey()
    }

    // ---- key generation ----
    @Test fun generatedKeysAreRandom256Bit() {
        val keys = List(50) { generator.generate() }
        keys.forEach { assertEquals(32, it.size); assertFalse(it.all { b -> b == 0.toByte() }) }
        assertEquals("keys must all differ", 50, keys.map { it.toList() }.toSet().size)
        // crude uniformity sanity: across 50*32 bytes, expect a wide spread of distinct byte values
        assertTrue(keys.flatMap { it.toList() }.toSet().size > 200)
    }

    // ---- wrapping / unwrapping ----
    @Test fun wrapThenUnwrapReturnsTheSameKey() {
        val db = generator.generate()
        val blob = wrapper.wrap(env.keys.pinWrapKey(), db, WrapPurpose.Pin)
        assertArrayEquals(db, wrapper.unwrap(env.keys.pinWrapKey(), blob, WrapPurpose.Pin))
    }

    @Test fun blobSurvivesEncodeAndDecode() {
        val db = generator.generate()
        val stored = wrapper.wrap(env.keys.pinWrapKey(), db, WrapPurpose.Pin).encode()
        val loaded = WrappedKeyBlob.decode(stored)
        assertArrayEquals(db, wrapper.unwrap(env.keys.pinWrapKey(), loaded, WrapPurpose.Pin))
    }

    @Test fun wrappingTwiceGivesDifferentIvAndCiphertext() {
        val db = generator.generate()
        val a = wrapper.wrap(env.keys.pinWrapKey(), db, WrapPurpose.Pin)
        val b = wrapper.wrap(env.keys.pinWrapKey(), db, WrapPurpose.Pin)
        assertFalse(a.iv.contentEquals(b.iv))
        assertFalse(a.ciphertext.contentEquals(b.ciphertext))
        assertEquals(12, a.iv.size)
        assertEquals(48, a.ciphertext.size) // 32-byte key + 16-byte GCM tag
    }

    @Test fun ciphertextDoesNotContainThePlaintextKey() {
        val db = generator.generate()
        val enc = wrapper.wrap(env.keys.pinWrapKey(), db, WrapPurpose.Pin).encode()
        val hay = String(enc, Charsets.ISO_8859_1)
        assertFalse(hay.contains(String(db, Charsets.ISO_8859_1)))
    }

    @Test fun everySingleByteTamperingIsDetected() {
        val db = generator.generate()
        val blob = wrapper.wrap(env.keys.pinWrapKey(), db, WrapPurpose.Pin)
        for (i in blob.ciphertext.indices) {
            val bad = WrappedKeyBlob(blob.purpose, blob.iv, blob.ciphertext.copyOf().also { it[i] = (it[i].toInt() xor 1).toByte() })
            assertThrows("ciphertext byte $i", UnwrapFailedException::class.java) { wrapper.unwrap(env.keys.pinWrapKey(), bad, WrapPurpose.Pin) }
        }
        for (i in blob.iv.indices) {
            val bad = WrappedKeyBlob(blob.purpose, blob.iv.copyOf().also { it[i] = (it[i].toInt() xor 1).toByte() }, blob.ciphertext)
            assertThrows("iv byte $i", UnwrapFailedException::class.java) { wrapper.unwrap(env.keys.pinWrapKey(), bad, WrapPurpose.Pin) }
        }
    }

    @Test fun truncatedCiphertextIsRejected() {
        val blob = wrapper.wrap(env.keys.pinWrapKey(), generator.generate(), WrapPurpose.Pin)
        val bad = WrappedKeyBlob(blob.purpose, blob.iv, blob.ciphertext.copyOf(blob.ciphertext.size - 1))
        assertThrows(UnwrapFailedException::class.java) { wrapper.unwrap(env.keys.pinWrapKey(), bad, WrapPurpose.Pin) }
    }

    @Test fun wrongKeyIsRejected() {
        val blob = wrapper.wrap(env.keys.pinWrapKey(), generator.generate(), WrapPurpose.Pin)
        assertThrows(UnwrapFailedException::class.java) { wrapper.unwrap(env.otherKeys.pinWrapKey(), blob, WrapPurpose.Pin) }
    }

    @Test fun purposeCannotBeSwapped() {
        val pin = wrapper.wrap(env.keys.pinWrapKey(), generator.generate(), WrapPurpose.Pin)
        // 1. Asking for a different purpose than the blob declares.
        assertThrows(UnwrapFailedException::class.java) { wrapper.unwrap(env.keys.pinWrapKey(), pin, WrapPurpose.Biometric) }
        // 2. Relabelling the blob: the GCM associated data no longer matches.
        val relabelled = WrappedKeyBlob(WrapPurpose.Biometric, pin.iv, pin.ciphertext)
        assertThrows(UnwrapFailedException::class.java) { wrapper.unwrap(env.keys.pinWrapKey(), relabelled, WrapPurpose.Biometric) }
    }

    @Test fun deletedKeyMeansKeyMissingNotARegeneratedKey() {
        val blob = wrapper.wrap(env.keys.pinWrapKey(), generator.generate(), WrapPurpose.Pin)
        env.keys.delete(env.aliases.pinWrap)
        assertThrows(KeyMissingException::class.java) { wrapper.unwrap(env.keys.pinWrapKey(), blob, WrapPurpose.Pin) }
        assertFalse("the key must not have been recreated", env.keys.contains(env.aliases.pinWrap))
    }

    @Test fun recreatedKeyCannotUnwrapAnOldBlob() {
        val blob = wrapper.wrap(env.keys.pinWrapKey(), generator.generate(), WrapPurpose.Pin)
        env.keys.delete(env.aliases.pinWrap)
        env.keys.createPinWrapKey() // an explicit reset creates a fresh key...
        assertThrows(UnwrapFailedException::class.java) { wrapper.unwrap(env.keys.pinWrapKey(), blob, WrapPurpose.Pin) } // ...which cannot read old data
    }

    @Test fun manyRoundTripsWithRandomKeys() {
        val rnd = SecureRandom()
        repeat(25) {
            val db = ByteArray(32).also(rnd::nextBytes)
            val blob = WrappedKeyBlob.decode(wrapper.wrap(env.keys.pinWrapKey(), db, WrapPurpose.Pin).encode())
            assertArrayEquals(db, wrapper.unwrap(env.keys.pinWrapKey(), blob, WrapPurpose.Pin))
            assertNotEquals(0, blob.ciphertext.size)
        }
    }
}

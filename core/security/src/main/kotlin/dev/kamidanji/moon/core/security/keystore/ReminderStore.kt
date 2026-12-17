package dev.kamidanji.moon.core.security.keystore

import android.content.Context
import dev.kamidanji.moon.core.common.ReminderRecord
import dev.kamidanji.moon.core.security.SecurityConfig
import dev.kamidanji.moon.core.security.pure.BlobFormatException
import dev.kamidanji.moon.core.security.pure.ReminderCodec
import java.io.IOException
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec

/**
 * Stores the reminder settings and the small state an alarm needs, **encrypted**, because that state holds dates
 * derived from the user's cycle and must be readable while Moon is locked (an alarm can fire at any time).
 *
 * The record is sealed with AES-256-GCM under the same Keystore key that wraps the database key for the PIN path
 * (no user authentication is bound to it, so it works while locked). The purpose is bound as associated data, so
 * the file cannot be swapped for another record. A file copied off the phone cannot be read without that key.
 *
 * Reading never throws for a missing, foreign, damaged or unreadable record: it returns null and the caller uses
 * defaults (reminders off). Erase-and-reset deletes the file with the other records and the key with the others.
 *
 * File layout: `'M' 'E' | version u8 | iv (12) | ciphertext+tag`.
 */
class ReminderStore internal constructor(private val store: SecureFileStore, private val keys: KeystoreKeys) {
    constructor(context: Context, config: SecurityConfig = SecurityConfig()) : this(config.createStore(context), KeystoreKeys(config.aliases()))

    /** The stored record, or null if there is none or it cannot be read. */
    fun read(): ReminderRecord? = try {
        val bytes = store.read(StoreFile.Reminders) ?: return null
        val plain = open(bytes)
        try {
            ReminderCodec.decode(plain)
        } finally {
            plain.fill(0)
        }
    } catch (_: IOException) {
        null
    } catch (_: BlobFormatException) {
        null
    } catch (_: KeystoreException) {
        null
    } catch (_: GeneralSecurityException) {
        null
    }

    /** @throws IOException if the file cannot be written, or the Keystore key is not available. */
    fun write(record: ReminderRecord) {
        val plain = ReminderCodec.encode(record)
        try {
            store.write(StoreFile.Reminders, seal(plain))
        } catch (e: KeystoreException) {
            throw IOException("reminder record cannot be sealed", e)
        } catch (e: GeneralSecurityException) {
            throw IOException("reminder record cannot be sealed", e)
        } finally {
            plain.fill(0)
        }
    }

    fun clear() = store.delete(StoreFile.Reminders)

    private fun seal(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, keys.pinWrapKey()) }
        cipher.updateAAD(AAD)
        val ciphertext = cipher.doFinal(plain)
        val iv = cipher.iv
        return ByteBuffer.allocate(3 + iv.size + ciphertext.size).put('M'.code.toByte()).put('E'.code.toByte()).put(VERSION.toByte())
            .put(iv).put(ciphertext).array()
    }

    private fun open(bytes: ByteArray): ByteArray {
        if (bytes.size < 3 + IV_LENGTH + TAG_BYTES + 1 || bytes[0] != 'M'.code.toByte() || bytes[1] != 'E'.code.toByte() || bytes[2].toInt() != VERSION) {
            throw BlobFormatException("bad reminder file")
        }
        val iv = bytes.copyOfRange(3, 3 + IV_LENGTH)
        val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.DECRYPT_MODE, keys.pinWrapKey(), GCMParameterSpec(TAG_BYTES * 8, iv)) }
        cipher.updateAAD(AAD)
        return cipher.doFinal(bytes, 3 + IV_LENGTH, bytes.size - 3 - IV_LENGTH)
    }

    private companion object {
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val VERSION = 1
        const val IV_LENGTH = 12
        const val TAG_BYTES = 16
        val AAD = "moon.reminders.v1".toByteArray(Charsets.US_ASCII)
    }
}

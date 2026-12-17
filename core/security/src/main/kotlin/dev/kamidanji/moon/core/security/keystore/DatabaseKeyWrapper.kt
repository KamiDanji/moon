package dev.kamidanji.moon.core.security.keystore

import android.security.keystore.KeyPermanentlyInvalidatedException
import dev.kamidanji.moon.core.security.pure.WrapPurpose
import dev.kamidanji.moon.core.security.pure.WrappedKeyBlob
import java.security.GeneralSecurityException
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Wraps and unwraps the database key with AES-256-GCM using a Keystore key.
 *
 * The cipher is created and initialised first, then finished in a separate call. That split exists for
 * the biometric path: BiometricPrompt needs the initialised [Cipher] (as a CryptoObject) *before* the
 * user authenticates, and the key operation only becomes usable afterwards. Associated data is added
 * in the finishing call for the same reason (it is a Keystore operation and needs the authorisation).
 * The PIN path uses the one-shot [wrap] / [unwrap] helpers.
 */
internal open class DatabaseKeyWrapper {

    /** Encryption cipher; the Keystore picks the IV. */
    open fun newWrapCipher(key: SecretKey): Cipher = initCipher { it.init(Cipher.ENCRYPT_MODE, key) }

    open fun newUnwrapCipher(key: SecretKey, blob: WrappedKeyBlob): Cipher =
        initCipher { it.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, blob.iv)) }

    open fun finishWrap(cipher: Cipher, databaseKey: ByteArray, purpose: WrapPurpose): WrappedKeyBlob = try {
        cipher.updateAAD(WrappedKeyBlob.aad(purpose))
        WrappedKeyBlob(purpose, cipher.iv, cipher.doFinal(databaseKey))
    } catch (e: GeneralSecurityException) {
        throw UnwrapFailedException(e)
    }

    /** Returns the database key. The caller owns the array and must wipe it. */
    open fun finishUnwrap(cipher: Cipher, blob: WrappedKeyBlob, expected: WrapPurpose): ByteArray {
        if (blob.purpose != expected) throw UnwrapFailedException()
        return try {
            cipher.updateAAD(WrappedKeyBlob.aad(expected))
            cipher.doFinal(blob.ciphertext)
        } catch (e: GeneralSecurityException) { // includes AEADBadTagException
            throw UnwrapFailedException(e)
        }
    }

    fun wrap(key: SecretKey, databaseKey: ByteArray, purpose: WrapPurpose): WrappedKeyBlob =
        finishWrap(newWrapCipher(key), databaseKey, purpose)

    fun unwrap(key: SecretKey, blob: WrappedKeyBlob, expected: WrapPurpose): ByteArray =
        finishUnwrap(newUnwrapCipher(key, blob), blob, expected)

    private inline fun initCipher(init: (Cipher) -> Unit): Cipher = try {
        Cipher.getInstance(TRANSFORMATION).also(init)
    } catch (e: KeyPermanentlyInvalidatedException) {
        throw KeyInvalidatedException(e)
    } catch (e: GeneralSecurityException) {
        throw KeyUnusableException(e)
    }

    companion object {
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val TAG_BITS = 128
    }
}

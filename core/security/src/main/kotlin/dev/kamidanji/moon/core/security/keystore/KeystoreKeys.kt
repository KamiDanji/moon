package dev.kamidanji.moon.core.security.keystore

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.UnrecoverableKeyException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory

/** The security level Android actually reports for a key. Never assume hardware backing: read this. */
internal enum class KeySecurityLevel { Software, TrustedEnvironment, StrongBox, Unknown }

/** Names of the three Keystore keys. A different [prefix] gives an independent set (used by tests). */
internal class KeyAliases(prefix: String = "dev.kamidanji.moon") {
    val pinWrap = "$prefix.pin.wrap.v1"
    val pepper = "$prefix.pin.pepper.v1"
    val biometricWrap = "$prefix.bio.wrap.v1"
    val all get() = listOf(pinWrap, pepper, biometricWrap)
}

/**
 * Creates, finds and deletes Moon's Android Keystore keys.
 *
 * - `pinWrap`: AES-256-GCM, wraps the database key for the PIN path. No user-authentication binding,
 *   because the PIN is checked by the app, not by the Keystore.
 * - `pepper`: HMAC-SHA256, mixed into the PIN verifier so stored verifiers cannot be brute-forced off-device.
 * - `biometricWrap`: AES-256-GCM, usable only after a fresh strong biometric authentication
 *   (via BiometricPrompt + CryptoObject) and invalidated when biometrics are enrolled or removed.
 *
 * Creation never overwrites: if the alias exists, it fails. Lookup never creates: a missing key throws
 * [KeyMissingException]. Regeneration is an explicit decision made by the caller (erase-and-reset).
 * StrongBox is requested where the platform supports it and silently falls back to the TEE; use
 * [securityLevel] to find out what was really granted.
 */
internal class KeystoreKeys(
    val aliases: KeyAliases = KeyAliases(),
    private val keyStore: KeyStore = KeyStore.getInstance(PROVIDER).apply { load(null) },
) {
    fun contains(alias: String): Boolean = keyStore.containsAlias(alias)

    fun createPinWrapKey(): KeySecurityLevel = create(aliases.pinWrap, KeyProperties.KEY_ALGORITHM_AES) { alias, strongBox ->
        aesSpec(alias, strongBox).build()
    }

    fun createPepperKey(): KeySecurityLevel = create(aliases.pepper, KeyProperties.KEY_ALGORITHM_HMAC_SHA256) { alias, strongBox ->
        KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
            .applyStrongBox(strongBox)
            .build()
    }

    /**
     * @throws BiometricKeyUnavailableException if the device has no secure lock screen or no enrolled
     *   strong biometric. Android refuses to create such a key in that state.
     */
    fun createBiometricWrapKey(): KeySecurityLevel = try {
        create(aliases.biometricWrap, KeyProperties.KEY_ALGORITHM_AES) { alias, strongBox ->
            aesSpec(alias, strongBox)
                .setUserAuthenticationRequired(true)
                .apply {
                    if (Build.VERSION.SDK_INT >= 30) {
                        setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG) // authenticate for every use
                    } else {
                        @Suppress("DEPRECATION") setUserAuthenticationValidityDurationSeconds(-1)
                    }
                }
                .setInvalidatedByBiometricEnrollment(true)
                .build()
        }
    } catch (e: GeneralSecurityException) {
        throw BiometricKeyUnavailableException(e)
    } catch (e: RuntimeException) { // ProviderException / IllegalStateException from the Keystore
        throw BiometricKeyUnavailableException(e)
    }

    fun pinWrapKey(): SecretKey = load(aliases.pinWrap)
    fun pepperKey(): SecretKey = load(aliases.pepper)
    fun biometricWrapKey(): SecretKey = load(aliases.biometricWrap)

    fun delete(alias: String) {
        if (keyStore.containsAlias(alias)) keyStore.deleteEntry(alias)
    }

    fun deleteAll() = aliases.all.forEach(::delete)

    /** What Android reports for this key. On the emulator this is NOT evidence of hardware backing. */
    fun securityLevel(alias: String): KeySecurityLevel {
        val key = load(alias)
        val info = try {
            SecretKeyFactory.getInstance(key.algorithm, PROVIDER).getKeySpec(key, KeyInfo::class.java) as KeyInfo
        } catch (e: GeneralSecurityException) {
            throw KeyUnusableException(e)
        }
        return if (Build.VERSION.SDK_INT >= 31) {
            when (info.securityLevel) {
                KeyProperties.SECURITY_LEVEL_STRONGBOX -> KeySecurityLevel.StrongBox
                KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT -> KeySecurityLevel.TrustedEnvironment
                KeyProperties.SECURITY_LEVEL_SOFTWARE -> KeySecurityLevel.Software
                else -> KeySecurityLevel.Unknown
            }
        } else {
            @Suppress("DEPRECATION")
            if (info.isInsideSecureHardware) KeySecurityLevel.TrustedEnvironment else KeySecurityLevel.Software
        }
    }

    /** Key attributes as reported by the Keystore (for tests and diagnostics). */
    fun keyInfo(alias: String): KeyInfo {
        val key = load(alias)
        return try {
            SecretKeyFactory.getInstance(key.algorithm, PROVIDER).getKeySpec(key, KeyInfo::class.java) as KeyInfo
        } catch (e: GeneralSecurityException) {
            throw KeyUnusableException(e)
        }
    }

    private fun aesSpec(alias: String, strongBox: Boolean) =
        KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true) // the Keystore, not the app, picks every IV
            .applyStrongBox(strongBox)

    private fun KeyGenParameterSpec.Builder.applyStrongBox(strongBox: Boolean) = apply {
        if (strongBox && Build.VERSION.SDK_INT >= 28) setIsStrongBoxBacked(true)
    }

    private fun create(
        alias: String,
        algorithm: String,
        spec: (alias: String, strongBox: Boolean) -> KeyGenParameterSpec,
    ): KeySecurityLevel {
        check(!keyStore.containsAlias(alias)) { "keystore key already exists; refusing to overwrite" }
        fun generate(strongBox: Boolean) {
            KeyGenerator.getInstance(algorithm, PROVIDER).apply { init(spec(alias, strongBox)) }.generateKey()
        }
        if (Build.VERSION.SDK_INT >= 28) {
            try {
                generate(strongBox = true)
                return securityLevel(alias)
            } catch (_: StrongBoxUnavailableException) {
                // No StrongBox on this device: fall back to the TEE / software Keystore.
            }
        }
        generate(strongBox = false)
        return securityLevel(alias)
    }

    private fun load(alias: String): SecretKey = try {
        keyStore.getKey(alias, null) as? SecretKey ?: throw KeyMissingException(alias)
    } catch (e: KeyPermanentlyInvalidatedException) {
        throw KeyInvalidatedException(e)
    } catch (e: UnrecoverableKeyException) {
        throw KeyUnusableException(e)
    } catch (e: GeneralSecurityException) {
        throw KeyUnusableException(e)
    }

    companion object {
        const val PROVIDER = "AndroidKeyStore"
    }
}

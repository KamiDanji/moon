package dev.kamidanji.moon.core.security.keystore

import dev.kamidanji.moon.core.common.DatabaseLockedException
import dev.kamidanji.moon.core.security.BiometricAuthOutcome
import dev.kamidanji.moon.core.security.BiometricAuthorizer
import dev.kamidanji.moon.core.security.BiometricAvailability
import dev.kamidanji.moon.core.security.BiometricEnableResult
import dev.kamidanji.moon.core.security.BiometricPinResetResult
import dev.kamidanji.moon.core.security.BiometricStatus
import dev.kamidanji.moon.core.security.BiometricUnlockResult
import dev.kamidanji.moon.core.security.ProvisionResult
import dev.kamidanji.moon.core.security.SecurityState
import dev.kamidanji.moon.core.security.UnlockResult
import dev.kamidanji.moon.core.security.pure.WrappedKeyBlob
import javax.crypto.Cipher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/**
 * Biometric logic with scripted authorizers instead of a real prompt: every failure path, the independence of
 * the PIN path, invalidation handling and the one-time PIN-reset grant. The happy path through a real
 * BiometricPrompt and a real (emulated) fingerprint is in [BiometricRealPromptTest].
 *
 * The biometric Keystore key can only be created on a device with an enrolled strong biometric, so these tests
 * skip themselves elsewhere rather than pretending.
 */
class BiometricLogicTest {
    @get:Rule internal val env = KeystoreTestRule()

    private fun requireEnrolledBiometric() = assumeTrue(
        "needs an enrolled strong biometric (see docs/SECURITY.md, emulator setup)",
        androidx.biometric.BiometricManager.from(env.context)
            .canAuthenticate(androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG) ==
            androidx.biometric.BiometricManager.BIOMETRIC_SUCCESS,
    )

    private fun cancelled() = BiometricAuthorizer { BiometricAuthOutcome.Cancelled }

    /** Claims success but hands back a cipher Android never authorised, which a compromised caller could do. */
    private fun fakeSuccess() = BiometricAuthorizer { BiometricAuthOutcome.Authenticated(it) }

    private fun unlockedProcess(
        wrapper: DatabaseKeyWrapper = DatabaseKeyWrapper(),
        availability: BiometricAvailability = BiometricAvailability.Available,
    ) = runBlocking {
        val p = TestProcess(env, availability = availability, wrapper = wrapper).start()
        assertEquals(ProvisionResult.Success, p.manager.provision(pin(GOOD_PIN)))
        p
    }

    private fun assertNoBiometricMaterial() {
        assertNull("no biometric blob", env.newStore().read(StoreFile.BiometricWrappedKey))
        assertFalse("no biometric key", env.keys.contains(env.aliases.biometricWrap))
    }

    // ---------------------------------------------------------------- enabling

    @Test fun enablingRequiresAnUnlockedApp() = runBlocking<Unit> {
        requireEnrolledBiometric()
        val p = unlockedProcess()
        p.manager.lock()
        assertEquals(BiometricEnableResult.NotUnlocked, p.manager.enableBiometric(cancelled()))
        assertNoBiometricMaterial()
    }

    @Test fun enablingIsRefusedWhenNoBiometricIsAvailable() = runBlocking<Unit> {
        val p = unlockedProcess(availability = BiometricAvailability.NoneEnrolled)
        assertEquals(BiometricEnableResult.Unavailable(BiometricAvailability.NoneEnrolled), p.manager.enableBiometric(cancelled()))
        assertEquals(BiometricStatus.NotEnabled(BiometricAvailability.NoneEnrolled), p.manager.biometricStatus())
        assertNoBiometricMaterial()
    }

    @Test fun aCancelledPromptLeavesNothingBehind() = runBlocking<Unit> {
        requireEnrolledBiometric()
        val p = unlockedProcess()
        assertEquals(BiometricEnableResult.Cancelled, p.manager.enableBiometric(cancelled()))
        assertNoBiometricMaterial()
        assertEquals(BiometricStatus.NotEnabled(BiometricAvailability.Available), p.manager.biometricStatus())
    }

    @Test fun systemLockoutAndPromptErrorsLeaveNothingBehind() = runBlocking<Unit> {
        requireEnrolledBiometric()
        val p = unlockedProcess()
        assertEquals(BiometricEnableResult.SystemLockout, p.manager.enableBiometric { BiometricAuthOutcome.SystemLockout })
        assertNoBiometricMaterial()
        assertEquals(BiometricEnableResult.Failed, p.manager.enableBiometric { BiometricAuthOutcome.Error(7) })
        assertNoBiometricMaterial()
    }

    @Test fun cancellingTheCallerWhilePromptedCleansUp() = runBlocking<Unit> {
        requireEnrolledBiometric()
        val p = unlockedProcess()
        assertThrows(CancellationException::class.java) {
            runBlocking { p.manager.enableBiometric { throw CancellationException("scope cancelled") } }
        }
        assertNoBiometricMaterial()
    }

    @Test fun aClaimedSuccessWithoutRealAuthenticationStoresNothing() = runBlocking<Unit> {
        requireEnrolledBiometric()
        val p = unlockedProcess()
        // Android refuses to finish the cipher because no biometric authorised it, so no blob can be produced.
        assertEquals(BiometricEnableResult.Failed, p.manager.enableBiometric(fakeSuccess()))
        assertNoBiometricMaterial()
    }

    @Test fun lockingWhilePromptedAbortsEnrollment() = runBlocking<Unit> {
        requireEnrolledBiometric()
        val p = unlockedProcess()
        val result = p.manager.enableBiometric { cipher -> p.manager.lock(); BiometricAuthOutcome.Authenticated(cipher) }
        assertEquals(BiometricEnableResult.NotUnlocked, result)
        assertNoBiometricMaterial()
    }

    // ---------------------------------------------------------------- unlocking

    @Test fun unlockingWithoutEnrollmentSaysNotEnabled() = runBlocking<Unit> {
        val p = unlockedProcess()
        p.manager.lock()
        assertEquals(BiometricUnlockResult.NotEnabled, p.manager.unlockWithBiometric(cancelled()))
        assertEquals(SecurityState.Locked, p.manager.state.value)
    }

    @Test fun biometricUnlockOnAnUnprovisionedAppIsRefused() = runBlocking<Unit> {
        val p = TestProcess(env).start()
        assertEquals(BiometricUnlockResult.NotEnabled, p.manager.unlockWithBiometric(cancelled()))
    }

    @Test fun biometricUnlockWhileUnlockedSaysNotLocked() = runBlocking<Unit> {
        val p = unlockedProcess()
        assertEquals(BiometricUnlockResult.NotLocked, p.manager.unlockWithBiometric(cancelled()))
    }

    @Test fun aKeyInvalidatedByBiometricChangeDisablesBiometricsButNotThePin() = runBlocking<Unit> {
        requireEnrolledBiometric()
        // Real enrollment, then Android is made to report the key as permanently invalidated when it is next used.
        var invalidate = false
        val wrapper = object : DatabaseKeyWrapper() {
            override fun newUnwrapCipher(key: javax.crypto.SecretKey, blob: WrappedKeyBlob): Cipher {
                if (invalidate && blob.purpose == dev.kamidanji.moon.core.security.pure.WrapPurpose.Biometric) throw KeyInvalidatedException()
                return super.newUnwrapCipher(key, blob)
            }
        }
        val p = unlockedProcess(wrapper)
        val databaseKey = p.manager.getDatabaseKey()
        plantBiometricBlob(databaseKey)
        p.manager.lock()
        invalidate = true

        assertEquals(BiometricUnlockResult.BiometricsChanged, p.manager.unlockWithBiometric(cancelled()))
        assertNoBiometricMaterial()
        assertEquals(BiometricStatus.NotEnabled(BiometricAvailability.Available), p.manager.biometricStatus())
        assertEquals(SecurityState.Locked, p.manager.state.value)
        // The PIN path is untouched and yields the same database key.
        assertEquals(UnlockResult.Success, p.manager.unlockWithPin(pin(GOOD_PIN)))
        assertArrayEquals(databaseKey, p.manager.getDatabaseKey())
    }

    @Test fun aCancelledBiometricUnlockDoesNotTouchThePinThrottle() = runBlocking<Unit> {
        requireEnrolledBiometric()
        val p = unlockedProcess()
        plantBiometricBlob(p.manager.getDatabaseKey())
        p.manager.lock()
        repeat(3) { assertEquals(BiometricUnlockResult.Cancelled, p.manager.unlockWithBiometric(cancelled())) }
        assertEquals(BiometricUnlockResult.SystemLockout, p.manager.unlockWithBiometric { BiometricAuthOutcome.SystemLockout })
        assertEquals(BiometricUnlockResult.Error, p.manager.unlockWithBiometric { BiometricAuthOutcome.Error(5) })
        assertEquals(SecurityState.Locked, p.manager.state.value)
        assertThrows(DatabaseLockedException::class.java) { p.manager.getDatabaseKey() }
        assertNull("biometric attempts must not be counted as PIN failures", env.newStore().read(StoreFile.Throttle))
        assertEquals(BiometricStatus.Enabled, p.manager.biometricStatus()) // transient failures keep it enabled
    }

    @Test fun lockingWhilePromptedDiscardsTheResult() = runBlocking<Unit> {
        requireEnrolledBiometric()
        val p = unlockedProcess()
        plantBiometricBlob(p.manager.getDatabaseKey())
        p.manager.lock()
        val result = p.manager.unlockWithBiometric { cipher -> p.manager.lock(); BiometricAuthOutcome.Authenticated(cipher) }
        assertEquals(BiometricUnlockResult.Error, result)
        assertEquals(SecurityState.Locked, p.manager.state.value)
    }

    @Test fun aPinUnlockDuringThePromptWins() = runBlocking<Unit> {
        requireEnrolledBiometric()
        val p = unlockedProcess()
        plantBiometricBlob(p.manager.getDatabaseKey())
        p.manager.lock()
        val result = p.manager.unlockWithBiometric { cipher ->
            assertEquals(UnlockResult.Success, p.manager.unlockWithPin(pin(GOOD_PIN)))
            BiometricAuthOutcome.Authenticated(cipher)
        }
        assertEquals(BiometricUnlockResult.Error, result)
        assertEquals(SecurityState.Unlocked, p.manager.state.value)
        // The biometric session never started, so it must not grant a PIN reset.
        assertEquals(BiometricPinResetResult.NotAuthorised, p.manager.resetPinAfterBiometricUnlock(pin(OTHER_PIN)))
    }

    @Test fun aDamagedBiometricCopyDisablesBiometricsOnly() = runBlocking<Unit> {
        requireEnrolledBiometric()
        val p = unlockedProcess()
        val databaseKey = p.manager.getDatabaseKey()
        plantBiometricBlob(databaseKey)
        env.newStore().write(StoreFile.BiometricWrappedKey, byteArrayOf(1, 2, 3))
        p.manager.lock()
        assertEquals(BiometricUnlockResult.Error, p.manager.unlockWithBiometric(cancelled()))
        assertNoBiometricMaterial()
        assertEquals(UnlockResult.Success, p.manager.unlockWithPin(pin(GOOD_PIN)))
        assertArrayEquals(databaseKey, p.manager.getDatabaseKey())
    }

    @Test fun aWrappedCopyWithoutItsKeyIsCleanedUp() = runBlocking<Unit> {
        requireEnrolledBiometric()
        val p = unlockedProcess()
        plantBiometricBlob(p.manager.getDatabaseKey())
        env.keys.delete(env.aliases.biometricWrap)
        assertEquals(BiometricStatus.NotEnabled(BiometricAvailability.Available), p.manager.biometricStatus())
        assertNoBiometricMaterial()
    }

    // ---------------------------------------------------------------- PIN reset after biometric recovery

    @Test fun pinResetWithoutABiometricSessionIsRefused() = runBlocking<Unit> {
        val p = unlockedProcess()
        assertEquals(BiometricPinResetResult.NotAuthorised, p.manager.resetPinAfterBiometricUnlock(pin(OTHER_PIN)))
        p.manager.lock()
        assertEquals(BiometricPinResetResult.NotAuthorised, p.manager.resetPinAfterBiometricUnlock(pin(OTHER_PIN)))
        assertEquals(UnlockResult.Success, p.manager.unlockWithPin(pin(GOOD_PIN))) // old PIN still the PIN
    }

    // ---------------------------------------------------------------- disabling and erasing

    @Test fun disablingRemovesTheBiometricKeyAndCopyAndLeavesThePin() = runBlocking<Unit> {
        requireEnrolledBiometric()
        val p = unlockedProcess()
        plantBiometricBlob(p.manager.getDatabaseKey())
        assertEquals(BiometricStatus.Enabled, p.manager.biometricStatus())
        p.manager.disableBiometric()
        assertNoBiometricMaterial()
        p.manager.lock()
        assertEquals(UnlockResult.Success, p.manager.unlockWithPin(pin(GOOD_PIN)))
    }

    @Test fun eraseAndResetRemovesBiometricMaterialToo() = runBlocking<Unit> {
        requireEnrolledBiometric()
        val p = unlockedProcess()
        plantBiometricBlob(p.manager.getDatabaseKey())
        p.manager.eraseAndReset()
        assertNoBiometricMaterial()
        assertEquals(BiometricStatus.NotEnabled(BiometricAvailability.Available), p.manager.biometricStatus())
    }

    /**
     * Writes a biometric blob for [databaseKey] using the biometric key, bypassing the prompt. Android only lets this
     * succeed if the key does not require authentication to *encrypt*, which it does here, so instead the blob is
     * built by a throw-away, auth-free key under the same alias. Used only to exercise the manager's handling of
     * stored state; real wrapping is covered by [BiometricRealPromptTest].
     */
    private fun plantBiometricBlob(databaseKey: ByteArray) {
        env.keys.delete(env.aliases.biometricWrap)
        val spec = android.security.keystore.KeyGenParameterSpec.Builder(
            env.aliases.biometricWrap,
            android.security.keystore.KeyProperties.PURPOSE_ENCRYPT or android.security.keystore.KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(android.security.keystore.KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE)
            .build()
        javax.crypto.KeyGenerator.getInstance("AES", "AndroidKeyStore").apply { init(spec) }.generateKey()
        val blob = DatabaseKeyWrapper().wrap(env.keys.biometricWrapKey(), databaseKey, dev.kamidanji.moon.core.security.pure.WrapPurpose.Biometric)
        env.newStore().write(StoreFile.BiometricWrappedKey, blob.encode())
        assertNotNull(env.newStore().read(StoreFile.BiometricWrappedKey))
        assertTrue(env.keys.contains(env.aliases.biometricWrap))
    }
}

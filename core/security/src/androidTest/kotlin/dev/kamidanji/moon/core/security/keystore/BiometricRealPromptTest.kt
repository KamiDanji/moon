package dev.kamidanji.moon.core.security.keystore

import android.accessibilityservice.AccessibilityService
import android.os.Bundle
import androidx.fragment.app.FragmentActivity
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dev.kamidanji.moon.core.common.DatabaseLockedException
import dev.kamidanji.moon.core.security.BiometricEnableResult
import dev.kamidanji.moon.core.security.BiometricPinResetResult
import dev.kamidanji.moon.core.security.BiometricPromptAuthorizer
import dev.kamidanji.moon.core.security.BiometricStatus
import dev.kamidanji.moon.core.security.BiometricUnlockResult
import dev.kamidanji.moon.core.security.BiometricAvailability
import dev.kamidanji.moon.core.security.PinProblem
import dev.kamidanji.moon.core.security.ProvisionResult
import dev.kamidanji.moon.core.security.SecurityState
import dev.kamidanji.moon.core.security.UnlockResult
import dev.kamidanji.moon.core.security.pure.WrapPurpose
import dev.kamidanji.moon.core.security.pure.WrappedKeyBlob
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/** Hosts the real BiometricPrompt. */
class BiometricTestActivity : FragmentActivity()

/**
 * Real BiometricPrompt, real Keystore authentication-bound key, emulated fingerprint.
 *
 * These cannot run on their own: something outside the app must touch the (virtual) fingerprint sensor.
 * `scripts/biometric-emulator-test.sh` does that with `adb emu finger touch` and passes `-e finger right|wrong`
 * (and `-e phase 1|2` for the invalidation pair). Without those arguments every test here is skipped, so a plain
 * `connectedAndroidTest` run reports them as skipped, never as passed.
 *
 * Emulator results say nothing about hardware-backed biometrics on a physical device.
 */
class BiometricRealPromptTest {
    @get:Rule internal val env = KeystoreTestRule()

    private val args: Bundle get() = InstrumentationRegistry.getArguments()
    private fun requireFinger(kind: String) = assumeTrue("run via scripts/biometric-emulator-test.sh (finger=$kind)", args.getString("finger") == kind)

    private fun <T> withActivity(block: suspend CoroutineScope.(BiometricPromptAuthorizer) -> T): T {
        ActivityScenario.launch(BiometricTestActivity::class.java).use { scenario ->
            var authorizer: BiometricPromptAuthorizer? = null
            scenario.onActivity { authorizer = BiometricPromptAuthorizer(it, "Unlock Moon", "Test prompt", "Cancel") }
            return runBlocking(Dispatchers.Default) { block(this, authorizer!!) }
        }
    }

    private fun pressBack() {
        InstrumentationRegistry.getInstrumentation().uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
    }

    private suspend fun provisioned() = TestProcess(env).start().also {
        assertEquals(ProvisionResult.Success, it.manager.provision(pin(GOOD_PIN)))
    }

    // ---------------------------------------------------------------- finger = right (enrolled fingerprint is touched)

    @Test fun enableThenUnlockWithARealFingerprintYieldsTheSameDatabaseKey() {
        requireFinger("right")
        withActivity { authorizer ->
            val p = provisioned()
            val originalKey = p.manager.getDatabaseKey()

            assertEquals(BiometricEnableResult.Success, p.manager.enableBiometric(authorizer))
            assertEquals(BiometricStatus.Enabled, p.manager.biometricStatus())
            // The stored artefacts are what the design says they are.
            val blob = WrappedKeyBlob.decode(env.newStore().read(StoreFile.BiometricWrappedKey)!!)
            assertEquals(WrapPurpose.Biometric, blob.purpose)
            val info = env.keys.keyInfo(env.aliases.biometricWrap)
            assertTrue(info.isUserAuthenticationRequired)
            assertTrue(info.isInvalidatedByBiometricEnrollment)
            android.util.Log.i(REPORT_TAG, "biometric key security level on this device: ${env.keys.securityLevel(env.aliases.biometricWrap)}")

            p.manager.lock()
            assertEquals(SecurityState.Locked, p.manager.state.value)
            assertThrows(DatabaseLockedException::class.java) { p.manager.getDatabaseKey() }

            assertEquals(BiometricUnlockResult.Success, p.manager.unlockWithBiometric(authorizer))
            assertEquals(SecurityState.Unlocked, p.manager.state.value)
            assertArrayEquals("biometric path must unwrap the very same key", originalKey, p.manager.getDatabaseKey())

            // The PIN path is independent and still works, and gives the same key.
            p.manager.lock()
            assertEquals(UnlockResult.Success, p.manager.unlockWithPin(pin(GOOD_PIN)))
            assertArrayEquals(originalKey, p.manager.getDatabaseKey())
        }
    }

    @Test fun forgottenPinRecoveryThroughBiometricThenNewPin() {
        requireFinger("right")
        withActivity { authorizer ->
            val p = provisioned()
            val key = p.manager.getDatabaseKey()
            assertEquals(BiometricEnableResult.Success, p.manager.enableBiometric(authorizer))
            p.manager.lock()
            // The user forgets the PIN and gets locked out.
            repeat(4) { assertTrue(p.manager.unlockWithPin(pin(WRONG_PIN)) is UnlockResult.Incorrect) }
            assertTrue(p.manager.unlockWithPin(pin(WRONG_PIN)) is UnlockResult.LockedOut)
            assertTrue("PIN is throttled", p.manager.unlockWithPin(pin(GOOD_PIN)) is UnlockResult.LockedOut)

            // Biometric recovery works during a PIN lockout.
            assertEquals(BiometricUnlockResult.Success, p.manager.unlockWithBiometric(authorizer))
            // A weak PIN is rejected without spending the one-time grant.
            assertEquals(BiometricPinResetResult.InvalidNewPin(PinProblem.AllIdentical), p.manager.resetPinAfterBiometricUnlock(pin("111111")))
            assertEquals(BiometricPinResetResult.Success, p.manager.resetPinAfterBiometricUnlock(pin(OTHER_PIN)))
            assertEquals("grant is single-use", BiometricPinResetResult.NotAuthorised, p.manager.resetPinAfterBiometricUnlock(pin("572913")))

            p.manager.lock()
            assertTrue("old PIN no longer works", p.manager.unlockWithPin(pin(GOOD_PIN)) is UnlockResult.Incorrect) // not LockedOut: throttle cleared
            assertEquals(UnlockResult.Success, p.manager.unlockWithPin(pin(OTHER_PIN)))
            assertArrayEquals("same database key throughout", key, p.manager.getDatabaseKey())

            // A later PIN session does not inherit the grant.
            assertEquals(BiometricPinResetResult.NotAuthorised, p.manager.resetPinAfterBiometricUnlock(pin("572913")))
        }
    }

    // ---------------------------------------------------------------- finger = wrong (an unenrolled finger is touched)

    @Test fun anUnrecognisedFingerNeverUnlocksAndCancelLeavesTheAppLocked() {
        requireFinger("wrong")
        withActivity { authorizer ->
            val p = provisioned()
            // Enabling needs the right finger, so set the stored state up with an auth-free stand-in (as in BiometricLogicTest)
            // purely to put a prompt on screen, then show that wrong fingers do not complete it.
            val databaseKey = p.manager.getDatabaseKey()
            plantFixture(databaseKey)
            p.manager.lock()
            val attempt = async(Dispatchers.Default) { p.manager.unlockWithBiometric(authorizer) }
            delay(9_000) // several wrong touches arrive meanwhile
            @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
            assertFalse("a wrong finger must not complete the prompt, but it returned ${if (attempt.isCompleted) attempt.getCompleted() else ""}", attempt.isCompleted)
            pressBack()
            assertEquals(BiometricUnlockResult.Cancelled, withTimeout(20_000) { attempt.await() })
            assertEquals(SecurityState.Locked, p.manager.state.value)
            assertThrows(DatabaseLockedException::class.java) { p.manager.getDatabaseKey() }
            assertEquals(UnlockResult.Success, p.manager.unlockWithPin(pin(GOOD_PIN))) // PIN untouched
        }
    }

    @Test fun cancellingTheEnrollmentPromptLeavesNoBiometricMaterial() {
        requireFinger("wrong")
        withActivity { authorizer ->
            val p = provisioned()
            assertEquals(BiometricEnableResult.Cancelled, runCancelled { p.manager.enableBiometric(authorizer) })
            assertEquals(null, env.newStore().read(StoreFile.BiometricWrappedKey))
            assertFalse(env.keys.contains(env.aliases.biometricWrap))
            assertEquals(BiometricStatus.NotEnabled(BiometricAvailability.Available), p.manager.biometricStatus())
        }
    }

    /** Runs [block], which should put up a prompt; presses Back after the wrong-finger touches have had time to arrive. */
    private suspend fun <T> runCancelled(block: suspend () -> T): T = coroutineScope {
        val job = async(Dispatchers.Default) { block() }
        delay(6_000)
        @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
        assertFalse("prompt must still be waiting, but it returned ${if (job.isCompleted) job.getCompleted() else ""}", job.isCompleted)
        pressBack()
        withTimeout(20_000) { job.await() }
    }

    private fun plantFixture(databaseKey: ByteArray) {
        env.keys.delete(env.aliases.biometricWrap)
        val spec = android.security.keystore.KeyGenParameterSpec.Builder(
            env.aliases.biometricWrap,
            android.security.keystore.KeyProperties.PURPOSE_ENCRYPT or android.security.keystore.KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(android.security.keystore.KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE)
            .build()
        javax.crypto.KeyGenerator.getInstance("AES", "AndroidKeyStore").apply { init(spec) }.generateKey()
        val blob = DatabaseKeyWrapper().wrap(env.keys.biometricWrapKey(), databaseKey, WrapPurpose.Biometric)
        env.newStore().write(StoreFile.BiometricWrappedKey, blob.encode())
        assertNotNull(env.newStore().read(StoreFile.BiometricWrappedKey))
    }
}

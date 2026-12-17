package dev.kamidanji.moon.core.security.keystore

import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import dev.kamidanji.moon.core.common.DatabaseLockedException
import dev.kamidanji.moon.core.security.BiometricAvailability
import dev.kamidanji.moon.core.security.BiometricEnableResult
import dev.kamidanji.moon.core.security.BiometricPromptAuthorizer
import dev.kamidanji.moon.core.security.BiometricStatus
import dev.kamidanji.moon.core.security.BiometricUnlockResult
import dev.kamidanji.moon.core.security.ProvisionResult
import dev.kamidanji.moon.core.security.UnlockResult
import dev.kamidanji.moon.core.security.InMemoryAppLockState
import dev.kamidanji.moon.core.security.pure.Pbkdf2Calibration
import dev.kamidanji.moon.core.security.pure.AttemptThrottle
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Real biometric enrollment change against a real authentication-bound key. Two phases with a fingerprint
 * enrolment in between (driven by scripts/biometric-emulator-test.sh), run with `-e phase 1` then `-e phase 2`.
 * Skipped without those arguments.
 */
class BiometricInvalidationTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val aliases = KeyAliases("moon.invalidation.probe")
    private val keys = KeystoreKeys(aliases)
    private val dir = File(context.noBackupFilesDir, "moon-security-invalidation-probe")
    private val clock = ManualClock()

    private fun newManager() = KeystoreDatabaseKeyManager(
        keys = keys, store = SecureFileStore(dir), pinVerifier = PinVerifier(keys), throttle = AttemptThrottle(clock),
        lockState = InMemoryAppLockState(), existingData = { false }, eraseData = {},
        biometricAvailability = { BiometricAvailability.Available },
        iterationsProvider = { Pbkdf2Calibration.MIN_ITERATIONS },
    )

    private fun cleanup() { keys.deleteAll(); SecureFileStore(dir).deleteAll(); dir.deleteRecursively() }

    @Test fun phase1_enableBiometricsWithTheFirstFingerprint() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("phase") == "1")
        cleanup()
        ActivityScenario.launch(BiometricTestActivity::class.java).use { scenario ->
            var authorizer: BiometricPromptAuthorizer? = null
            scenario.onActivity { authorizer = BiometricPromptAuthorizer(it, "Enable", null, "Cancel") }
            runBlocking(Dispatchers.Default) {
                val m = newManager().apply { initialize() }
                assertEquals(ProvisionResult.Success, m.provision(pin(GOOD_PIN)))
                assertEquals(BiometricEnableResult.Success, m.enableBiometric(authorizer!!))
                assertEquals(BiometricStatus.Enabled, m.biometricStatus())
                File(dir, "expected-key.bin").writeBytes(m.getDatabaseKey())
            }
        }
    }

    @Test fun phase2_afterANewFingerprintWasEnrolled() = runBlocking<Unit> {
        assumeTrue(InstrumentationRegistry.getArguments().getString("phase") == "2")
        try {
            val expected = File(dir, "expected-key.bin").readBytes()
            val m = newManager().apply { initialize() } // a fresh "process" over the phase-1 files
            assertEquals(BiometricStatus.Enabled, m.biometricStatus()) // nothing has noticed the change yet
            // The authorizer must never be reached: Android refuses to even initialise the cipher.
            val result = m.unlockWithBiometric { error("prompt must not be shown for an invalidated key") }
            assertEquals(BiometricUnlockResult.BiometricsChanged, result)
            assertFalse(keys.contains(aliases.biometricWrap))
            assertEquals(null, SecureFileStore(dir).read(StoreFile.BiometricWrappedKey))
            assertEquals(BiometricStatus.NotEnabled(BiometricAvailability.Available), m.biometricStatus())
            assertThrows(DatabaseLockedException::class.java) { m.getDatabaseKey() }
            // The PIN path is unaffected by the biometric change.
            assertEquals(UnlockResult.Success, m.unlockWithPin(pin(GOOD_PIN)))
            assertArrayEquals(expected, m.getDatabaseKey())
        } finally {
            cleanup()
        }
    }
}

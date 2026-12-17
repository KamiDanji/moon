package dev.kamidanji.moon.core.security.keystore

import android.util.Log
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class KeystoreKeysTest {
    @get:Rule internal val env = KeystoreTestRule()

    @Test fun pinWrapKeyIsCreatedNonExportableAndLevelIsReported() {
        val level = env.keys.createPinWrapKey()
        assertTrue(env.keys.contains(env.aliases.pinWrap))
        assertNull("Keystore key material must not be exportable", env.keys.pinWrapKey().encoded)
        val info = env.keys.keyInfo(env.aliases.pinWrap)
        assertEquals(256, info.keySize)
        assertFalse(info.isUserAuthenticationRequired)
        assertEquals(level, env.keys.securityLevel(env.aliases.pinWrap))
        // Reported, never asserted as hardware: the emulator's Keystore is not hardware-backed.
        Log.i(REPORT_TAG, "pinWrap securityLevel=$level insideSecureHardware=${hw(info)} sdk=${android.os.Build.VERSION.SDK_INT} " +
            "model=${android.os.Build.MODEL} fingerprint=${android.os.Build.FINGERPRINT}")
    }

    @Test fun pepperKeyIsCreatedNonExportable() {
        val level = env.keys.createPepperKey()
        assertNull(env.keys.pepperKey().encoded)
        Log.i(REPORT_TAG, "pepper securityLevel=$level")
    }

    @Test fun creatingAnExistingKeyIsRefusedAndTheOriginalSurvives() {
        env.keys.createPinWrapKey()
        val before = env.keys.pinWrapKey()
        assertThrows(IllegalStateException::class.java) { env.keys.createPinWrapKey() }
        assertTrue(env.keys.contains(env.aliases.pinWrap))
        // Same key still works: wrap with it, using the original reference.
        DatabaseKeyWrapper().newWrapCipher(before)
    }

    @Test fun missingKeyThrowsAndIsNeverSilentlyCreated() {
        assertThrows(KeyMissingException::class.java) { env.keys.pinWrapKey() }
        assertThrows(KeyMissingException::class.java) { env.keys.pepperKey() }
        assertThrows(KeyMissingException::class.java) { env.keys.biometricWrapKey() }
        assertFalse(env.keys.contains(env.aliases.pinWrap))
        assertFalse(env.keys.contains(env.aliases.pepper))
    }

    @Test fun deleteRemovesTheKey() {
        env.keys.createPinWrapKey()
        env.keys.delete(env.aliases.pinWrap)
        assertFalse(env.keys.contains(env.aliases.pinWrap))
        env.keys.delete(env.aliases.pinWrap) // deleting a missing key is a no-op
    }

    @Test fun differentPrefixesAreIndependentKeySets() {
        env.keys.createPinWrapKey()
        assertFalse(env.otherKeys.contains(env.otherAliases.pinWrap))
        env.otherKeys.createPinWrapKey()
        env.keys.delete(env.aliases.pinWrap)
        assertTrue(env.otherKeys.contains(env.otherAliases.pinWrap))
    }

    @Test fun biometricKeyIsRefusedUntilABiometricIsEnrolled() {
        val enrolled = BiometricManager.from(ApplicationProvider.getApplicationContext())
            .canAuthenticate(BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS
        assumeTrue("a strong biometric is enrolled on this device; refusal path not applicable", !enrolled)
        assertThrows(BiometricKeyUnavailableException::class.java) { env.keys.createBiometricWrapKey() }
        assertFalse("a failed creation must not leave a key behind", env.keys.contains(env.aliases.biometricWrap))
    }

    @Test fun biometricKeyHasAuthenticationAndInvalidationAttributes() {
        val enrolled = BiometricManager.from(ApplicationProvider.getApplicationContext())
            .canAuthenticate(BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS
        assumeTrue("needs an enrolled strong biometric (covered in Step 5 setup)", enrolled)
        val level = env.keys.createBiometricWrapKey()
        val info = env.keys.keyInfo(env.aliases.biometricWrap)
        assertTrue(info.isUserAuthenticationRequired)
        assertTrue(info.isInvalidatedByBiometricEnrollment)
        assertNotNull(level)
        Log.i(REPORT_TAG, "bioWrap securityLevel=$level")
    }

    @Suppress("DEPRECATION")
    private fun hw(info: android.security.keystore.KeyInfo) = info.isInsideSecureHardware
}

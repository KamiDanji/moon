package dev.kamidanji.moon.core.security.keystore

import dev.kamidanji.moon.core.common.DatabaseLockedException
import dev.kamidanji.moon.core.security.LockState
import dev.kamidanji.moon.core.security.PinChangeResult
import dev.kamidanji.moon.core.security.PinProblem
import dev.kamidanji.moon.core.security.ProvisionResult
import dev.kamidanji.moon.core.security.RecoveryReason
import dev.kamidanji.moon.core.security.ResetResult
import dev.kamidanji.moon.core.security.SecurityState
import dev.kamidanji.moon.core.security.UnlockResult
import dev.kamidanji.moon.core.security.pure.PinVerifierRecord
import dev.kamidanji.moon.core.security.pure.ThrottleStateCodec
import dev.kamidanji.moon.core.security.pure.WrappedKeyBlob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class KeyManagerTest {
    @get:Rule internal val env = KeystoreTestRule()

    private fun process(clock: ManualClock = ManualClock(), databaseExists: Boolean = false) =
        runBlocking { TestProcess(env, clock, databaseExists).start() }

    /** A provisioned, locked app plus the database key it was created with. */
    private fun provisioned(clock: ManualClock = ManualClock()): Pair<TestProcess, ByteArray> = runBlocking {
        val p = TestProcess(env, clock).start()
        assertEquals(ProvisionResult.Success, p.manager.provision(pin(GOOD_PIN)))
        val key = p.manager.getDatabaseKey()
        p.manager.lock()
        p to key
    }

    // ---------------------------------------------------------------- setup

    @Test fun firstRunIsUninitialisedAndLocked() {
        val p = process()
        assertEquals(SecurityState.Uninitialized, p.manager.state.value)
        assertThrows(DatabaseLockedException::class.java) { p.manager.getDatabaseKey() }
        assertEquals(LockState.Locked, p.lockState.state.value)
        assertEquals(UnlockResult.NotProvisioned, runBlocking { p.manager.unlockWithPin(pin(GOOD_PIN)) })
    }

    @Test fun provisioningCreatesARandomKeyAndLeavesTheAppUnlocked() = runBlocking<Unit> {
        val p = process()
        assertEquals(ProvisionResult.Success, p.manager.provision(pin(GOOD_PIN)))
        assertEquals(SecurityState.Unlocked, p.manager.state.value)
        assertEquals(LockState.Unlocked, p.lockState.state.value)
        val key = p.manager.getDatabaseKey()
        assertEquals(32, key.size)
        assertFalse(key.all { it == 0.toByte() })
        // Records and keys are in place.
        assertNotNull(env.newStore().read(StoreFile.PinWrappedKey))
        assertNotNull(env.newStore().read(StoreFile.PinVerifier))
        assertTrue(env.keys.contains(env.aliases.pinWrap))
        assertTrue(env.keys.contains(env.aliases.pepper))
    }

    @Test fun theDatabaseKeyIsIndependentOfThePin() = runBlocking<Unit> {
        // Same PIN set up on two fresh installs gives two unrelated keys: the PIN contributes nothing to the key.
        val first = process().let { p -> p.manager.provision(pin(GOOD_PIN)); p.manager.getDatabaseKey() }
        env.keys.deleteAll(); env.newStore().deleteAll()
        val second = process().let { p -> p.manager.provision(pin(GOOD_PIN)); p.manager.getDatabaseKey() }
        assertFalse(first.contentEquals(second))
    }

    @Test fun wrappedKeyOnDiskDoesNotContainTheKeyOrThePin() = runBlocking<Unit> {
        val p = process()
        p.manager.provision(pin(GOOD_PIN))
        val key = p.manager.getDatabaseKey()
        StoreFile.entries.mapNotNull { env.newStore().read(it) }.forEach { bytes ->
            val hay = String(bytes, Charsets.ISO_8859_1)
            assertFalse(hay.contains(String(key, Charsets.ISO_8859_1)))
            assertFalse(hay.contains(GOOD_PIN))
        }
    }

    @Test fun invalidPinsAreRejectedAndNothingIsLeftBehind() = runBlocking<Unit> {
        val p = process()
        assertEquals(ProvisionResult.InvalidPin(PinProblem.TooShort), p.manager.provision(pin("4815")))
        assertEquals(ProvisionResult.InvalidPin(PinProblem.Sequential), p.manager.provision(pin("123456")))
        assertEquals(ProvisionResult.InvalidPin(PinProblem.AllIdentical), p.manager.provision(pin("000000")))
        assertEquals(ProvisionResult.InvalidPin(PinProblem.NonDigit), p.manager.provision(pin("48151a")))
        assertEquals(SecurityState.Uninitialized, p.manager.state.value)
        assertNull(env.newStore().read(StoreFile.PinWrappedKey))
        assertFalse(env.keys.contains(env.aliases.pinWrap))
    }

    @Test fun provisioningTwiceIsRefusedAndTheKeyIsUnchanged() = runBlocking<Unit> {
        val p = process()
        p.manager.provision(pin(GOOD_PIN))
        val key = p.manager.getDatabaseKey()
        assertEquals(ProvisionResult.NotAvailable, p.manager.provision(pin(OTHER_PIN)))
        assertArrayEquals(key, p.manager.getDatabaseKey())
    }

    @Test fun failedProvisioningRollsBackCompletely() = runBlocking<Unit> {
        env.keys.createPinWrapKey() // a stale key... the setup clears debris first, so make the pepper creation fail instead:
        env.keys.delete(env.aliases.pinWrap)
        val p = TestProcess(env, pinVerifier = { keys ->
            object : PinVerifier(keys) {
                override fun create(pin: CharArray, iterations: Int, salt: ByteArray): PinVerifierRecord = throw java.io.IOException("boom")
            }
        }).start()
        assertEquals(ProvisionResult.Failed, p.manager.provision(pin(GOOD_PIN)))
        assertEquals(SecurityState.Uninitialized, p.manager.state.value)
        assertThrows(DatabaseLockedException::class.java) { p.manager.getDatabaseKey() }
        assertNull(env.newStore().read(StoreFile.PinWrappedKey))
        assertNull(env.newStore().read(StoreFile.PinVerifier))
        assertFalse(env.keys.contains(env.aliases.pinWrap))
        assertFalse(env.keys.contains(env.aliases.pepper))
        // ... and setup can simply be retried.
        assertEquals(ProvisionResult.Success, process().manager.provision(pin(GOOD_PIN)))
    }

    // ---------------------------------------------------------------- lock / unlock

    @Test fun lockWipesAccessAndUnlockRestoresTheSameKey() = runBlocking<Unit> {
        val (p, key) = provisioned()
        assertEquals(SecurityState.Locked, p.manager.state.value)
        assertEquals(LockState.Locked, p.lockState.state.value)
        assertThrows(DatabaseLockedException::class.java) { p.manager.getDatabaseKey() }
        assertEquals(UnlockResult.Success, p.manager.unlockWithPin(pin(GOOD_PIN)))
        assertEquals(SecurityState.Unlocked, p.manager.state.value)
        assertEquals(LockState.Unlocked, p.lockState.state.value)
        assertArrayEquals(key, p.manager.getDatabaseKey())
    }

    @Test fun keysHandedOutAreIndependentCopies() = runBlocking<Unit> {
        val (p, key) = provisioned()
        p.manager.unlockWithPin(pin(GOOD_PIN))
        val a = p.manager.getDatabaseKey()
        a.fill(0)
        assertArrayEquals(key, p.manager.getDatabaseKey())
    }

    @Test fun lockWhileAlreadyLockedIsHarmless() {
        val (p, _) = provisioned()
        p.manager.lock(); p.manager.lock()
        assertEquals(SecurityState.Locked, p.manager.state.value)
    }

    @Test fun incorrectPinCannotUnlockAndReportsRemainingAttempts() = runBlocking<Unit> {
        val (p, _) = provisioned()
        assertEquals(UnlockResult.Incorrect(4), p.manager.unlockWithPin(pin(WRONG_PIN)))
        assertEquals(UnlockResult.Incorrect(3), p.manager.unlockWithPin(pin(WRONG_PIN)))
        assertEquals(SecurityState.Locked, p.manager.state.value)
        assertEquals(LockState.Locked, p.lockState.state.value)
        assertThrows(DatabaseLockedException::class.java) { p.manager.getDatabaseKey() }
    }

    @Test fun correctPinResetsTheFailureCounter() = runBlocking<Unit> {
        val (p, _) = provisioned()
        repeat(3) { p.manager.unlockWithPin(pin(WRONG_PIN)) }
        assertEquals(UnlockResult.Success, p.manager.unlockWithPin(pin(GOOD_PIN)))
        p.manager.lock()
        assertEquals(UnlockResult.Incorrect(4), p.manager.unlockWithPin(pin(WRONG_PIN))) // back to a full allowance
    }

    @Test fun emptyAndMalformedPinsAreSimplyIncorrect() = runBlocking<Unit> {
        val (p, _) = provisioned()
        assertTrue(p.manager.unlockWithPin(CharArray(0)) is UnlockResult.Incorrect)
        assertTrue(p.manager.unlockWithPin(pin("4815161")) is UnlockResult.Incorrect)
        assertEquals(SecurityState.Locked, p.manager.state.value)
    }

    // ---------------------------------------------------------------- throttling

    @Test fun fiveWrongPinsStartALockoutThatEvenTheCorrectPinCannotBypass() = runBlocking<Unit> {
        val clock = ManualClock()
        val (p, _) = provisioned(clock)
        repeat(4) { assertTrue(p.manager.unlockWithPin(pin(WRONG_PIN)) is UnlockResult.Incorrect) }
        assertEquals(UnlockResult.LockedOut(30_000), p.manager.unlockWithPin(pin(WRONG_PIN)))          // 5th failure
        clock.advance(10_000)
        assertEquals(UnlockResult.LockedOut(20_000), p.manager.unlockWithPin(pin(GOOD_PIN)))           // correct PIN refused
        assertEquals(SecurityState.Locked, p.manager.state.value)
        assertThrows(DatabaseLockedException::class.java) { p.manager.getDatabaseKey() }
        clock.advance(20_000)
        assertEquals(UnlockResult.Success, p.manager.unlockWithPin(pin(GOOD_PIN)))                     // lockout over
    }

    @Test fun lockedOutAttemptsAreNotCountedOrVerified() = runBlocking<Unit> {
        val clock = ManualClock()
        val (p, _) = provisioned(clock)
        repeat(5) { p.manager.unlockWithPin(pin(WRONG_PIN)) }
        val before = ThrottleStateCodec.decode(env.newStore().read(StoreFile.Throttle)!!)
        repeat(10) { p.manager.unlockWithPin(pin(WRONG_PIN)) }
        val after = ThrottleStateCodec.decode(env.newStore().read(StoreFile.Throttle)!!)
        assertEquals(before.failedAttempts, after.failedAttempts)
    }

    @Test fun lockoutsGrowWithRepeatedFailures() = runBlocking<Unit> {
        val clock = ManualClock()
        val (p, _) = provisioned(clock)
        repeat(5) { p.manager.unlockWithPin(pin(WRONG_PIN)) }
        clock.advance(30_001)
        assertEquals(UnlockResult.LockedOut(60_000), p.manager.unlockWithPin(pin(WRONG_PIN)))   // 6th
        clock.advance(60_001)
        assertEquals(UnlockResult.LockedOut(300_000), p.manager.unlockWithPin(pin(WRONG_PIN)))  // 7th
    }

    @Test fun throttleStateSurvivesAProcessRestart() = runBlocking<Unit> {
        val clock = ManualClock()
        val (p, _) = provisioned(clock)
        repeat(5) { p.manager.unlockWithPin(pin(WRONG_PIN)) }
        // "Restart": brand-new manager, Keystore handles and file store over the same on-disk state.
        val restarted = TestProcess(env, clock).start()
        assertEquals(SecurityState.Locked, restarted.manager.state.value)
        assertTrue(restarted.manager.unlockWithPin(pin(GOOD_PIN)) is UnlockResult.LockedOut)
        clock.advance(30_001)
        assertEquals(UnlockResult.Success, restarted.manager.unlockWithPin(pin(GOOD_PIN)))
    }

    @Test fun rebootDuringALockoutDoesNotShortenIt() = runBlocking<Unit> {
        val clock = ManualClock()
        val (p, _) = provisioned(clock)
        repeat(5) { p.manager.unlockWithPin(pin(WRONG_PIN)) }
        clock.advance(25_000) // 5 s left
        clock.reboot()
        val restarted = TestProcess(env, clock).start()
        assertEquals(UnlockResult.LockedOut(30_000), restarted.manager.unlockWithPin(pin(GOOD_PIN)))
    }

    @Test fun anAttemptIsCountedEvenIfTheProcessDiesDuringVerification() = runBlocking<Unit> {
        val (p, _) = provisioned()
        val dying = TestProcess(env, p.clock, pinVerifier = { keys ->
            object : PinVerifier(keys) {
                override fun verify(pin: CharArray, record: PinVerifierRecord): Boolean = throw IllegalStateException("simulated process death")
            }
        }).start()
        assertThrows(IllegalStateException::class.java) { runBlocking { dying.manager.unlockWithPin(pin(GOOD_PIN)) } }
        val persisted = ThrottleStateCodec.decode(env.newStore().read(StoreFile.Throttle)!!)
        assertEquals("the attempt must be on disk before the PIN was checked", 1, persisted.failedAttempts)
    }

    @Test fun corruptThrottleFileFailsSafeIntoALockout() = runBlocking<Unit> {
        val clock = ManualClock()
        val (p, _) = provisioned(clock)
        env.newStore().write(StoreFile.Throttle, byteArrayOf(1, 2, 3))
        assertTrue(p.manager.unlockWithPin(pin(GOOD_PIN)) is UnlockResult.LockedOut)
    }

    // ---------------------------------------------------------------- restart

    @Test fun restartingTheAppKeepsAccessThroughThePin() = runBlocking<Unit> {
        val (p, key) = provisioned()
        p.manager.unlockWithPin(pin(GOOD_PIN))
        val restarted = TestProcess(env, p.clock, databaseExists = true).start() // a process that knows nothing in memory
        assertEquals(SecurityState.Locked, restarted.manager.state.value)
        assertEquals(LockState.Locked, restarted.lockState.state.value)
        assertThrows(DatabaseLockedException::class.java) { restarted.manager.getDatabaseKey() }
        assertEquals(UnlockResult.Success, restarted.manager.unlockWithPin(pin(GOOD_PIN)))
        assertArrayEquals(key, restarted.manager.getDatabaseKey())
    }

    // ---------------------------------------------------------------- PIN change

    @Test fun changingThePinKeepsTheKeyAndTheWrappedBlobAndUsesAFreshSalt() = runBlocking<Unit> {
        val (p, key) = provisioned()
        val blobBefore = env.newStore().read(StoreFile.PinWrappedKey)!!
        val recordBefore = PinVerifierRecord.decode(env.newStore().read(StoreFile.PinVerifier)!!)
        p.manager.unlockWithPin(pin(GOOD_PIN))
        assertEquals(PinChangeResult.Success, p.manager.changePin(pin(GOOD_PIN), pin(OTHER_PIN)))
        assertArrayEquals("wrapped key blob must be untouched", blobBefore, env.newStore().read(StoreFile.PinWrappedKey))
        val recordAfter = PinVerifierRecord.decode(env.newStore().read(StoreFile.PinVerifier)!!)
        assertFalse(recordBefore.salt.contentEquals(recordAfter.salt))
        assertFalse(recordBefore.verifier.contentEquals(recordAfter.verifier))
        assertArrayEquals(key, p.manager.getDatabaseKey())
        p.manager.lock()
        assertTrue("old PIN must no longer work", p.manager.unlockWithPin(pin(GOOD_PIN)) is UnlockResult.Incorrect)
        assertEquals(UnlockResult.Success, p.manager.unlockWithPin(pin(OTHER_PIN)))
        assertArrayEquals(key, p.manager.getDatabaseKey())
    }

    @Test fun changingThePinNeedsTheCorrectCurrentPinAndCountsMistakes() = runBlocking<Unit> {
        val (p, _) = provisioned()
        p.manager.unlockWithPin(pin(GOOD_PIN))
        assertEquals(PinChangeResult.CurrentPinIncorrect(4), p.manager.changePin(pin(WRONG_PIN), pin(OTHER_PIN)))
        p.manager.lock()
        assertEquals(UnlockResult.Success, p.manager.unlockWithPin(pin(GOOD_PIN))) // old PIN is still the PIN
    }

    @Test fun anInvalidNewPinLeavesTheOldPinInForce() = runBlocking<Unit> {
        val (p, _) = provisioned()
        p.manager.unlockWithPin(pin(GOOD_PIN))
        assertEquals(PinChangeResult.InvalidNewPin(PinProblem.Sequential), p.manager.changePin(pin(GOOD_PIN), pin("234567")))
        assertEquals(PinChangeResult.InvalidNewPin(PinProblem.TooShort), p.manager.changePin(pin(GOOD_PIN), pin("1357")))
        p.manager.lock()
        assertEquals(UnlockResult.Success, p.manager.unlockWithPin(pin(GOOD_PIN)))
    }

    @Test fun changingThePinWhileLockedIsRefused() = runBlocking<Unit> {
        val (p, _) = provisioned()
        assertEquals(PinChangeResult.NotUnlocked, p.manager.changePin(pin(GOOD_PIN), pin(OTHER_PIN)))
    }

    // ---------------------------------------------------------------- recovery: never silently regenerate

    @Test fun lostWrapKeyMeansRecoveryRequiredAndNothingIsRegenerated() = runBlocking<Unit> {
        val (p, _) = provisioned()
        env.keys.delete(env.aliases.pinWrap)
        val restarted = TestProcess(env, p.clock, databaseExists = true).start()
        assertEquals(SecurityState.RecoveryRequired(RecoveryReason.KeysLost), restarted.manager.state.value)
        assertEquals(UnlockResult.RecoveryRequired(RecoveryReason.KeysLost), restarted.manager.unlockWithPin(pin(GOOD_PIN)))
        assertThrows(DatabaseLockedException::class.java) { restarted.manager.getDatabaseKey() }
        assertFalse("must not recreate the key", env.keys.contains(env.aliases.pinWrap))
        assertEquals(ProvisionResult.NotAvailable, restarted.manager.provision(pin(GOOD_PIN)))
    }

    @Test fun lostPepperMeansRecoveryRequired() = runBlocking<Unit> {
        val (p, _) = provisioned()
        env.keys.delete(env.aliases.pepper)
        val restarted = TestProcess(env, p.clock, databaseExists = true).start()
        assertEquals(SecurityState.RecoveryRequired(RecoveryReason.KeysLost), restarted.manager.state.value)
        assertFalse(env.keys.contains(env.aliases.pepper))
    }

    @Test fun keysDeletedWhileRunningAreDetectedAtUnlock() = runBlocking<Unit> {
        val (p, _) = provisioned()
        env.keys.delete(env.aliases.pepper) // state was Locked when this happened
        assertEquals(UnlockResult.RecoveryRequired(RecoveryReason.KeysLost), p.manager.unlockWithPin(pin(GOOD_PIN)))
        assertEquals(SecurityState.RecoveryRequired(RecoveryReason.KeysLost), p.manager.state.value)
        assertFalse(env.keys.contains(env.aliases.pepper))
    }

    @Test fun aRecreatedWrapKeyCannotOpenTheOldBlob() = runBlocking<Unit> {
        val (p, _) = provisioned()
        env.keys.delete(env.aliases.pinWrap)
        env.keys.createPinWrapKey() // e.g. some other code path recreated the key
        assertEquals(UnlockResult.RecoveryRequired(RecoveryReason.KeysLost), p.manager.unlockWithPin(pin(GOOD_PIN)))
        assertThrows(DatabaseLockedException::class.java) { p.manager.getDatabaseKey() }
    }

    @Test fun corruptWrappedKeyFileMeansRecoveryRequired() = runBlocking<Unit> {
        val (p, _) = provisioned()
        val good = env.newStore().read(StoreFile.PinWrappedKey)!!
        for (bad in listOf(good.copyOf(good.size - 3), good + 0, ByteArray(0), byteArrayOf(9, 9, 9))) {
            env.newStore().write(StoreFile.PinWrappedKey, bad)
            val restarted = TestProcess(env, p.clock, databaseExists = true).start()
            assertEquals(SecurityState.RecoveryRequired(RecoveryReason.DataCorrupt), restarted.manager.state.value)
        }
    }

    @Test fun tamperedWrappedKeyFailsAuthenticationAtUnlock() = runBlocking<Unit> {
        val (p, _) = provisioned()
        val blob = WrappedKeyBlob.decode(env.newStore().read(StoreFile.PinWrappedKey)!!)
        val tampered = WrappedKeyBlob(blob.purpose, blob.iv, blob.ciphertext.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() })
        env.newStore().write(StoreFile.PinWrappedKey, tampered.encode())
        val result = p.manager.unlockWithPin(pin(GOOD_PIN))
        assertTrue(result is UnlockResult.RecoveryRequired)
        assertThrows(DatabaseLockedException::class.java) { p.manager.getDatabaseKey() }
    }

    @Test fun corruptVerifierMeansRecoveryRequired() = runBlocking<Unit> {
        val (p, _) = provisioned()
        env.newStore().write(StoreFile.PinVerifier, byteArrayOf(1, 2, 3))
        assertEquals(SecurityState.RecoveryRequired(RecoveryReason.DataCorrupt), TestProcess(env, p.clock, true).start().manager.state.value)
        assertEquals(UnlockResult.RecoveryRequired(RecoveryReason.DataCorrupt), p.manager.unlockWithPin(pin(GOOD_PIN)))
    }

    @Test fun wrappedKeyWithoutVerifierIsInconsistent() = runBlocking<Unit> {
        val (p, _) = provisioned()
        env.newStore().delete(StoreFile.PinVerifier)
        assertEquals(SecurityState.RecoveryRequired(RecoveryReason.DataCorrupt), TestProcess(env, p.clock, true).start().manager.state.value)
    }

    @Test fun anEncryptedDatabaseWithoutKeyRecordsIsNeverReplacedWithANewKey() = runBlocking<Unit> {
        // Records gone (or app data cleared partially) but the database file is still there.
        val p = TestProcess(env, databaseExists = true).start()
        assertEquals(SecurityState.RecoveryRequired(RecoveryReason.KeysLost), p.manager.state.value)
        assertEquals(ProvisionResult.NotAvailable, p.manager.provision(pin(GOOD_PIN)))
        assertFalse(env.keys.contains(env.aliases.pinWrap))
    }

    @Test fun anAbortedSetupWithNoDatabaseIsCleanedUpAndSetupSucceeds() = runBlocking<Unit> {
        // Crash after the verifier was written but before the commit marker: debris only.
        env.keys.createPinWrapKey(); env.keys.createPepperKey()
        env.newStore().write(StoreFile.PinVerifier, byteArrayOf(1, 2, 3))
        val p = TestProcess(env).start()
        assertEquals(SecurityState.Uninitialized, p.manager.state.value)
        assertEquals(ProvisionResult.Success, p.manager.provision(pin(GOOD_PIN)))
        assertEquals(SecurityState.Unlocked, p.manager.state.value)
    }

    // ---------------------------------------------------------------- erase and reset

    @Test fun eraseAndResetFromRecoveryStartsOverWithABrandNewKey() = runBlocking<Unit> {
        val (p, oldKey) = provisioned()
        env.keys.delete(env.aliases.pinWrap)
        val broken = TestProcess(env, p.clock, databaseExists = true).start()
        assertTrue(broken.manager.state.value is SecurityState.RecoveryRequired)
        assertEquals(ResetResult.Success, broken.manager.eraseAndReset())
        assertEquals(1, broken.erased)
        assertEquals(SecurityState.Uninitialized, broken.manager.state.value)
        StoreFile.entries.filter { it != StoreFile.AutoLock }.forEach { assertNull(env.newStore().read(it)) }
        assertFalse(env.keys.contains(env.aliases.pepper))
        assertEquals(ProvisionResult.Success, broken.manager.provision(pin(OTHER_PIN)))
        assertFalse("a reset must never resurrect the old key", oldKey.contentEquals(broken.manager.getDatabaseKey()))
    }

    @Test fun eraseAndResetWorksFromUnlockedAndClearsTheThrottle() = runBlocking<Unit> {
        val (p, oldKey) = provisioned()
        repeat(5) { p.manager.unlockWithPin(pin(WRONG_PIN)) } // lockout active
        assertEquals(ResetResult.Success, p.manager.eraseAndReset())
        assertThrows(DatabaseLockedException::class.java) { p.manager.getDatabaseKey() }
        assertEquals(LockState.Locked, p.lockState.state.value)
        assertEquals(ProvisionResult.Success, p.manager.provision(pin(GOOD_PIN)))
        assertEquals(UnlockResult.Success, run { p.manager.lock(); p.manager.unlockWithPin(pin(GOOD_PIN)) }) // no inherited lockout
        assertFalse(oldKey.contentEquals(p.manager.getDatabaseKey()))
    }

    @Test fun ifDeletingTheDatabaseFailsNothingElseIsTouched() = runBlocking<Unit> {
        val (p, key) = provisioned()
        p.eraseFails = true
        assertEquals(ResetResult.Failed, p.manager.eraseAndReset())
        assertTrue(env.keys.contains(env.aliases.pinWrap))
        assertNotNull(env.newStore().read(StoreFile.PinWrappedKey))
        assertEquals(SecurityState.Locked, p.manager.state.value)
        assertEquals(UnlockResult.Success, p.manager.unlockWithPin(pin(GOOD_PIN)))
        assertArrayEquals(key, p.manager.getDatabaseKey())
    }

    @Test fun lockInterruptsAnUnlockInFlight() = runBlocking<Unit> {
        val (p, _) = provisioned()
        val slow = TestProcess(env, p.clock, pinVerifier = { keys ->
            object : PinVerifier(keys) {
                override fun verify(pin: CharArray, record: PinVerifierRecord): Boolean {
                    holderLockHook?.invoke()
                    return super.verify(pin, record)
                }
            }
        })
        slow.start()
        holderLockHook = { slow.manager.lock() } // lock() arrives while the PIN is being verified
        val result = slow.manager.unlockWithPin(pin(GOOD_PIN))
        holderLockHook = null
        assertEquals(UnlockResult.Error, result)
        assertEquals(SecurityState.Locked, slow.manager.state.value)
        assertThrows(DatabaseLockedException::class.java) { slow.manager.getDatabaseKey() }
    }

    private var holderLockHook: (() -> Unit)? = null
}

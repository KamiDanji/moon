package dev.kamidanji.moon.core.security.keystore

import android.util.Log
import dev.kamidanji.moon.core.security.pure.Pbkdf2Calibration
import dev.kamidanji.moon.core.security.pure.PinVerifierRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class PinVerifierTest {
    @get:Rule internal val env = KeystoreTestRule()
    private val iterations = Pbkdf2Calibration.MIN_ITERATIONS
    private lateinit var verifier: PinVerifier
    private lateinit var otherVerifier: PinVerifier

    @Before fun setUp() {
        env.keys.createPepperKey()
        env.otherKeys.createPepperKey()
        verifier = PinVerifier(env.keys)
        otherVerifier = PinVerifier(env.otherKeys)
    }

    private fun pin(s: String) = s.toCharArray()

    @Test fun correctPinVerifies() {
        val record = verifier.create(pin("481516"), iterations)
        assertTrue(verifier.verify(pin("481516"), record))
    }

    @Test fun everyIncorrectPinIsRejected() {
        val record = verifier.create(pin("481516"), iterations)
        listOf("481517", "481515", "148516", "48151", "4815160", "", "000000", "481516 ", "ＡＢＣ").forEach {
            assertFalse("'$it' must not verify", verifier.verify(pin(it), record))
        }
    }

    @Test fun emptyPinIsIncorrectAndCannotBeEnrolled() {
        val record = verifier.create(pin("481516"), iterations)
        assertFalse(verifier.verify(CharArray(0), record))
        assertThrows(IllegalArgumentException::class.java) { verifier.create(CharArray(0), iterations) }
    }

    @Test fun eachSingleDigitChangeIsRejected() {
        val record = verifier.create(pin("481516"), iterations)
        for (i in 0 until 6) for (d in '0'..'9') {
            val candidate = "481516".toCharArray().also { it[i] = d }
            assertEquals("pos $i digit $d", d == "481516"[i], verifier.verify(candidate, record))
        }
    }

    @Test fun newRecordForTheSamePinGetsAFreshSaltAndVerifier() {
        val a = verifier.create(pin("481516"), iterations)
        val b = verifier.create(pin("481516"), iterations)
        assertFalse(a.salt.contentEquals(b.salt))
        assertFalse(a.verifier.contentEquals(b.verifier))
        // PIN change: the new record verifies the new PIN, and the old PIN no longer verifies against it.
        val changed = verifier.create(pin("908172"), iterations)
        assertTrue(verifier.verify(pin("908172"), changed))
        assertFalse(verifier.verify(pin("481516"), changed))
    }

    @Test fun verificationUsesTheStoredIterationCountAndSalt() {
        val low = verifier.create(pin("481516"), iterations)
        val high = verifier.create(pin("481516"), iterations + 90_000, salt = low.salt)
        assertFalse("iteration count must change the verifier", low.verifier.contentEquals(high.verifier))
        assertTrue(verifier.verify(pin("481516"), low))
        assertTrue(verifier.verify(pin("481516"), high))
        // Swapping parameters between records breaks verification: the stored values are what is used.
        assertFalse(verifier.verify(pin("481516"), PinVerifierRecord(high.iterations, high.salt, low.verifier)))
        assertFalse(verifier.verify(pin("481516"), PinVerifierRecord(low.iterations, low.salt, high.verifier)))
        val otherSalt = ByteArray(16) { 9 }
        assertFalse(verifier.verify(pin("481516"), PinVerifierRecord(low.iterations, otherSalt, low.verifier)))
    }

    @Test fun recordSurvivesStorageEncoding() {
        val record = verifier.create(pin("481516"), iterations + 12_345)
        val loaded = PinVerifierRecord.decode(record.encode())
        assertEquals(iterations + 12_345, loaded.iterations)
        assertTrue(verifier.verify(pin("481516"), loaded))
        assertFalse(verifier.verify(pin("481517"), loaded))
    }

    @Test fun theKeystorePepperIsPartOfTheVerifier() {
        val salt = ByteArray(16) { 3 }
        val a = verifier.create(pin("481516"), iterations, salt)
        val b = otherVerifier.create(pin("481516"), iterations, salt)
        assertFalse("same PIN, salt and iterations but different pepper must differ", a.verifier.contentEquals(b.verifier))
        assertFalse("a verifier made under another pepper must not verify", verifier.verify(pin("481516"), b))
    }

    @Test fun missingPepperFailsLoudlyAndIsNeverRegenerated() {
        val record = verifier.create(pin("481516"), iterations)
        env.keys.delete(env.aliases.pepper)
        assertThrows(KeyMissingException::class.java) { verifier.verify(pin("481516"), record) }
        assertThrows(KeyMissingException::class.java) { verifier.create(pin("481516"), iterations) }
        assertFalse(env.keys.contains(env.aliases.pepper))
    }

    @Test fun pinArrayIsLeftUntouchedForTheCallerToWipe() {
        val p = pin("481516")
        val record = verifier.create(p, iterations)
        verifier.verify(p, record)
        assertEquals("481516", String(p))
    }

    @Test fun calibrationPicksAnIterationCountInRangeAndTakesRoughlyTheTarget() {
        val iters = verifier.calibrateIterations()
        assertTrue("floor", iters >= Pbkdf2Calibration.MIN_ITERATIONS)
        assertTrue("ceiling", iters <= Pbkdf2Calibration.MAX_ITERATIONS)
        val record = verifier.create(pin("481516"), iters)
        val start = android.os.SystemClock.elapsedRealtime()
        assertTrue(verifier.verify(pin("481516"), record))
        val ms = android.os.SystemClock.elapsedRealtime() - start
        Log.i(REPORT_TAG, "calibration iterations=$iters verifyMs=$ms target=${Pbkdf2Calibration.TARGET_MS}")
        assertTrue("verification took ${ms}ms, expected well under 2 s", ms < 2_000)
    }
}

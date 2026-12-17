package dev.kamidanji.moon.core.security.pure

import org.junit.Assert.assertEquals
import org.junit.Test

class Pbkdf2CalibrationTest {
    /** Fake device where PBKDF2 costs [msPer100k] ms per 100,000 iterations. */
    private fun device(msPer100k: Long): (Int) -> Long = { iters -> iters / 100_000 * msPer100k }

    @Test fun slowDeviceNeverGoesBelowFloor() {
        // 210k iterations already take ~1 s: scaling down would break the floor.
        assertEquals(Pbkdf2Calibration.MIN_ITERATIONS, Pbkdf2Calibration.calibrate(device(500)))
    }

    @Test fun fastDeviceScalesUpToTarget() {
        val iters = Pbkdf2Calibration.calibrate(device(50)) // 50 ms per 100k -> ~500k iterations in 250 ms
        assertEquals(true, iters in 400_000..600_000)
        assertEquals(true, iters > Pbkdf2Calibration.MIN_ITERATIONS)
    }

    @Test fun veryFastDeviceIsCapped() {
        assertEquals(Pbkdf2Calibration.MAX_ITERATIONS, Pbkdf2Calibration.calibrate { 1 })
    }

    @Test fun zeroMeasurementDoesNotDivideByZero() {
        assertEquals(Pbkdf2Calibration.MAX_ITERATIONS, Pbkdf2Calibration.calibrate { 0 })
    }
}

package dev.kamidanji.moon.core.security.pure

/**
 * Chooses the PBKDF2 iteration count for new PIN verifiers: as many iterations as fit in about
 * [TARGET_MS] on this device, never below [MIN_ITERATIONS] and never above [MAX_ITERATIONS].
 *
 * [measureMs] runs PBKDF2 at the given iteration count and returns the elapsed milliseconds. It is
 * injected so the arithmetic is testable without a device.
 */
internal object Pbkdf2Calibration {
    const val MIN_ITERATIONS = 210_000
    const val MAX_ITERATIONS = 5_000_000
    const val TARGET_MS = 250L

    fun calibrate(measureMs: (iterations: Int) -> Long): Int {
        val probeMs = maxOf(measureMs(MIN_ITERATIONS), 1L)
        val scaled = MIN_ITERATIONS.toLong() * TARGET_MS / probeMs
        return scaled.coerceIn(MIN_ITERATIONS.toLong(), MAX_ITERATIONS.toLong()).toInt()
    }
}

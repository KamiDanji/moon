package dev.kamidanji.moon.core.security.pure

/** Time source for throttling. Must be monotonic within one boot and expose the boot counter. */
internal interface ThrottleClock {
    /** Milliseconds since boot, including deep sleep. NOT wall-clock time (which the user can change). */
    fun elapsedRealtimeMs(): Long

    /** A value that changes on every device reboot (Settings.Global.BOOT_COUNT). */
    fun bootCount(): Int
}

/**
 * Persistent throttling state. [lockedUntilElapsedMs] is on the timeline of boot [bootCount] only.
 */
internal data class ThrottleState(
    val failedAttempts: Int = 0,
    val lockedUntilElapsedMs: Long = 0,
    val lockoutDurationMs: Long = 0,
    val bootCount: Int = 0,
)

internal sealed interface ThrottleDecision {
    data object Allowed : ThrottleDecision
    data class LockedOut(val remainingMs: Long) : ThrottleDecision
}

/** The decision plus the normalised state the caller must persist. */
internal data class ThrottleEvaluation(val state: ThrottleState, val decision: ThrottleDecision)

/**
 * PIN attempt throttling. Pure functions over [ThrottleState]; persistence is the caller's job.
 *
 * Schedule by consecutive failures: 1-4 none, 5 -> 30 s, 6 -> 1 min, 7 -> 5 min, 8 -> 15 min, 9+ -> 1 h.
 * Failures keep counting until a correct PIN; there is deliberately no automatic data wipe.
 *
 * Reboot rule: the monotonic clock restarts at boot, so after a reboot the stored lockout cannot be
 * compared with the new clock. We re-impose the **full** stored lockout duration from the moment of
 * the first check after the reboot, so rebooting never shortens a lockout.
 */
internal class AttemptThrottle(private val clock: ThrottleClock) {

    fun evaluate(state: ThrottleState): ThrottleEvaluation {
        val normalised = normalise(state)
        val remaining = normalised.lockedUntilElapsedMs - clock.elapsedRealtimeMs()
        val decision = if (normalised.lockoutDurationMs > 0 && remaining > 0) {
            ThrottleDecision.LockedOut(remaining)
        } else {
            ThrottleDecision.Allowed
        }
        return ThrottleEvaluation(normalised, decision)
    }

    /** Call only after [evaluate] returned Allowed. Attempts made while locked out must not be verified at all. */
    fun recordFailure(state: ThrottleState): ThrottleState {
        val current = normalise(state)
        val failures = minOf(current.failedAttempts + 1, MAX_COUNTED_FAILURES)
        val duration = lockoutForFailureCount(failures)
        val now = clock.elapsedRealtimeMs()
        return ThrottleState(
            failedAttempts = failures,
            lockedUntilElapsedMs = if (duration > 0) now + duration else 0,
            lockoutDurationMs = duration,
            bootCount = clock.bootCount(),
        )
    }

    fun recordSuccess(): ThrottleState = ThrottleState(bootCount = clock.bootCount())

    private fun normalise(state: ThrottleState): ThrottleState {
        val now = clock.elapsedRealtimeMs()
        val boot = clock.bootCount()
        if (state.lockoutDurationMs <= 0) return state.copy(bootCount = boot, lockedUntilElapsedMs = 0)
        return when {
            // Rebooted since the lockout was set: re-impose the full duration from now.
            state.bootCount != boot -> state.copy(lockedUntilElapsedMs = now + state.lockoutDurationMs, bootCount = boot)
            // Impossible within one boot (the clock is monotonic): clamp to the full duration.
            state.lockedUntilElapsedMs - now > state.lockoutDurationMs ->
                state.copy(lockedUntilElapsedMs = now + state.lockoutDurationMs)
            else -> state
        }
    }

    companion object {
        const val MAX_COUNTED_FAILURES = 1_000
        private const val SECOND = 1_000L
        private const val MINUTE = 60 * SECOND

        fun lockoutForFailureCount(failures: Int): Long = when {
            failures < 5 -> 0
            failures == 5 -> 30 * SECOND
            failures == 6 -> 1 * MINUTE
            failures == 7 -> 5 * MINUTE
            failures == 8 -> 15 * MINUTE
            else -> 60 * MINUTE
        }

        /** Wrong guesses still allowed before the next lockout begins. */
        fun attemptsBeforeLockout(failures: Int): Int = if (failures < 5) 5 - failures else 1
    }
}

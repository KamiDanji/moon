package dev.kamidanji.moon.core.security.pure

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AttemptThrottleTest {
    private val clock = FakeThrottleClock()
    private val throttle = AttemptThrottle(clock)
    private val sec = 1_000L
    private val min = 60 * sec

    private fun fail(state: ThrottleState, times: Int): ThrottleState {
        var s = state
        repeat(times) {
            // A real caller waits out any lockout first.
            val ev = throttle.evaluate(s)
            (ev.decision as? ThrottleDecision.LockedOut)?.let { clock.advance(it.remainingMs + 1) }
            s = throttle.recordFailure(ev.state)
        }
        return s
    }

    @Test fun firstFourFailuresAreFree() {
        var s = ThrottleState()
        repeat(4) {
            s = throttle.recordFailure(s)
            assertEquals(ThrottleDecision.Allowed, throttle.evaluate(s).decision)
        }
        assertEquals(4, s.failedAttempts)
    }

    @Test fun lockoutScheduleMatchesDesign() {
        assertEquals(0L, AttemptThrottle.lockoutForFailureCount(4))
        assertEquals(30 * sec, AttemptThrottle.lockoutForFailureCount(5))
        assertEquals(1 * min, AttemptThrottle.lockoutForFailureCount(6))
        assertEquals(5 * min, AttemptThrottle.lockoutForFailureCount(7))
        assertEquals(15 * min, AttemptThrottle.lockoutForFailureCount(8))
        assertEquals(60 * min, AttemptThrottle.lockoutForFailureCount(9))
        assertEquals(60 * min, AttemptThrottle.lockoutForFailureCount(500))
    }

    @Test fun fifthFailureLocksOutAndItExpires() {
        val s = fail(ThrottleState(), 5)
        val locked = throttle.evaluate(s).decision
        assertEquals(ThrottleDecision.LockedOut(30 * sec), locked)
        clock.advance(29 * sec)
        assertEquals(ThrottleDecision.LockedOut(1 * sec), throttle.evaluate(s).decision)
        clock.advance(1 * sec)
        assertEquals(ThrottleDecision.Allowed, throttle.evaluate(s).decision)
    }

    @Test fun failuresKeepCountingAfterExpiryAndLockoutsGrow() {
        var s = fail(ThrottleState(), 5)
        clock.advance(31 * sec)
        s = throttle.recordFailure(throttle.evaluate(s).state)
        assertEquals(6, s.failedAttempts)
        assertEquals(ThrottleDecision.LockedOut(1 * min), throttle.evaluate(s).decision)
        s = fail(s, 3) // 7, 8, 9
        assertEquals(9, s.failedAttempts)
        assertEquals(ThrottleDecision.LockedOut(60 * min), throttle.evaluate(s).decision)
    }

    @Test fun successResetsEverything() {
        val s = fail(ThrottleState(), 7)
        assertTrue(throttle.evaluate(s).decision is ThrottleDecision.LockedOut)
        val reset = throttle.recordSuccess()
        assertEquals(ThrottleState(bootCount = clock.boot), reset)
        assertEquals(ThrottleDecision.Allowed, throttle.evaluate(reset).decision)
    }

    @Test fun rebootDuringLockoutReimposesFullDuration() {
        val s = fail(ThrottleState(), 6)             // 1 minute lockout
        clock.advance(50 * sec)                       // only 10 s were left
        clock.reboot()
        val ev = throttle.evaluate(s)
        assertEquals(ThrottleDecision.LockedOut(1 * min), ev.decision) // full minute, not 10 s
        assertEquals(clock.boot, ev.state.bootCount)
        // The normalised state is stable: evaluating it again later just counts down.
        clock.advance(20 * sec)
        assertEquals(ThrottleDecision.LockedOut(40 * sec), throttle.evaluate(ev.state).decision)
    }

    @Test fun rebootNeverShortensALockout() {
        val s = fail(ThrottleState(), 8)              // 15 minute lockout
        clock.reboot()
        val d = throttle.evaluate(s).decision as ThrottleDecision.LockedOut
        assertTrue(d.remainingMs >= 15 * min)
    }

    @Test fun rebootWithoutActiveLockoutKeepsCounterButNoLockout() {
        val s = fail(ThrottleState(), 3)
        clock.reboot()
        val ev = throttle.evaluate(s)
        assertEquals(ThrottleDecision.Allowed, ev.decision)
        assertEquals(3, ev.state.failedAttempts)
        assertEquals(clock.boot, ev.state.bootCount)
    }

    @Test fun clockAnomalyIsClampedToFullDuration() {
        // lockedUntil far beyond what a 30 s lockout could ever produce within one boot.
        val tampered = ThrottleState(5, lockedUntilElapsedMs = clock.now + 10_000 * sec, lockoutDurationMs = 30 * sec, bootCount = clock.boot)
        assertEquals(ThrottleDecision.LockedOut(30 * sec), throttle.evaluate(tampered).decision)
    }

    @Test fun attemptsBeforeLockout() {
        assertEquals(5, AttemptThrottle.attemptsBeforeLockout(0))
        assertEquals(1, AttemptThrottle.attemptsBeforeLockout(4))
        assertEquals(1, AttemptThrottle.attemptsBeforeLockout(5))
        assertEquals(1, AttemptThrottle.attemptsBeforeLockout(50))
    }

    @Test fun counterIsCapped() {
        val s = ThrottleState(AttemptThrottle.MAX_COUNTED_FAILURES, 0, 60 * min, clock.boot)
        clock.advance(61 * min)
        assertEquals(AttemptThrottle.MAX_COUNTED_FAILURES, throttle.recordFailure(s).failedAttempts)
    }
}

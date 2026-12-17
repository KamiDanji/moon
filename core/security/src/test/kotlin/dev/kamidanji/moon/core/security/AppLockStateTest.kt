package dev.kamidanji.moon.core.security

import org.junit.Assert.assertEquals
import org.junit.Test

class AppLockStateTest {
    @Test
    fun startsLocked() {
        assertEquals(LockState.Locked, InMemoryAppLockState().state.value)
    }

    @Test
    fun unlockThenLock() {
        val lock = InMemoryAppLockState()
        lock.markUnlocked()
        assertEquals(LockState.Unlocked, lock.state.value)
        lock.lock()
        assertEquals(LockState.Locked, lock.state.value)
    }
}

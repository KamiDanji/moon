package dev.kamidanji.moon.core.security.pure

internal class FakeThrottleClock(var now: Long = 1_000_000L, var boot: Int = 1) : ThrottleClock {
    override fun elapsedRealtimeMs() = now
    override fun bootCount() = boot
    fun advance(ms: Long) { now += ms }
    /** Simulates a reboot: the monotonic clock restarts near zero and the boot counter changes. */
    fun reboot() { boot += 1; now = 5_000L }
}

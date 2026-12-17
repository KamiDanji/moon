package dev.kamidanji.moon.core.security.keystore

import dev.kamidanji.moon.core.security.BiometricAvailability
import dev.kamidanji.moon.core.security.InMemoryAppLockState
import dev.kamidanji.moon.core.security.pure.AttemptThrottle
import dev.kamidanji.moon.core.security.pure.Pbkdf2Calibration
import dev.kamidanji.moon.core.security.pure.ThrottleClock

internal class ManualClock(var now: Long = 10_000_000L, var boot: Int = 7) : ThrottleClock {
    override fun elapsedRealtimeMs() = now
    override fun bootCount() = boot
    fun advance(ms: Long) { now += ms }
    fun reboot() { boot += 1; now = 4_000L }
}

/** Everything a "process" of the app would own. Build a second one over the same [KeystoreTestRule] to simulate a restart. */
internal class TestProcess(
    val env: KeystoreTestRule,
    val clock: ManualClock = ManualClock(),
    var databaseExists: Boolean = false,
    var eraseFails: Boolean = false,
    pinVerifier: ((KeystoreKeys) -> PinVerifier)? = null,
    var availability: BiometricAvailability = BiometricAvailability.Available,
    wrapper: DatabaseKeyWrapper = DatabaseKeyWrapper(),
) {
    val lockState = InMemoryAppLockState()
    var erased = 0
    val verifier = (pinVerifier ?: { PinVerifier(it) })(env.keys)
    val manager = KeystoreDatabaseKeyManager(
        keys = env.keys,
        store = env.newStore(),
        pinVerifier = verifier,
        throttle = AttemptThrottle(clock),
        lockState = lockState,
        existingData = { databaseExists },
        eraseData = {
            if (eraseFails) throw java.io.IOException("simulated failure deleting the database")
            erased++
            databaseExists = false
        },
        biometricAvailability = { availability },
        iterationsProvider = { Pbkdf2Calibration.MIN_ITERATIONS },
        wrapper = wrapper,
    )

    suspend fun start(): TestProcess = apply { manager.initialize() }
}

internal const val GOOD_PIN = "481516"
internal const val OTHER_PIN = "908172"
internal const val WRONG_PIN = "135792"
internal fun pin(s: String) = s.toCharArray()

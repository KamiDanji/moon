package dev.kamidanji.moon.core.security.keystore

import dev.kamidanji.moon.core.security.pure.AttemptThrottle
import dev.kamidanji.moon.core.security.pure.ThrottleDecision
import dev.kamidanji.moon.core.security.pure.ThrottleState
import dev.kamidanji.moon.core.security.pure.ThrottleStateCodec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class SecureFileStoreTest {
    @get:Rule internal val env = KeystoreTestRule()

    @Test fun writeThenReadRoundTrips() {
        val store = env.newStore()
        store.write(StoreFile.PinVerifier, byteArrayOf(1, 2, 3))
        assertArrayEquals(byteArrayOf(1, 2, 3), store.read(StoreFile.PinVerifier))
    }

    @Test fun missingRecordReadsAsNull() {
        assertNull(env.newStore().read(StoreFile.Throttle))
        assertFalse(env.newStore().exists(StoreFile.Throttle))
    }

    @Test fun overwriteReplacesAtomicallyAndLeavesNoTempFiles() {
        val store = env.newStore()
        store.write(StoreFile.Throttle, ByteArray(100) { 1 })
        store.write(StoreFile.Throttle, ByteArray(10) { 2 })
        assertArrayEquals(ByteArray(10) { 2 }, store.read(StoreFile.Throttle))
        assertEquals(listOf(StoreFile.Throttle.fileName), env.storeDir.list()!!.toList())
    }

    @Test fun recordsAreIndependentAndDeletable() {
        val store = env.newStore()
        StoreFile.entries.forEachIndexed { i, f -> store.write(f, byteArrayOf(i.toByte())) }
        StoreFile.entries.forEachIndexed { i, f -> assertArrayEquals(byteArrayOf(i.toByte()), store.read(f)) }
        store.delete(StoreFile.PinVerifier)
        assertNull(store.read(StoreFile.PinVerifier))
        assertArrayEquals(byteArrayOf(0), store.read(StoreFile.PinWrappedKey))
        store.deleteAll()
        StoreFile.entries.forEach { assertNull(store.read(it)) }
    }

    @Test fun aNewStoreInstanceSeesEarlierWritesLikeAfterARestart() {
        env.newStore().write(StoreFile.PinWrappedKey, byteArrayOf(9, 8, 7))
        assertArrayEquals(byteArrayOf(9, 8, 7), env.newStore().read(StoreFile.PinWrappedKey))
    }

    @Test fun defaultLocationIsTheBackupExcludedPrivateDirectory() {
        val dir = SecureFileStore(env.context)
        dir.write(StoreFile.Throttle, byteArrayOf(1))
        try {
            val expected = java.io.File(env.context.noBackupFilesDir, SecureFileStore.DIRECTORY)
            assertTrue(expected.isDirectory)
            assertTrue(expected.canonicalPath.startsWith(env.context.noBackupFilesDir.canonicalPath))
            assertFalse(expected.canonicalPath.startsWith(env.context.filesDir.canonicalPath + "/"))
        } finally {
            dir.delete(StoreFile.Throttle)
        }
    }

    // ---- throttle: real clock + real storage ----
    @Test fun throttleStatePersistsAndLockoutSurvivesAReloadWithTheRealClock() {
        val clock = AndroidThrottleClock(env.context)
        val throttle = AttemptThrottle(clock)
        var state = ThrottleState()
        repeat(5) { state = throttle.recordFailure(state) }
        env.newStore().write(StoreFile.Throttle, ThrottleStateCodec.encode(state))

        val reloaded = ThrottleStateCodec.decode(env.newStore().read(StoreFile.Throttle)!!)
        assertEquals(state, reloaded)
        val decision = AttemptThrottle(AndroidThrottleClock(env.context)).evaluate(reloaded).decision
        assertTrue(decision is ThrottleDecision.LockedOut)
        assertTrue((decision as ThrottleDecision.LockedOut).remainingMs in 1..30_000)
    }

    @Test fun clockProvidesAStableBootCountAndMonotonicTime() {
        val clock = AndroidThrottleClock(env.context)
        val boot = clock.bootCount()
        val t1 = clock.elapsedRealtimeMs()
        val t2 = clock.elapsedRealtimeMs()
        assertTrue(t2 >= t1)
        assertEquals(boot, clock.bootCount())
        android.util.Log.i(REPORT_TAG, "bootCount=$boot")
    }
}

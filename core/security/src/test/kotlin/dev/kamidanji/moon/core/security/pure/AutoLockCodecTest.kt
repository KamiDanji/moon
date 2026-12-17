package dev.kamidanji.moon.core.security.pure

import dev.kamidanji.moon.core.security.AutoLockTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class AutoLockCodecTest {
    @Test fun roundTripsEveryValue() {
        AutoLockTimeout.entries.forEach { assertEquals(it, AutoLockCodec.decode(AutoLockCodec.encode(it))) }
    }

    @Test fun rejectsMalformedInput() {
        val enc = AutoLockCodec.encode(AutoLockTimeout.OneMinute)
        for (n in 0 until enc.size) assertThrows(BlobFormatException::class.java) { AutoLockCodec.decode(enc.copyOf(n)) }
        assertThrows(BlobFormatException::class.java) { AutoLockCodec.decode(enc + 0) }
        assertThrows(BlobFormatException::class.java) { AutoLockCodec.decode(enc.copyOf().also { it[0] = 0 }) }
        assertThrows(BlobFormatException::class.java) { AutoLockCodec.decode(enc.copyOf().also { it[2] = 9 }) }
        assertThrows(BlobFormatException::class.java) { AutoLockCodec.decode(enc.copyOf().also { it[3] = 99 }) }
    }

    @Test fun timeoutsAreWhatTheDesignSays() {
        assertEquals(0L, AutoLockTimeout.Immediately.millis)
        assertEquals(60_000L, AutoLockTimeout.OneMinute.millis)
    }
}

package dev.kamidanji.moon.core.security.pure

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

class BlobCodecTest {
    private fun bytes(n: Int, seed: Int = 1) = ByteArray(n) { (it + seed).toByte() }
    private fun blob(purpose: WrapPurpose = WrapPurpose.Pin) = WrappedKeyBlob(purpose, bytes(12), bytes(48, 9))
    private fun record() = PinVerifierRecord(250_000, bytes(16, 3), bytes(32, 5))
    private fun fails(block: () -> Unit): Unit { assertThrows(BlobFormatException::class.java) { block() } }

    // ---- wrapped key blob ----
    @Test fun blobRoundTrips() {
        WrapPurpose.entries.forEach { assertEquals(blob(it), WrappedKeyBlob.decode(blob(it).encode())) }
    }

    @Test fun blobRejectsEveryTruncation() {
        val enc = blob().encode()
        for (n in 0 until enc.size) fails { WrappedKeyBlob.decode(enc.copyOf(n)) }
    }

    @Test fun blobRejectsTrailingBytes(): Unit = fails { WrappedKeyBlob.decode(blob().encode() + 0) }

    @Test fun blobRejectsBadMagicVersionPurpose() {
        val enc = blob().encode()
        fails { WrappedKeyBlob.decode(enc.copyOf().also { it[0] = 'X'.code.toByte() }) }
        fails { WrappedKeyBlob.decode(enc.copyOf().also { it[2] = 2 }) }   // version
        fails { WrappedKeyBlob.decode(enc.copyOf().also { it[3] = 9 }) }   // purpose
        fails { WrappedKeyBlob.decode(enc.copyOf().also { it[4] = 16 }) }  // iv length
    }

    @Test fun blobRejectsAbsurdCiphertextLength() {
        val enc = blob().encode()
        val lenIdx = 5 + 12
        fails { WrappedKeyBlob.decode(enc.copyOf().also { it[lenIdx] = 0x7F; it[lenIdx + 1] = 0xFF.toByte() }) }
        fails { WrappedKeyBlob.decode(enc.copyOf().also { it[lenIdx] = 0; it[lenIdx + 1] = 1 }) }
    }

    @Test fun blobEncodeRejectsBadInputs() {
        assertThrows(IllegalArgumentException::class.java) { WrappedKeyBlob(WrapPurpose.Pin, bytes(8), bytes(48)).encode() }
        assertThrows(IllegalArgumentException::class.java) { WrappedKeyBlob(WrapPurpose.Pin, bytes(12), bytes(5)).encode() }
    }

    @Test fun aadBindsPurposeAndVersion() {
        assertEquals("moon.dbkey.v1|pin", String(WrappedKeyBlob.aad(WrapPurpose.Pin)))
        assertEquals("moon.dbkey.v1|bio", String(WrappedKeyBlob.aad(WrapPurpose.Biometric)))
        assertFalse(WrappedKeyBlob.aad(WrapPurpose.Pin).contentEquals(WrappedKeyBlob.aad(WrapPurpose.Biometric)))
        assertFalse(WrappedKeyBlob.aad(WrapPurpose.Pin, 1).contentEquals(WrappedKeyBlob.aad(WrapPurpose.Pin, 2)))
    }

    // ---- verifier record ----
    @Test fun verifierRoundTripsAndKeepsStoredParameters() {
        val decoded = PinVerifierRecord.decode(record().encode())
        assertEquals(250_000, decoded.iterations)
        assertArrayEquals(bytes(16, 3), decoded.salt)
        assertEquals(record(), decoded)
    }

    @Test fun verifierRejectsEveryTruncationAndTrailingBytes() {
        val enc = record().encode()
        for (n in 0 until enc.size) fails { PinVerifierRecord.decode(enc.copyOf(n)) }
        fails { PinVerifierRecord.decode(enc + 1) }
    }

    @Test fun verifierRejectsIterationsBelowFloorOrAbsurd() {
        assertThrows(IllegalArgumentException::class.java) { PinVerifierRecord(209_999, bytes(16), bytes(32)).encode() }
        val enc = record().encode()
        fun withIterations(v: Int) = enc.copyOf().also { java.nio.ByteBuffer.wrap(it).putInt(3, v) }
        fails { PinVerifierRecord.decode(withIterations(209_999)) }
        fails { PinVerifierRecord.decode(withIterations(0)) }
        fails { PinVerifierRecord.decode(withIterations(-1)) }
        fails { PinVerifierRecord.decode(withIterations(Int.MAX_VALUE)) }
        PinVerifierRecord.decode(withIterations(210_000)) // boundary accepted
    }

    @Test fun verifierRejectsBadSaltAndVerifierLengths() {
        assertThrows(IllegalArgumentException::class.java) { PinVerifierRecord(250_000, bytes(15), bytes(32)).encode() }
        assertThrows(IllegalArgumentException::class.java) { PinVerifierRecord(250_000, bytes(33), bytes(32)).encode() }
        assertThrows(IllegalArgumentException::class.java) { PinVerifierRecord(250_000, bytes(16), bytes(31)).encode() }
        val enc = record().encode()
        fails { PinVerifierRecord.decode(enc.copyOf().also { it[7] = 0 }) }   // salt length
        fails { PinVerifierRecord.decode(enc.copyOf().also { it[0] = 0 }) }   // magic
        fails { PinVerifierRecord.decode(enc.copyOf().also { it[2] = 7 }) }   // version
    }

    // ---- throttle state ----
    @Test fun throttleStateRoundTrips() {
        val s = ThrottleState(failedAttempts = 6, lockedUntilElapsedMs = 123_456, lockoutDurationMs = 60_000, bootCount = 42)
        assertEquals(s, ThrottleStateCodec.decode(ThrottleStateCodec.encode(s)))
        assertEquals(ThrottleState(), ThrottleStateCodec.decode(ThrottleStateCodec.encode(ThrottleState())))
    }

    @Test fun throttleStateRejectsMalformed() {
        val enc = ThrottleStateCodec.encode(ThrottleState(5, 10, 30_000, 1))
        for (n in 0 until enc.size) fails { ThrottleStateCodec.decode(enc.copyOf(n)) }
        fails { ThrottleStateCodec.decode(enc + 0) }
        fails { ThrottleStateCodec.decode(enc.copyOf().also { it[0] = 0 }) }
        fails { ThrottleStateCodec.decode(enc.copyOf().also { it[2] = 3 }) }
        fun mutate(f: java.nio.ByteBuffer.() -> Unit) = enc.copyOf().also { java.nio.ByteBuffer.wrap(it).f() }
        fails { ThrottleStateCodec.decode(mutate { putInt(3, -1) }) }                 // negative counter
        fails { ThrottleStateCodec.decode(mutate { putInt(3, 5_000) }) }               // counter above cap
        fails { ThrottleStateCodec.decode(mutate { putLong(7, -1) }) }                 // negative lockedUntil
        fails { ThrottleStateCodec.decode(mutate { putLong(15, Long.MAX_VALUE) }) }    // absurd duration
    }

    @Test fun randomGarbageNeverCrashesOrAccepts() {
        val rnd = java.util.Random(42)
        repeat(2_000) {
            val junk = ByteArray(rnd.nextInt(80)).also { rnd.nextBytes(it) }
            listOf<(ByteArray) -> Any>(WrappedKeyBlob::decode, PinVerifierRecord::decode, ThrottleStateCodec::decode).forEach { dec ->
                try { dec(junk) } catch (_: BlobFormatException) { /* expected */ }
            }
        }
    }
}

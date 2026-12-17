package dev.kamidanji.moon.core.security.pure

import dev.kamidanji.moon.core.common.ReminderPrefs
import dev.kamidanji.moon.core.common.ReminderRecord
import dev.kamidanji.moon.core.common.ReminderState
import java.time.Instant
import java.time.LocalDate
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ReminderCodecTest {
    private val full = ReminderRecord(
        ReminderPrefs(dailyEnabled = true, dailyMinuteOfDay = 1439, headsUpEnabled = true, headsUpLeadDays = 3),
        ReminderState(
            loggedOn = LocalDate.of(2026, 12, 17), headsUpAt = Instant.parse("2027-01-05T09:00:00Z"),
            headsUpCycle = LocalDate.of(2026, 12, 8), headsUpStart = LocalDate.of(2027, 1, 8), headsUpSentFor = LocalDate.of(2026, 11, 10),
        ),
    )

    private fun bad(bytes: ByteArray) = assertThrows(BlobFormatException::class.java) { ReminderCodec.decode(bytes) }

    @Test fun roundTripsAFullRecord() = assertEquals(full, ReminderCodec.decode(ReminderCodec.encode(full)))

    @Test fun roundTripsTheDefaultRecordWithEverythingAbsent() {
        val empty = ReminderRecord()
        assertEquals(empty, ReminderCodec.decode(ReminderCodec.encode(empty)))
    }

    @Test fun roundTripsEachFlagAndEachLeadAndTheBoundaryMinutes() {
        for (daily in listOf(false, true)) for (heads in listOf(false, true)) for (lead in 1..3) for (m in listOf(0, 1, 719, 1439)) {
            val r = ReminderRecord(ReminderPrefs(daily, m, heads, lead))
            assertEquals(r, ReminderCodec.decode(ReminderCodec.encode(r)))
        }
    }

    @Test fun roundTripsDatesBeforeTheEpochAndFarAhead() {
        val r = full.copy(state = full.state.copy(loggedOn = LocalDate.of(1950, 1, 1), headsUpStart = LocalDate.of(2100, 12, 31)))
        assertEquals(r, ReminderCodec.decode(ReminderCodec.encode(r)))
    }

    @Test fun encodingIsDeterministic() = assertArrayEquals(ReminderCodec.encode(full), ReminderCodec.encode(full))

    @Test fun rejectsEveryTruncationAndAnExtraByte() {
        val enc = ReminderCodec.encode(full)
        for (n in enc.indices) bad(enc.copyOf(n))
        bad(enc + 0)
    }

    @Test fun rejectsBadMagicAndVersion() {
        val enc = ReminderCodec.encode(full)
        bad(enc.copyOf().also { it[0] = 0 })
        bad(enc.copyOf().also { it[1] = 0 })
        bad(enc.copyOf().also { it[2] = 2 })
        bad(enc.copyOf().also { it[2] = 0 })
    }

    @Test fun rejectsUnknownFlagBits() {
        val enc = ReminderCodec.encode(full)
        for (bit in 2..7) bad(enc.copyOf().also { it[3] = (it[3].toInt() or (1 shl bit)).toByte() })
    }

    @Test fun rejectsOutOfRangeTimeAndLead() {
        val enc = ReminderCodec.encode(full)
        bad(enc.copyOf().also { it[4] = 0x05; it[5] = 0xA0.toByte() }) // 1440
        bad(enc.copyOf().also { it[4] = 0xFF.toByte(); it[5] = 0xFF.toByte() })
        bad(enc.copyOf().also { it[6] = 0 })
        bad(enc.copyOf().also { it[6] = 4 })
    }

    @Test fun rejectsADateOutsideTheSupportedRange() {
        val enc = ReminderCodec.encode(full)
        // loggedOn sits at offset 7; Int.MAX_VALUE epoch day is beyond LocalDate's range.
        bad(enc.copyOf().also { it[7] = 0x7F; it[8] = 0xFF.toByte(); it[9] = 0xFF.toByte(); it[10] = 0xFF.toByte() })
    }

    @Test fun acceptsTheEdgesOfTheDateWindowAndRejectsOneDayBeyond() {
        fun withLogged(d: LocalDate) = ReminderRecord(state = ReminderState(loggedOn = d))
        for (d in listOf(LocalDate.of(1900, 1, 1), LocalDate.of(2200, 12, 31))) assertEquals(withLogged(d), ReminderCodec.decode(ReminderCodec.encode(withLogged(d))))
        for (d in listOf(LocalDate.of(1899, 12, 31), LocalDate.of(2201, 1, 1))) bad(ReminderCodec.encode(withLogged(d)))
    }

    @Test fun rejectsAnOutOfWindowDateInEveryDateField() {
        val enc = ReminderCodec.encode(full)
        for (offset in listOf(7, 19, 23, 27)) {
            bad(enc.copyOf().also { it[offset] = 0x7F; it[offset + 1] = 0xFF.toByte(); it[offset + 2] = 0xFF.toByte(); it[offset + 3] = 0xFF.toByte() })
            bad(enc.copyOf().also { it[offset] = 0x80.toByte(); it[offset + 1] = 0; it[offset + 2] = 0; it[offset + 3] = 1 })
        }
    }
}

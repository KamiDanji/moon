package dev.kamidanji.moon.core.security.keystore

import dev.kamidanji.moon.core.common.ReminderPrefs
import dev.kamidanji.moon.core.common.ReminderRecord
import dev.kamidanji.moon.core.common.ReminderState
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ReminderStoreTest {
    @get:Rule internal val env = KeystoreTestRule()

    private val record = ReminderRecord(
        ReminderPrefs(dailyEnabled = true, dailyMinuteOfDay = 21 * 60 + 5, headsUpEnabled = true, headsUpLeadDays = 3),
        ReminderState(
            loggedOn = LocalDate.of(2026, 12, 17), headsUpAt = Instant.parse("2027-01-05T09:00:00Z"),
            headsUpCycle = LocalDate.of(2026, 12, 8), headsUpStart = LocalDate.of(2027, 1, 8),
        ),
    )

    private fun store(): ReminderStore {
        if (!env.keys.contains(env.aliases.pinWrap)) env.keys.createPinWrapKey()
        return ReminderStore(env.newStore(), env.keys)
    }

    private fun file() = File(env.storeDir, StoreFile.Reminders.fileName)

    @Test fun nothingStoredReadsAsNull() = assertNull(store().read())

    @Test fun writeThenReadRoundTripsAndSurvivesANewInstance() {
        store().write(record)
        assertEquals(record, store().read())
        assertEquals(record, ReminderStore(env.newStore(), KeystoreKeys(env.aliases)).read())
    }

    @Test fun theFileHoldsNoReadableDates() {
        store().write(record)
        val raw = file().readBytes()
        val plain = dev.kamidanji.moon.core.security.pure.ReminderCodec.encode(record)
        assertFalse("the plaintext record must not appear on disk", String(raw, Charsets.ISO_8859_1).contains(String(plain, Charsets.ISO_8859_1)))
        // loggedOn = 2026-12-17 as a big-endian epoch day must not be present either.
        val day = LocalDate.of(2026, 12, 17).toEpochDay().toInt()
        val needle = byteArrayOf((day ushr 24).toByte(), (day ushr 16).toByte(), (day ushr 8).toByte(), day.toByte())
        assertFalse(indexOf(raw, needle) >= 0)
    }

    @Test fun twoWritesOfTheSameRecordProduceDifferentFiles() {
        val s = store()
        s.write(record); val a = file().readBytes()
        s.write(record); val b = file().readBytes()
        assertFalse(a.contentEquals(b))
    }

    @Test fun aFlippedByteAnywhereMakesItUnreadableNotWrong() {
        store().write(record)
        val original = file().readBytes()
        for (i in original.indices) {
            val copy = original.copyOf().also { it[i] = (it[i].toInt() xor 1).toByte() }
            file().writeBytes(copy)
            assertNull("byte $i", ReminderStore(env.newStore(), env.keys).read())
        }
    }

    @Test fun aTruncatedOrEmptyOrForeignFileReadsAsNull() {
        store().write(record)
        val original = file().readBytes()
        for (n in listOf(0, 1, 2, 3, 10, 14, 15, 30, original.size - 1)) {
            file().writeBytes(original.copyOf(n)); assertNull("len $n", store().read())
        }
        file().writeBytes(ByteArray(original.size) { 7 }); assertNull(store().read())
    }

    @Test fun aRecordSealedUnderAnotherKeyCannotBeOpened() {
        store().write(record)
        env.otherKeys.createPinWrapKey()
        val other = ReminderStore(env.newStore(), env.otherKeys)
        assertNull(other.read())
    }

    @Test fun whenTheKeyIsGoneTheRecordIsJustAbsentAndWritingFailsCleanly() {
        val s = store()
        s.write(record)
        env.keys.delete(env.aliases.pinWrap)
        assertNull(s.read())
        assertThrows(IOException::class.java) { s.write(record) }
    }

    @Test fun theFileCannotBeReplacedByAnotherPurposesRecord() {
        // A record of another purpose (wrong associated data) sealed with the same key must not be accepted.
        store()
        val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding").apply { init(javax.crypto.Cipher.ENCRYPT_MODE, env.keys.pinWrapKey()) }
        cipher.updateAAD("moon.other.v1".toByteArray())
        val ct = cipher.doFinal(dev.kamidanji.moon.core.security.pure.ReminderCodec.encode(record))
        file().parentFile!!.mkdirs()
        file().writeBytes(byteArrayOf('M'.code.toByte(), 'E'.code.toByte(), 1) + cipher.iv + ct)
        assertNull(store().read())
    }

    @Test fun clearRemovesTheRecordAndEraseAllRemovesIt() {
        val s = store()
        s.write(record); assertNotNull(s.read())
        s.clear(); assertNull(s.read()); assertFalse(file().exists())
        s.write(record); env.newStore().deleteAll(); assertNull(s.read())
    }

    @Test fun theStoreFileIsListedSoEraseAndResetRemovesIt() = assertTrue(StoreFile.entries.any { it == StoreFile.Reminders })

    private fun indexOf(hay: ByteArray, needle: ByteArray): Int {
        outer@ for (i in 0..hay.size - needle.size) { for (j in needle.indices) if (hay[i + j] != needle[j]) continue@outer; return i }
        return -1
    }
}

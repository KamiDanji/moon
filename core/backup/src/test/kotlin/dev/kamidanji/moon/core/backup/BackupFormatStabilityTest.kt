package dev.kamidanji.moon.core.backup

import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertArrayEquals
import org.junit.Test

/** Locks the version-1 file format: a file written once must keep opening. See [BackupFixtureV1]. */
class BackupFormatStabilityTest {
    private val file = Base64.getDecoder().decode(BackupFixtureV1.BASE64)

    @Test fun theVersionOneFixtureStillOpensWithItsPassword() {
        val r = BackupCodec().open(file, BackupFixtureV1.PASSWORD.toCharArray())
        assertEquals(BackupFixtureV1.days, (r as BackupOpenResult.Opened).days)
    }

    @Test fun theFixtureHasTheDocumentedHeader() {
        assertArrayEquals("MOONBKUP".toByteArray(), file.copyOfRange(0, 8))
        assertEquals(1, ((file[8].toInt() and 0xFF) shl 8) or (file[9].toInt() and 0xFF))
        assertEquals(1, file[10].toInt())
        assertEquals(600_000, java.nio.ByteBuffer.wrap(file, 11, 4).int)
    }

    @Test fun theFixtureRefusesTheWrongPassword() {
        assertEquals(BackupOpenResult.WrongPasswordOrDamaged, BackupCodec().open(file, "fixture password 2".toCharArray()))
    }

    @Test fun encryptingTheSameDataWithTheSameRandomnessReproducesTheFixtureByteForByte() {
        var n = 0
        val det = RandomBytes { t -> for (i in t.indices) t[i] = (0xA0 + (n++ % 64)).toByte() }
        assertArrayEquals(file, BackupCodec(det).encrypt(BackupFixtureV1.days, BackupFixtureV1.PASSWORD.toCharArray()))
    }
}

package dev.kamidanji.moon.core.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BackupPasswordTest {
    private fun v(s: String) = BackupPassword.validate(s.toCharArray())

    @Test fun tenCharactersIsTheShortestAcceptedPassword() {
        assertEquals(BackupPassword.Problem.TooShort, v("abcdefghi"))
        assertNull(v("abcdefghij"))
        assertEquals(BackupPassword.Problem.TooShort, v(""))
    }

    @Test fun oneHundredTwentyEightCharactersIsTheLongest() {
        assertNull(v("ab".repeat(64)))
        assertEquals(BackupPassword.Problem.TooLong, v("ab".repeat(64) + "c"))
    }

    @Test fun aSingleRepeatedCharacterIsRefusedNoMatterTheLength() {
        assertEquals(BackupPassword.Problem.Repetitive, v("a".repeat(10)))
        assertEquals(BackupPassword.Problem.Repetitive, v(" ".repeat(20)))
        assertNull(v("a".repeat(9) + "b"))
    }

    @Test fun spacesAndSymbolsAndUnicodeAreAllFineAndLengthCountsCharacters() {
        assertNull(v("correct horse battery"))
        assertNull(v("päss wörd !? 123"))
        assertEquals(BackupPassword.Problem.TooShort, v("ééééé" + "ü"))
        assertNull(v("éééééüüüüü"))
    }

    @Test fun tooShortIsReportedBeforeRepetitive() {
        assertEquals(BackupPassword.Problem.TooShort, v("aaaa"))
    }
}

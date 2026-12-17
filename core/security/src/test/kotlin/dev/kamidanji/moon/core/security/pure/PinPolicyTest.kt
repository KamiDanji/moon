package dev.kamidanji.moon.core.security.pure

import dev.kamidanji.moon.core.security.pure.PinPolicy.Result
import dev.kamidanji.moon.core.security.pure.PinPolicy.Violation
import org.junit.Assert.assertEquals
import org.junit.Test

class PinPolicyTest {
    private fun check(pin: String) = PinPolicy.validate(pin.toCharArray())
    private fun invalid(v: Violation) = Result.Invalid(v)

    @Test fun acceptsGoodPins() {
        listOf("481516", "135790", "908172", "123457", "000001", "4815162342", "839204719362").forEach {
            assertEquals(it, Result.Valid, check(it))
        }
    }

    @Test fun rejectsFourAndFiveDigitPins() {
        assertEquals(invalid(Violation.TooShort), check("4815"))
        assertEquals(invalid(Violation.TooShort), check("48151"))
        assertEquals(invalid(Violation.TooShort), check(""))
    }

    @Test fun lengthBoundaries() {
        assertEquals(Result.Valid, check("481516"))            // 6
        assertEquals(Result.Valid, check("839204719362"))      // 12
        assertEquals(invalid(Violation.TooLong), check("8392047193625")) // 13
    }

    @Test fun rejectsNonDigits() {
        assertEquals(invalid(Violation.NonDigit), check("48151a"))
        assertEquals(invalid(Violation.NonDigit), check("481 516"))
        assertEquals(invalid(Violation.NonDigit), check("48151\u0663")) // Arabic-indic digit is not ASCII
        assertEquals(invalid(Violation.NonDigit), check("-481516"))
    }

    @Test fun rejectsAllIdenticalDigits() {
        listOf("000000", "111111", "999999999999").forEach { assertEquals(it, invalid(Violation.AllIdentical), check(it)) }
    }

    @Test fun rejectsStraightSequences() {
        listOf("123456", "234567", "012345", "456789", "123456789012", // ascending
               "654321", "987654", "543210", "210987",                  // descending
               "890123", "901234", "789012",                            // ascending wrapping 9->0
               "321098", "109876")                                      // descending wrapping 0->9
            .forEach { assertEquals(it, invalid(Violation.Sequential), check(it)) }
    }

    @Test fun nearSequencesAreAllowed() {
        listOf("123455", "123465", "112345", "234568", "246810", "121212").forEach { assertEquals(it, Result.Valid, check(it)) }
    }

    @Test fun doesNotMutateInput() {
        val pin = "481516".toCharArray()
        PinPolicy.validate(pin)
        assertEquals("481516", String(pin))
    }
}

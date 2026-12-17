package dev.kamidanji.moon.core.security.pure

/**
 * Rules for choosing an app PIN. Pure Kotlin: no Android, no storage.
 *
 * - 6 to 12 characters, ASCII digits only
 * - not all the same digit (e.g. 000000)
 * - not a straight run of digits, ascending or descending by one, wrapping 9->0 (e.g. 123456, 654321, 890123)
 */
internal object PinPolicy {
    const val MIN_LENGTH = dev.kamidanji.moon.core.common.PinLimits.MIN_LENGTH
    const val MAX_LENGTH = dev.kamidanji.moon.core.common.PinLimits.MAX_LENGTH

    enum class Violation { TooShort, TooLong, NonDigit, AllIdentical, Sequential }

    sealed interface Result {
        data object Valid : Result
        data class Invalid(val violation: Violation) : Result
    }

    fun validate(pin: CharArray): Result {
        if (pin.size < MIN_LENGTH) return Result.Invalid(Violation.TooShort)
        if (pin.size > MAX_LENGTH) return Result.Invalid(Violation.TooLong)
        if (pin.any { it !in '0'..'9' }) return Result.Invalid(Violation.NonDigit)
        if (pin.all { it == pin[0] }) return Result.Invalid(Violation.AllIdentical)
        if (isStraightRun(pin, step = 1) || isStraightRun(pin, step = 9)) return Result.Invalid(Violation.Sequential)
        return Result.Valid
    }

    /** step 1 = ascending (mod 10), step 9 = descending (mod 10). */
    private fun isStraightRun(pin: CharArray, step: Int): Boolean =
        (1 until pin.size).all { i -> (pin[i] - '0') == ((pin[i - 1] - '0') + step) % 10 }
}

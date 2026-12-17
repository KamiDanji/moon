package dev.kamidanji.moon.core.backup

/**
 * Rules for the password that protects a backup file.
 *
 * The file can be copied anywhere and guessed at offline with no lockout, so the password is the only thing standing
 * between the file and its contents. A length floor is the one rule that reliably helps; Moon does not try to guess
 * "strength" beyond refusing the obviously weak.
 */
object BackupPassword {
    const val MIN_LENGTH = 10
    const val MAX_LENGTH = 128

    enum class Problem { TooShort, TooLong, Repetitive }

    /** Returns the first rule [password] breaks, or null if it is acceptable. Length counts characters, not bytes. */
    fun validate(password: CharArray): Problem? = when {
        password.size < MIN_LENGTH -> Problem.TooShort
        password.size > MAX_LENGTH -> Problem.TooLong
        password.all { it == password[0] } -> Problem.Repetitive
        else -> null
    }
}

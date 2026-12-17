package dev.kamidanji.moon.core.common

/**
 * Supplies the raw key material used to open the encrypted database.
 *
 * Implementations live in `core:security`. The database module only sees this interface, so it can
 * never obtain a key from anywhere else (for example a PIN or a hardcoded constant).
 */
fun interface DatabaseKeyProvider {
    /**
     * Returns a **fresh copy** of the database key. The caller owns the array and should wipe it
     * once it is no longer needed.
     *
     * @throws DatabaseLockedException if the app is locked and the key is not available.
     */
    fun getDatabaseKey(): ByteArray
}

/** Thrown when the database key is requested while the app is locked. */
class DatabaseLockedException(message: String = "Database key is unavailable while the app is locked") :
    IllegalStateException(message)

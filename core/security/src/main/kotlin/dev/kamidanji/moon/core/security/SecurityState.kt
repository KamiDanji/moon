package dev.kamidanji.moon.core.security

/** Why the security layer refuses to continue without an explicit reset. */
enum class RecoveryReason {
    /** Key material is gone or unusable (wiped Keystore, restored to another device), or an encrypted database exists but its key records do not. */
    KeysLost,

    /** A stored security record is corrupt, truncated or inconsistent. */
    DataCorrupt,
}

/** Overall state of app security. The app always starts in [Locked] (or [Uninitialized] on first run). */
sealed interface SecurityState {
    /** No PIN or database key exists yet: first-run setup is required. */
    data object Uninitialized : SecurityState

    /** Set up, but the database key is not in memory. */
    data object Locked : SecurityState

    /** The database key is in memory and the database may be opened. */
    data object Unlocked : SecurityState

    /**
     * The database key cannot be recovered. Nothing is regenerated automatically: the only way out is
     * [DatabaseKeyManager.eraseAndReset], which destroys all stored data and must be confirmed by the user.
     */
    data class RecoveryRequired(val reason: RecoveryReason) : SecurityState
}

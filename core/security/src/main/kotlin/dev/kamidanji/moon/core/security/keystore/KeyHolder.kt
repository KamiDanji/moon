package dev.kamidanji.moon.core.security.keystore

import java.util.concurrent.atomic.AtomicReference

/**
 * Holds the unwrapped database key while the app is unlocked, and nowhere else.
 * Callers only ever get copies; [clear] overwrites the held array with zeros.
 * (The JVM cannot guarantee that no other copy exists in memory; see docs/SECURITY.md.)
 */
internal class KeyHolder {
    private val held = AtomicReference<ByteArray?>(null)

    val isHolding: Boolean get() = held.get() != null

    /** Takes ownership of [key] (the caller must not use it afterwards) and wipes any previous key. */
    fun set(key: ByteArray) {
        held.getAndSet(key)?.fill(0)
    }

    /** A fresh copy that the caller owns and should wipe, or null while locked. */
    fun copy(): ByteArray? = held.get()?.copyOf()

    fun clear() {
        held.getAndSet(null)?.fill(0)
    }
}

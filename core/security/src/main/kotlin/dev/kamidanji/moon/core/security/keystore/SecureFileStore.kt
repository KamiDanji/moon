package dev.kamidanji.moon.core.security.keystore

import android.content.Context
import android.util.AtomicFile
import java.io.File
import java.io.IOException

/** The records Moon stores. Each is opaque bytes produced by the codecs in the `pure` package. */
internal enum class StoreFile(val fileName: String) {
    PinWrappedKey("db-key.pin.v1"),
    BiometricWrappedKey("db-key.bio.v1"),
    PinVerifier("pin-verifier.v1"),
    Throttle("throttle.v1"),
    AutoLock("auto-lock.v1"),
    Reminders("reminders.v1"),
}

/**
 * Crash-safe storage for security records, in the app's private `noBackupFilesDir` (excluded from
 * backup and device transfer). Writes are atomic and synced (write-new-then-rename). Nothing here goes
 * through DataStore or SharedPreferences. None of these files hold a plaintext secret: they contain
 * Keystore-wrapped keys, a Keystore-peppered verifier and throttle counters.
 */
internal class SecureFileStore(private val directory: File) {
    constructor(context: Context) : this(File(context.noBackupFilesDir, DIRECTORY))

    fun write(file: StoreFile, bytes: ByteArray) {
        if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) throw IOException("cannot create store directory")
        val atomic = atomic(file)
        val out = atomic.startWrite()
        try {
            out.write(bytes)
            atomic.finishWrite(out)
        } catch (e: IOException) {
            atomic.failWrite(out)
            throw e
        }
    }

    /** Returns null if the record does not exist. */
    fun read(file: StoreFile): ByteArray? {
        val atomic = atomic(file)
        if (!atomic.baseFile.exists() && !File(atomic.baseFile.path + ".new").exists()) return null
        return atomic.readFully()
    }

    fun exists(file: StoreFile): Boolean = read(file) != null

    fun delete(file: StoreFile) = atomic(file).delete()

    fun deleteAll() {
        StoreFile.entries.forEach(::delete)
        directory.delete() // only succeeds when empty
    }

    private fun atomic(file: StoreFile) = AtomicFile(File(directory, file.fileName))

    companion object {
        const val DIRECTORY = "moon-security"
    }
}

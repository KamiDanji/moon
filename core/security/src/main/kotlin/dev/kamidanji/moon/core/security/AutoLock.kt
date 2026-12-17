package dev.kamidanji.moon.core.security

import android.content.Context
import dev.kamidanji.moon.core.security.keystore.SecureFileStore
import dev.kamidanji.moon.core.security.keystore.StoreFile
import dev.kamidanji.moon.core.security.pure.AutoLockCodec
import dev.kamidanji.moon.core.security.pure.BlobFormatException
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** How long the app may stay in the background before it locks. */
enum class AutoLockTimeout(val millis: Long) {
    Immediately(0),
    OneMinute(60_000),
}

/** Persisted auto-lock preference. Not sensitive, but kept beside the other records (never in DataStore). */
class AutoLockSettings internal constructor(private val store: SecureFileStore) {
    constructor(context: Context, config: SecurityConfig = SecurityConfig()) : this(config.createStore(context))

    /** Defaults to [AutoLockTimeout.OneMinute] when nothing valid is stored. */
    fun get(): AutoLockTimeout = try {
        store.read(StoreFile.AutoLock)?.let(AutoLockCodec::decode) ?: DEFAULT
    } catch (_: BlobFormatException) {
        DEFAULT
    } catch (_: IOException) {
        DEFAULT
    }

    fun set(timeout: AutoLockTimeout) = store.write(StoreFile.AutoLock, AutoLockCodec.encode(timeout))

    companion object {
        val DEFAULT = AutoLockTimeout.OneMinute
    }
}

/**
 * Locks the app when it has been in the background for the configured time.
 *
 * Two mechanisms work together: a timer while the app is backgrounded, and a check against the
 * monotonic clock (which keeps counting during deep sleep) when the app returns to the foreground.
 * Either one is enough, so a frozen or suspended process cannot stay unlocked past the timeout.
 */
class AutoLockController(
    private val manager: DatabaseKeyManager,
    private val timeout: () -> AutoLockTimeout,
    private val elapsedRealtimeMs: () -> Long,
    private val scope: CoroutineScope,
) {
    private var backgroundedAt: Long? = null
    private var timer: Job? = null

    fun onBackgrounded() {
        timer?.cancel()
        backgroundedAt = elapsedRealtimeMs()
        val limit = timeout().millis
        if (limit == 0L) {
            manager.lock()
        } else {
            timer = scope.launch {
                delay(limit)
                manager.lock()
            }
        }
    }

    fun onForegrounded() {
        timer?.cancel()
        timer = null
        val since = backgroundedAt ?: return
        backgroundedAt = null
        if (elapsedRealtimeMs() - since >= timeout().millis) manager.lock()
    }
}

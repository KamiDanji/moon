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
 *
 * One bounded exception: while the system file picker is on top (export/import), Moon is necessarily in the
 * background. [systemPickerOpened] makes the limit at least [PICKER_GRACE_MS] so the picker does not lock the app out
 * of its own flow, even with "Immediately". The allowance ends when the picker returns ([systemPickerClosed]) and
 * expires on its own [PICKER_GRACE_EXPIRY_MS] after it began, so it can never linger.
 */
class AutoLockController(
    private val manager: DatabaseKeyManager,
    private val timeout: () -> AutoLockTimeout,
    private val elapsedRealtimeMs: () -> Long,
    private val scope: CoroutineScope,
) {
    private var backgroundedAt: Long? = null
    private var backgroundHadAllowance = false
    private var timer: Job? = null
    private var graceUntil: Long = 0

    fun systemPickerOpened() { graceUntil = elapsedRealtimeMs() + PICKER_GRACE_EXPIRY_MS }

    fun systemPickerClosed() { graceUntil = 0 }

    private fun allowanceActive() = elapsedRealtimeMs() < graceUntil

    private fun limit(withAllowance: Boolean): Long {
        val base = timeout().millis
        return if (withAllowance) maxOf(base, PICKER_GRACE_MS) else base
    }

    fun onBackgrounded() {
        timer?.cancel()
        backgroundedAt = elapsedRealtimeMs()
        backgroundHadAllowance = allowanceActive()
        val limit = limit(backgroundHadAllowance)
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
        // The setting is read again on return, as before: tightening it while backgrounded takes effect.
        if (elapsedRealtimeMs() - since >= limit(backgroundHadAllowance)) manager.lock()
    }

    companion object {
        /** How long the app may wait in the background behind the system file picker. */
        const val PICKER_GRACE_MS = 120_000L

        /** After this long the allowance is void even if [systemPickerClosed] never came. */
        const val PICKER_GRACE_EXPIRY_MS = 300_000L
    }
}

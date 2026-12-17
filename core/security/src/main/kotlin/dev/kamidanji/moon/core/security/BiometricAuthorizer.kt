package dev.kamidanji.moon.core.security

import android.content.Context
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import javax.crypto.Cipher
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

/** Whether a strong biometric can be used right now, as reported by Android. */
enum class BiometricAvailability {
    Available,
    NoneEnrolled,
    NoHardware,
    TemporarilyUnavailable,
    Unsupported,
}

/** What happened when the user was asked to authenticate with a biometric. */
sealed interface BiometricAuthOutcome {
    /** A strong biometric succeeded. [cipher] is now authorised for exactly one operation. */
    class Authenticated(val cipher: Cipher) : BiometricAuthOutcome

    /** The user dismissed the prompt or used the negative button. */
    data object Cancelled : BiometricAuthOutcome

    /** Too many failed biometric attempts; Android has locked biometrics (temporarily or until the PIN/password is used). */
    data object SystemLockout : BiometricAuthOutcome

    /** Any other BiometricPrompt error. [code] is the BiometricPrompt.ERROR_* value. */
    data class Error(val code: Int) : BiometricAuthOutcome
}

/**
 * Shows a biometric prompt bound to [cipher] and reports the result.
 *
 * The manager never sees the prompt UI. The cipher is bound to a Keystore key that Android only lets
 * finish after a fresh strong-biometric success, so the unwrap cannot happen without it.
 */
fun interface BiometricAuthorizer {
    suspend fun authorize(cipher: Cipher): BiometricAuthOutcome
}

/**
 * The production [BiometricAuthorizer], backed by AndroidX BiometricPrompt.
 *
 * Strong biometrics only, no device-credential fallback (device credentials are deliberately not a way
 * to unlock Moon or reset its PIN). Must be created for a resumed [FragmentActivity]; the prompt is shown on
 * the main thread.
 */
class BiometricPromptAuthorizer(
    private val activity: FragmentActivity,
    private val title: String,
    private val subtitle: String? = null,
    private val cancelText: String,
) : BiometricAuthorizer {

    override suspend fun authorize(cipher: Cipher): BiometricAuthOutcome = suspendCancellableCoroutine { continuation ->
        val executor = ContextCompat.getMainExecutor(activity)
        val prompt = java.util.concurrent.atomic.AtomicReference<BiometricPrompt?>(null)
        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                val authorised = result.cryptoObject?.cipher
                if (continuation.isActive) {
                    continuation.resume(if (authorised != null) BiometricAuthOutcome.Authenticated(authorised) else BiometricAuthOutcome.Error(-1))
                }
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                if (!continuation.isActive) return
                continuation.resume(
                    when (errorCode) {
                        BiometricPrompt.ERROR_USER_CANCELED,
                        BiometricPrompt.ERROR_NEGATIVE_BUTTON,
                        BiometricPrompt.ERROR_CANCELED,
                        -> BiometricAuthOutcome.Cancelled
                        BiometricPrompt.ERROR_LOCKOUT,
                        BiometricPrompt.ERROR_LOCKOUT_PERMANENT,
                        -> BiometricAuthOutcome.SystemLockout
                        else -> BiometricAuthOutcome.Error(errorCode)
                    },
                )
            }
            // onAuthenticationFailed (one unrecognised finger): the prompt stays open and the user may retry.
        }
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .apply { subtitle?.let(::setSubtitle) }
            .setNegativeButtonText(cancelText)
            .setAllowedAuthenticators(BIOMETRIC_STRONG)
            .setConfirmationRequired(false)
            .build()
        activity.runOnUiThread {
            val created = BiometricPrompt(activity, executor, callback)
            prompt.set(created)
            created.authenticate(info, BiometricPrompt.CryptoObject(cipher))
        }
        continuation.invokeOnCancellation { activity.runOnUiThread { prompt.get()?.cancelAuthentication() } }
    }
}

internal fun biometricAvailability(context: Context): BiometricAvailability =
    when (BiometricManager.from(context).canAuthenticate(BIOMETRIC_STRONG)) {
        BiometricManager.BIOMETRIC_SUCCESS -> BiometricAvailability.Available
        BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> BiometricAvailability.NoneEnrolled
        BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE -> BiometricAvailability.NoHardware
        BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE -> BiometricAvailability.TemporarilyUnavailable
        else -> BiometricAvailability.Unsupported
    }

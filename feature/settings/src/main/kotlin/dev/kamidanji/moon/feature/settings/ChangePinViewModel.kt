package dev.kamidanji.moon.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.kamidanji.moon.core.common.ChangePinResult
import dev.kamidanji.moon.core.common.NewPinProblem
import dev.kamidanji.moon.core.common.PinLimits
import dev.kamidanji.moon.core.common.SecuritySettings
import kotlin.math.ceil
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Changing the PIN takes three entries: the [Current] PIN, then the [New] one, then the new one again to [Confirm] it. */
enum class ChangePinStep { Current, New, Confirm }

sealed interface ChangePinMessage {
    data class WrongCurrent(val attemptsBeforeLockout: Int) : ChangePinMessage
    data object LockedOut : ChangePinMessage
    data class InvalidNew(val problem: NewPinProblem) : ChangePinMessage
    data object SameAsCurrent : ChangePinMessage
    data object Mismatch : ChangePinMessage
    data object RecoveryRequired : ChangePinMessage
    data object Failed : ChangePinMessage
}

/** What the change-PIN screen renders. It carries the *number* of digits entered, never the digits. */
data class ChangePinUiState(
    /** True while the change-PIN screen is open. */
    val active: Boolean = false,
    val step: ChangePinStep = ChangePinStep.Current,
    val pinLength: Int = 0,
    val message: ChangePinMessage? = null,
    val busy: Boolean = false,
    val lockoutSeconds: Int = 0,
    /** True after a successful change, until dismissed or a new change is started. */
    val changed: Boolean = false,
) {
    val canSubmit: Boolean get() = active && !busy && lockoutSeconds == 0 && pinLength >= PinLimits.MIN_LENGTH
}

/**
 * Drives the change-PIN flow inside Settings.
 *
 * Digits live only in private [CharArray]s that are zeroed after use, on cancel and when this is cleared; UI state
 * holds just the length. All PIN decisions are made by [SecuritySettings.changePin]; the rules are never repeated
 * here, so a refused new PIN simply returns to the "new PIN" step with the reason.
 */
class ChangePinViewModel(private val settings: SecuritySettings) : ViewModel() {
    private val buffer = CharArray(PinLimits.MAX_LENGTH)
    private var length = 0
    private var current: CharArray? = null
    private var newPin: CharArray? = null
    private var tickJob: Job? = null

    /** Set when the screen was left while the change was being written; the arrays are wiped when that call returns. */
    private var cancelWhenDone = false

    private val _state = MutableStateFlow(ChangePinUiState())
    val uiState: StateFlow<ChangePinUiState> = _state.asStateFlow()

    fun start() {
        if (_state.value.busy) return
        wipeAll()
        tickJob?.cancel()
        cancelWhenDone = false
        _state.value = ChangePinUiState(active = true)
    }

    fun onDigit(digit: Char) {
        val s = _state.value
        if (!s.active || s.busy || s.lockoutSeconds > 0 || length >= buffer.size || digit !in '0'..'9') return
        buffer[length++] = digit
        _state.update { it.copy(pinLength = length, message = null) }
    }

    fun onBackspace() {
        val s = _state.value
        if (!s.active || s.busy || length == 0) return
        buffer[--length] = '\u0000'
        _state.update { it.copy(pinLength = length, message = null) }
    }

    /** One step back; from the first step it closes the screen. */
    fun onBack() {
        val s = _state.value
        if (!s.active || s.busy) return
        when (s.step) {
            ChangePinStep.Current -> cancel()
            ChangePinStep.New -> { wipeAll(); _state.update { it.copy(step = ChangePinStep.Current, pinLength = 0, message = null) } }
            ChangePinStep.Confirm -> {
                newPin?.fill('\u0000'); newPin = null
                wipeBuffer()
                _state.update { it.copy(step = ChangePinStep.New, pinLength = 0, message = null) }
            }
        }
    }

    /** Closes the screen and wipes everything typed. Safe to call at any time, including when leaving Settings. */
    fun cancel() {
        if (_state.value.busy) { cancelWhenDone = true; return }
        wipeAll()
        tickJob?.cancel()
        _state.update { it.copy(active = false, step = ChangePinStep.Current, pinLength = 0, message = null, lockoutSeconds = 0) }
    }

    fun dismissChanged() = _state.update { it.copy(changed = false) }

    /** The main button: Continue / Continue / Change PIN, depending on the step. */
    fun onSubmit() {
        val s = _state.value
        if (!s.canSubmit) return
        when (s.step) {
            ChangePinStep.Current -> {
                current = buffer.copyOf(length)
                wipeBuffer()
                _state.update { it.copy(step = ChangePinStep.New, pinLength = 0, message = null) }
            }
            ChangePinStep.New -> {
                newPin = buffer.copyOf(length)
                wipeBuffer()
                _state.update { it.copy(step = ChangePinStep.Confirm, pinLength = 0, message = null) }
            }
            ChangePinStep.Confirm -> confirm()
        }
    }

    private fun confirm() {
        val first = newPin
        val second = buffer.copyOf(length)
        wipeBuffer()
        if (first == null || !first.contentEquals(second)) {
            second.fill('\u0000')
            newPin?.fill('\u0000'); newPin = null
            _state.update { it.copy(step = ChangePinStep.New, pinLength = 0, message = ChangePinMessage.Mismatch) }
            return
        }
        second.fill('\u0000')
        val now = current ?: return
        _state.update { it.copy(pinLength = 0, busy = true, message = null) }
        viewModelScope.launch {
            var keepCurrent = false
            try {
                keepCurrent = apply(settings.changePin(now, first))
            } finally {
                // Only after the call has returned: the arrays must not change while the key manager is using them.
                first.fill('\u0000'); newPin = null
                if (!keepCurrent) { now.fill('\u0000'); current = null }
                _state.update { it.copy(busy = false) }
                if (cancelWhenDone) { cancelWhenDone = false; cancel() }
            }
        }
    }

    /** Shows the outcome. Returns true if the current PIN should be kept for another try at the new PIN. */
    private fun apply(result: ChangePinResult): Boolean {
        when (result) {
            ChangePinResult.Success -> {
                tickJob?.cancel()
                _state.update { it.copy(active = false, step = ChangePinStep.Current, message = null, changed = true) }
            }
            // The current PIN was not rejected, so keep it and ask only for a different new PIN.
            is ChangePinResult.InvalidNewPin -> { backToNew(ChangePinMessage.InvalidNew(result.problem)); return true }
            ChangePinResult.SameAsCurrent -> { backToNew(ChangePinMessage.SameAsCurrent); return true }
            is ChangePinResult.WrongCurrentPin -> backToCurrent(ChangePinMessage.WrongCurrent(result.attemptsBeforeLockout))
            is ChangePinResult.LockedOut -> { backToCurrent(null); startLockout(result.retryAfterMillis) }
            ChangePinResult.RecoveryRequired -> backToCurrent(ChangePinMessage.RecoveryRequired)
            ChangePinResult.Failed -> backToCurrent(ChangePinMessage.Failed)
        }
        return false
    }

    private fun backToNew(message: ChangePinMessage) {
        _state.update { it.copy(step = ChangePinStep.New, pinLength = 0, message = message) }
    }

    private fun backToCurrent(message: ChangePinMessage?) {
        _state.update { it.copy(step = ChangePinStep.Current, pinLength = 0, message = message) }
    }

    private fun startLockout(millis: Long) {
        tickJob?.cancel()
        tickJob = viewModelScope.launch {
            var remaining = ceil(millis / 1000.0).toInt().coerceAtLeast(1)
            while (remaining > 0) {
                _state.update { it.copy(lockoutSeconds = remaining, message = ChangePinMessage.LockedOut) }
                delay(1_000)
                remaining--
            }
            _state.update { it.copy(lockoutSeconds = 0, message = null) }
        }
    }

    private fun wipeBuffer() {
        buffer.fill('\u0000')
        length = 0
    }

    private fun wipeAll() {
        wipeBuffer()
        current?.fill('\u0000'); current = null
        newPin?.fill('\u0000'); newPin = null
    }

    override fun onCleared() {
        // viewModelScope is cancelled before this, and a running changePin call finishes before its finally block runs.
        if (!_state.value.busy) wipeAll()
    }

    companion object {
        fun factory(settings: SecuritySettings) = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = ChangePinViewModel(settings) as T
        }
    }
}

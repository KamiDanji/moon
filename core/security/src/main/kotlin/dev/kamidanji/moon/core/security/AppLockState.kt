package dev.kamidanji.moon.core.security

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class LockState { Locked, Unlocked }

/** Observable lock state of the app. The app always starts [LockState.Locked]. */
interface AppLockState {
    val state: StateFlow<LockState>
    fun lock()
    fun markUnlocked()
}

class InMemoryAppLockState : AppLockState {
    private val _state = MutableStateFlow(LockState.Locked)
    override val state: StateFlow<LockState> = _state.asStateFlow()
    override fun lock() { _state.value = LockState.Locked }
    override fun markUnlocked() { _state.value = LockState.Unlocked }
}

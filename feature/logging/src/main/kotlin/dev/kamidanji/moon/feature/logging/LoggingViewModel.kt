package dev.kamidanji.moon.feature.logging

import androidx.lifecycle.ViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** What the Logging screen shows. Only the empty placeholder exists until tracking is built. */
data class LoggingUiState(val isEmpty: Boolean = true)

class LoggingViewModel : ViewModel() {
    private val _uiState = MutableStateFlow(LoggingUiState())
    val uiState: StateFlow<LoggingUiState> = _uiState.asStateFlow()
}

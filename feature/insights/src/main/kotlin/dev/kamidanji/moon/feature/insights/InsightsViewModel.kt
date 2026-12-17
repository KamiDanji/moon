package dev.kamidanji.moon.feature.insights

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.kamidanji.moon.domain.cycle.CycleUseCases
import dev.kamidanji.moon.domain.cycle.InsightsSummary
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** What the Insights screen shows. */
sealed interface InsightsUiState {
    /** Waiting for the first data (the encrypted database is still opening). */
    data object Loading : InsightsUiState

    data object Failed : InsightsUiState

    /** Nothing has been logged yet. */
    data object Empty : InsightsUiState

    data class Ready(val summary: InsightsSummary) : InsightsUiState
}

@OptIn(ExperimentalCoroutinesApi::class)
class InsightsViewModel(private val useCases: CycleUseCases) : ViewModel() {
    private val today = MutableStateFlow(useCases.today())

    val uiState: StateFlow<InsightsUiState> = today
        .flatMapLatest { day ->
            useCases.observeInsights(day).map<_, InsightsUiState> { if (it.isEmpty) InsightsUiState.Empty else InsightsUiState.Ready(it) }
        }
        .catch { emit(InsightsUiState.Failed) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), InsightsUiState.Loading)

    /** Call when the screen comes back to the front, so the windows are right after midnight. */
    fun refreshToday() {
        today.value = useCases.today()
    }

    companion object {
        fun factory(useCases: CycleUseCases) = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = InsightsViewModel(useCases) as T
        }
    }
}

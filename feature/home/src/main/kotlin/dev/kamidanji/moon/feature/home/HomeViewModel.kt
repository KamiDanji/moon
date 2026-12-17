package dev.kamidanji.moon.feature.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.kamidanji.moon.domain.cycle.CycleDay
import dev.kamidanji.moon.domain.cycle.CyclePrediction
import dev.kamidanji.moon.domain.cycle.CycleUseCases
import dev.kamidanji.moon.domain.cycle.Period
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** What the Home screen shows. */
sealed interface HomeUiState {
    /** Waiting for the first data (the encrypted database is still opening). */
    data object Loading : HomeUiState

    data object Failed : HomeUiState

    data class Ready(
        val today: LocalDate,
        /** Today's record, or null if today has not been logged. A logged no-bleeding day is non-null. */
        val todayLog: CycleDay?,
        /** The most recent period in the whole history, or null if there never was one. */
        val lastPeriod: Period?,
        /** An estimate of the next period, or null when there are fewer than two complete cycles. */
        val estimate: CyclePrediction? = null,
    ) : HomeUiState {
        /** 1-based day of the period if today is inside the most recent one. */
        val periodDayToday: Int? get() = lastPeriod?.takeIf { today in it }?.let { (ChronoUnit.DAYS.between(it.start, today) + 1).toInt() }

        /** Whole days since the most recent period started, when it is over. */
        val daysSincePeriodStarted: Int? get() = lastPeriod?.takeIf { today !in it }?.let { ChronoUnit.DAYS.between(it.start, today).toInt() }
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class HomeViewModel(private val useCases: CycleUseCases) : ViewModel() {
    private val today = MutableStateFlow(useCases.today())

    val uiState: StateFlow<HomeUiState> = today
        .flatMapLatest { day ->
            useCases.observeHomeSummary(day).map<_, HomeUiState> { HomeUiState.Ready(it.today, it.todayLog, it.mostRecentPeriod, it.estimate) }
        }
        .catch { emit(HomeUiState.Failed) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HomeUiState.Loading)

    /** Call when the screen comes back to the front, so "today" is right after midnight. */
    fun refreshToday() {
        today.value = useCases.today()
    }

    companion object {
        fun factory(useCases: CycleUseCases) = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = HomeViewModel(useCases) as T
        }
    }
}

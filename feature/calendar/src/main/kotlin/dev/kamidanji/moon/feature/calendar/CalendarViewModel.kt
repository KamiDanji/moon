package dev.kamidanji.moon.feature.calendar

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.kamidanji.moon.domain.cycle.CalendarMonth
import dev.kamidanji.moon.domain.cycle.CycleDay
import dev.kamidanji.moon.domain.cycle.CycleUseCases
import java.time.LocalDate
import java.time.YearMonth
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

data class CalendarUiState(
    val month: YearMonth,
    val today: LocalDate,
    val selected: LocalDate? = null,
    /** Null until the month's data has arrived. */
    val data: CalendarMonth? = null,
    val failed: Boolean = false,
) {
    val loading: Boolean get() = data == null && !failed

    /** The record for the selected date, or null if it was never logged. */
    val selectedDay: CycleDay? get() = selected?.let { data?.days?.get(it) }
}

@OptIn(ExperimentalCoroutinesApi::class)
class CalendarViewModel(private val useCases: CycleUseCases) : ViewModel() {
    private val today = MutableStateFlow(useCases.today())
    private val month = MutableStateFlow(YearMonth.from(useCases.today()))
    private val selected = MutableStateFlow<LocalDate?>(null)

    private val monthData = month.flatMapLatest { m ->
        useCases.observeCalendarMonth(m).map<CalendarMonth, Result<CalendarMonth>> { Result.success(it) }
            .catch { emit(Result.failure(it)) }
    }

    val uiState: StateFlow<CalendarUiState> = combine(month, today, selected, monthData) { m, t, s, result ->
        // While the new month is loading, flatMapLatest may still hand us the previous month's data; ignore it.
        val data = result.getOrNull()?.takeIf { it.month == m }
        CalendarUiState(month = m, today = t, selected = s, data = data, failed = result.isFailure)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CalendarUiState(month.value, today.value))

    fun previousMonth() = showMonth(month.value.minusMonths(1))
    fun nextMonth() = showMonth(month.value.plusMonths(1))
    fun goToToday() {
        today.value = useCases.today()
        showMonth(YearMonth.from(today.value))
        selected.value = today.value
    }

    fun selectDate(date: LocalDate) {
        selected.value = date
    }

    /** Call when the screen comes back to the front, so "today" is right after midnight. */
    fun refreshToday() {
        today.value = useCases.today()
    }

    private fun showMonth(target: YearMonth) {
        if (target == month.value) return
        month.value = target
        selected.value = selected.value?.takeIf { YearMonth.from(it) == target } // a selection in another month is dropped
    }

    companion object {
        fun factory(useCases: CycleUseCases) = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = CalendarViewModel(useCases) as T
        }
    }
}

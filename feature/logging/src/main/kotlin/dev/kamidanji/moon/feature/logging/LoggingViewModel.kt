package dev.kamidanji.moon.feature.logging

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.kamidanji.moon.domain.cycle.CycleDay
import dev.kamidanji.moon.domain.cycle.CycleUseCases
import dev.kamidanji.moon.domain.cycle.FlowIntensity
import dev.kamidanji.moon.domain.cycle.LogDayResult
import dev.kamidanji.moon.domain.cycle.Mood
import dev.kamidanji.moon.domain.cycle.Symptom
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class LoggingMessage { Saved, Cleared, NoteTooLong, DateInFuture, SaveFailed, ClearFailed }

/**
 * The form for one day.
 *
 * [flow] is null until the user chooses one. That is deliberate: a day is only logged when the user says so, and
 * "No flow" ([FlowIntensity.NONE]) is a real choice that records "I checked, no bleeding".
 */
data class LoggingUiState(
    val date: LocalDate,
    val today: LocalDate,
    /** True while the day's existing record is being read. The form is disabled meanwhile. */
    val loading: Boolean = true,
    /** The existing record could not be read. Saving is blocked so it cannot be overwritten blindly. */
    val loadFailed: Boolean = false,
    /** A record for [date] exists in the database. */
    val existing: Boolean = false,
    val flow: FlowIntensity? = null,
    val symptoms: Set<Symptom> = emptySet(),
    val moods: Set<Mood> = emptySet(),
    val note: String = "",
    val dirty: Boolean = false,
    val busy: Boolean = false,
    val message: LoggingMessage? = null,
) {
    val noteTooLong: Boolean get() = note.length > CycleDay.MAX_NOTE_LENGTH
    val canGoNext: Boolean get() = date.isBefore(today)
    val canSave: Boolean get() = !loading && !loadFailed && !busy && flow != null && !noteTooLong && (dirty || !existing)
    val canClear: Boolean get() = !loading && !loadFailed && !busy && existing
}

class LoggingViewModel(private val useCases: CycleUseCases, initialDate: LocalDate? = null) : ViewModel() {
    private val _uiState = MutableStateFlow(
        useCases.today().let { today -> LoggingUiState(date = initialDate?.coerceAtMost(today) ?: today, today = today) },
    )
    val uiState: StateFlow<LoggingUiState> = _uiState.asStateFlow()
    private var loadJob: Job? = null

    init {
        load(_uiState.value.date)
    }

    /** Shows [date] (never later than today). Unsaved edits to the previous day are discarded. */
    fun showDate(date: LocalDate) {
        val today = useCases.today()
        val target = date.coerceAtMost(today)
        if (target == _uiState.value.date && !_uiState.value.loadFailed) {
            _uiState.update { it.copy(today = today) }
            return
        }
        _uiState.update { it.copy(today = today) }
        load(target)
    }

    fun previousDay() = showDate(_uiState.value.date.minusDays(1))
    fun nextDay() = if (_uiState.value.canGoNext) showDate(_uiState.value.date.plusDays(1)) else Unit

    fun setFlow(flow: FlowIntensity) = edit { it.copy(flow = flow) }
    fun toggleSymptom(symptom: Symptom) = edit { it.copy(symptoms = it.symptoms.toggle(symptom)) }
    fun toggleMood(mood: Mood) = edit { it.copy(moods = it.moods.toggle(mood)) }
    fun setNote(note: String) = edit { it.copy(note = note) }
    fun dismissMessage() = _uiState.update { it.copy(message = null) }

    fun save() {
        val state = _uiState.value
        val flow = state.flow
        if (!state.canSave || flow == null) return
        val day = CycleDay(state.date, flow, state.symptoms, state.moods, state.note)
        launchBusy(onError = LoggingMessage.SaveFailed) {
            val message = when (useCases.logDay(day)) {
                LogDayResult.Saved -> LoggingMessage.Saved
                LogDayResult.NoteTooLong -> LoggingMessage.NoteTooLong
                LogDayResult.DateInFuture -> LoggingMessage.DateInFuture
            }
            _uiState.update {
                if (message == LoggingMessage.Saved) it.copy(existing = true, dirty = false, message = message) else it.copy(message = message)
            }
        }
    }

    /** Removes the record for this day, returning it to "not logged". The UI asks for confirmation first. */
    fun clear() {
        val state = _uiState.value
        if (!state.canClear) return
        launchBusy(onError = LoggingMessage.ClearFailed) {
            useCases.clearDay(state.date)
            _uiState.update {
                it.copy(existing = false, flow = null, symptoms = emptySet(), moods = emptySet(), note = "", dirty = false, message = LoggingMessage.Cleared)
            }
        }
    }

    private fun load(date: LocalDate) {
        loadJob?.cancel()
        _uiState.update {
            LoggingUiState(date = date, today = it.today, loading = true)
        }
        loadJob = viewModelScope.launch {
            try {
                val day = useCases.observeDay(date).first()
                _uiState.update {
                    if (it.date != date) it else it.copy(
                        loading = false, existing = day != null, flow = day?.flow,
                        symptoms = day?.symptoms.orEmpty(), moods = day?.moods.orEmpty(), note = day?.note.orEmpty(),
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _uiState.update { if (it.date != date) it else it.copy(loading = false, loadFailed = true) }
            }
        }
    }

    private fun edit(change: (LoggingUiState) -> LoggingUiState) {
        _uiState.update { if (it.loading || it.loadFailed || it.busy) it else change(it).copy(dirty = true, message = null) }
    }

    private fun launchBusy(onError: LoggingMessage, block: suspend () -> Unit) {
        _uiState.update { it.copy(busy = true, message = null) }
        viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _uiState.update { it.copy(message = onError) }
            } finally {
                _uiState.update { it.copy(busy = false) }
            }
        }
    }

    private fun <T> Set<T>.toggle(item: T): Set<T> = if (item in this) this - item else this + item

    companion object {
        fun factory(useCases: CycleUseCases, initialDate: LocalDate?) = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = LoggingViewModel(useCases, initialDate) as T
        }
    }
}

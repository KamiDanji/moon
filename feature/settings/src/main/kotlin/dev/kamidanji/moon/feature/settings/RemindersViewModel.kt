package dev.kamidanji.moon.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.kamidanji.moon.core.common.ReminderPrefs
import dev.kamidanji.moon.core.common.ReminderSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** What the reminders card shows. */
data class RemindersUiState(
    val loaded: Boolean = false,
    val prefs: ReminderPrefs = ReminderPrefs(),
    /** True when the last save did not work, so the switch the user pressed did not change. */
    val saveFailed: Boolean = false,
)

/**
 * Saves the reminder choices. It knows nothing about permissions: the screen asks for the notification permission
 * first and only calls a setter that turns a reminder on once it is granted.
 */
class RemindersViewModel(private val reminders: ReminderSettings) : ViewModel() {
    private val _uiState = MutableStateFlow(RemindersUiState())
    val uiState: StateFlow<RemindersUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            val prefs = runCatching { reminders.load() }.getOrDefault(ReminderPrefs())
            _uiState.value = RemindersUiState(loaded = true, prefs = prefs)
        }
    }

    fun setDailyEnabled(enabled: Boolean) = change { it.copy(dailyEnabled = enabled) }

    fun setDailyTime(minuteOfDay: Int) = change { it.copy(dailyMinuteOfDay = minuteOfDay.coerceIn(0, ReminderPrefs.MAX_MINUTE_OF_DAY)) }

    fun setHeadsUpEnabled(enabled: Boolean) = change { it.copy(headsUpEnabled = enabled) }

    fun setLeadDays(days: Int) = change { it.copy(headsUpLeadDays = days.coerceIn(ReminderPrefs.MIN_LEAD_DAYS, ReminderPrefs.MAX_LEAD_DAYS)) }

    /** Called when the system refused the permission: nothing is switched on. */
    fun dismissSaveFailed() {
        _uiState.value = _uiState.value.copy(saveFailed = false)
    }

    private fun change(change: (ReminderPrefs) -> ReminderPrefs) {
        viewModelScope.launch {
            try {
                val saved = reminders.update(change)
                _uiState.value = _uiState.value.copy(prefs = saved, saveFailed = false)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                _uiState.value = _uiState.value.copy(saveFailed = true)
            }
        }
    }

    companion object {
        fun factory(reminders: ReminderSettings) = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = RemindersViewModel(reminders) as T
        }
    }
}

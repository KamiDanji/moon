package dev.kamidanji.moon.feature.calendar

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.kamidanji.moon.core.designsystem.MoonEmptyState
import dev.kamidanji.moon.core.designsystem.MoonScreen

/** Entry point used by the app's navigation: connects the screen to its ViewModel. */
@Composable
fun CalendarRoute(calendarViewModel: CalendarViewModel = viewModel()) {
    val state by calendarViewModel.uiState.collectAsStateWithLifecycle()
    CalendarScreen(state)
}

@Composable
fun CalendarScreen(state: CalendarUiState) {
    MoonScreen(title = stringResource(R.string.calendar_title)) {
        if (state.isEmpty) {
            MoonEmptyState(
                icon = Icons.Filled.DateRange,
                title = stringResource(R.string.calendar_empty_title),
                message = stringResource(R.string.calendar_empty_message),
            )
        }
    }
}

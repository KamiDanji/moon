package dev.kamidanji.moon.feature.logging

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.kamidanji.moon.core.designsystem.MoonEmptyState
import dev.kamidanji.moon.core.designsystem.MoonScreen

/** Entry point used by the app's navigation: connects the screen to its ViewModel. */
@Composable
fun LoggingRoute(loggingViewModel: LoggingViewModel = viewModel()) {
    val state by loggingViewModel.uiState.collectAsStateWithLifecycle()
    LoggingScreen(state)
}

@Composable
fun LoggingScreen(state: LoggingUiState) {
    MoonScreen(title = stringResource(R.string.logging_title)) {
        if (state.isEmpty) {
            MoonEmptyState(
                icon = Icons.Filled.Edit,
                title = stringResource(R.string.logging_empty_title),
                message = stringResource(R.string.logging_empty_message),
            )
        }
    }
}

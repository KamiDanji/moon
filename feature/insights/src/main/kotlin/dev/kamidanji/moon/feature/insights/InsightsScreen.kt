package dev.kamidanji.moon.feature.insights

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.kamidanji.moon.core.designsystem.MoonEmptyState
import dev.kamidanji.moon.core.designsystem.MoonScreen

/** Entry point used by the app's navigation: connects the screen to its ViewModel. */
@Composable
fun InsightsRoute(insightsViewModel: InsightsViewModel = viewModel()) {
    val state by insightsViewModel.uiState.collectAsStateWithLifecycle()
    InsightsScreen(state)
}

@Composable
fun InsightsScreen(state: InsightsUiState) {
    MoonScreen(title = stringResource(R.string.insights_title)) {
        if (state.isEmpty) {
            MoonEmptyState(
                icon = Icons.Filled.Info,
                title = stringResource(R.string.insights_empty_title),
                message = stringResource(R.string.insights_empty_message),
            )
        }
    }
}

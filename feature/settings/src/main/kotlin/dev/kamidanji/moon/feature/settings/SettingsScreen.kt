package dev.kamidanji.moon.feature.settings

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.kamidanji.moon.core.designsystem.MoonEmptyState
import dev.kamidanji.moon.core.designsystem.MoonScreen

/** Entry point used by the app's navigation: connects the screen to its ViewModel. */
@Composable
fun SettingsRoute(settingsViewModel: SettingsViewModel = viewModel()) {
    val state by settingsViewModel.uiState.collectAsStateWithLifecycle()
    SettingsScreen(state)
}

@Composable
fun SettingsScreen(state: SettingsUiState) {
    MoonScreen(title = stringResource(R.string.settings_title)) {
        if (state.isEmpty) {
            MoonEmptyState(
                icon = Icons.Filled.Settings,
                title = stringResource(R.string.settings_empty_title),
                message = stringResource(R.string.settings_empty_message),
            )
        }
    }
}

package dev.kamidanji.moon.feature.home

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.kamidanji.moon.core.designsystem.MoonEmptyState
import dev.kamidanji.moon.core.designsystem.MoonScreen

/** Entry point used by the app's navigation: connects the screen to its ViewModel. */
@Composable
fun HomeRoute(homeViewModel: HomeViewModel = viewModel()) {
    val state by homeViewModel.uiState.collectAsStateWithLifecycle()
    HomeScreen(state)
}

@Composable
fun HomeScreen(state: HomeUiState) {
    MoonScreen(title = stringResource(R.string.home_title)) {
        if (state.isEmpty) {
            MoonEmptyState(
                icon = Icons.Filled.Home,
                title = stringResource(R.string.home_empty_title),
                message = stringResource(R.string.home_empty_message),
            )
        }
    }
}

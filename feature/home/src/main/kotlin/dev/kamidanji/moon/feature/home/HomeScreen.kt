package dev.kamidanji.moon.feature.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.kamidanji.moon.core.designsystem.MoonCard
import dev.kamidanji.moon.core.designsystem.MoonEmptyState
import dev.kamidanji.moon.core.designsystem.MoonScreen
import dev.kamidanji.moon.core.designsystem.MoonSectionHeader
import dev.kamidanji.moon.core.designsystem.MoonSpacing
import dev.kamidanji.moon.domain.cycle.CycleUseCases
import dev.kamidanji.moon.domain.cycle.CyclePrediction
import dev.kamidanji.moon.domain.cycle.FlowIntensity
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** Entry point used by the app's navigation: connects the screen to its ViewModel. */
@Composable
fun HomeRoute(useCases: CycleUseCases, onLogToday: () -> Unit) {
    val viewModel: HomeViewModel = viewModel(factory = HomeViewModel.factory(useCases))
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.refreshToday() }
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    HomeScreen(state, onLogToday)
}

@Composable
fun HomeScreen(state: HomeUiState, onLogToday: () -> Unit) {
    MoonScreen(title = stringResource(R.string.home_title)) {
        when (state) {
            HomeUiState.Loading -> Text(stringResource(R.string.home_loading), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("home_loading"))
            HomeUiState.Failed -> MoonEmptyState(Icons.Filled.Home, stringResource(R.string.home_failed_title), stringResource(R.string.home_failed_message))
            is HomeUiState.Ready -> Column(verticalArrangement = Arrangement.spacedBy(MoonSpacing.Medium)) {
                TodayCard(state, onLogToday)
                PeriodCard(state)
                state.estimate?.let { EstimateCard(it) }
            }
        }
    }
}

@Composable
private fun TodayCard(state: HomeUiState.Ready, onLogToday: () -> Unit) {
    MoonCard(Modifier.testTag("home_today_card")) {
        MoonSectionHeader(stringResource(R.string.home_today_heading))
        val log = state.todayLog
        if (log == null) {
            Text(stringResource(R.string.home_today_not_logged), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("home_today_status"))
            Button(onClick = onLogToday, modifier = Modifier.fillMaxWidth().padding(top = MoonSpacing.Small).testTag("home_log_today")) {
                Text(stringResource(R.string.home_today_action_log))
            }
        } else {
            Text(stringResource(R.string.home_today_logged), style = MaterialTheme.typography.titleMedium, modifier = Modifier.testTag("home_today_status"))
            Text(stringResource(R.string.home_today_flow, flowLabel(log.flow)), style = MaterialTheme.typography.bodyLarge)
            FilledTonalButton(onClick = onLogToday, modifier = Modifier.fillMaxWidth().padding(top = MoonSpacing.Small).testTag("home_log_today")) {
                Text(stringResource(R.string.home_today_action_edit))
            }
        }
    }
}

@Composable
private fun EstimateCard(estimate: CyclePrediction) {
    MoonCard(Modifier.testTag("home_estimate_card")) {
        MoonSectionHeader(stringResource(R.string.home_estimate_heading))
        Text(
            stringResource(R.string.home_estimate_range, formatDate(estimate.earliest), formatDate(estimate.latest)),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.testTag("home_estimate_range"),
        )
        Text(
            pluralStringResource(R.plurals.home_estimate_basis, estimate.basedOnCycles, estimate.basedOnCycles, estimate.averageCycleDays),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            stringResource(R.string.home_estimate_disclaimer),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun PeriodCard(state: HomeUiState.Ready) {
    MoonCard(Modifier.testTag("home_period_card")) {
        MoonSectionHeader(stringResource(R.string.home_period_heading))
        val period = state.lastPeriod
        if (period == null) {
            Text(stringResource(R.string.home_period_none), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("home_period_none"))
            return@MoonCard
        }
        Text(
            stringResource(R.string.home_period_range, formatDate(period.start), formatDate(period.end)),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.testTag("home_period_range"),
        )
        Text(pluralStringResource(R.plurals.home_period_length, period.lengthDays, period.lengthDays), style = MaterialTheme.typography.bodyLarge)
        state.periodDayToday?.let { Text(stringResource(R.string.home_period_day_today, it), style = MaterialTheme.typography.bodyLarge) }
        state.daysSincePeriodStarted?.let {
            Text(pluralStringResource(R.plurals.home_period_started_ago, it, it), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun flowLabel(flow: FlowIntensity): String = stringResource(
    when (flow) {
        FlowIntensity.NONE -> R.string.home_flow_none
        FlowIntensity.SPOTTING -> R.string.home_flow_spotting
        FlowIntensity.LIGHT -> R.string.home_flow_light
        FlowIntensity.MEDIUM -> R.string.home_flow_medium
        FlowIntensity.HEAVY -> R.string.home_flow_heavy
    },
)

@Composable
private fun formatDate(date: LocalDate): String {
    val locale = LocalConfiguration.current.locales[0]
    return DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale).format(date)
}

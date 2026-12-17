package dev.kamidanji.moon.feature.insights

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.kamidanji.moon.core.designsystem.MoonCard
import dev.kamidanji.moon.core.designsystem.MoonEmptyState
import dev.kamidanji.moon.core.designsystem.MoonScreen
import dev.kamidanji.moon.core.designsystem.MoonSectionHeader
import dev.kamidanji.moon.core.designsystem.MoonSpacing
import dev.kamidanji.moon.domain.cycle.CycleLengthStats
import dev.kamidanji.moon.domain.cycle.CycleUseCases
import dev.kamidanji.moon.domain.cycle.InsightsCalculator
import dev.kamidanji.moon.domain.cycle.InsightsSummary
import dev.kamidanji.moon.domain.cycle.LoggingCoverage
import dev.kamidanji.moon.domain.cycle.Mood
import dev.kamidanji.moon.domain.cycle.PeriodLengthStats
import dev.kamidanji.moon.domain.cycle.Symptom
import dev.kamidanji.moon.domain.cycle.TagCount

/** Entry point used by the app's navigation: connects the screen to its ViewModel. */
@Composable
fun InsightsRoute(useCases: CycleUseCases) {
    val viewModel: InsightsViewModel = viewModel(factory = InsightsViewModel.factory(useCases))
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.refreshToday() }
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    InsightsScreen(state)
}

@Composable
fun InsightsScreen(state: InsightsUiState) {
    MoonScreen(title = stringResource(R.string.insights_title)) {
        when (state) {
            InsightsUiState.Loading -> Text(stringResource(R.string.insights_loading), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("insights_loading"))
            InsightsUiState.Failed -> MoonEmptyState(Icons.Filled.Info, stringResource(R.string.insights_failed_title), stringResource(R.string.insights_failed_message))
            InsightsUiState.Empty -> MoonEmptyState(Icons.Filled.Info, stringResource(R.string.insights_empty_title), stringResource(R.string.insights_empty_message))
            is InsightsUiState.Ready -> Summary(state.summary)
        }
    }
}

@Composable
private fun Summary(summary: InsightsSummary) {
    Column(verticalArrangement = Arrangement.spacedBy(MoonSpacing.Medium)) {
        Text(
            stringResource(R.string.insights_note),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("insights_note"),
        )
        CyclesCard(summary.cycles)
        PeriodsCard(summary.periods)
        TagsCard(
            tag = "insights_symptoms_card",
            heading = stringResource(R.string.insights_symptoms_heading),
            empty = stringResource(R.string.insights_symptoms_none),
            counts = summary.topSymptoms.map { LabelledCount(symptomLabel(it.tag), it.days) },
        )
        TagsCard(
            tag = "insights_moods_card",
            heading = stringResource(R.string.insights_moods_heading),
            empty = stringResource(R.string.insights_moods_none),
            counts = summary.topMoods.map { LabelledCount(moodLabel(it.tag), it.days) },
        )
        CoverageCard(summary.coverage)
    }
}

@Composable
private fun CyclesCard(cycles: CycleLengthStats?) {
    MoonCard(Modifier.testTag("insights_cycles_card")) {
        MoonSectionHeader(stringResource(R.string.insights_cycles_heading))
        if (cycles == null) {
            Text(stringResource(R.string.insights_cycles_need_more), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("insights_cycles_need_more"))
            return@MoonCard
        }
        Text(
            pluralStringResource(R.plurals.insights_average_days, cycles.average, cycles.average),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.testTag("insights_cycles_average"),
        )
        Text(
            stringResource(R.string.insights_range, cycles.shortest, cycles.longest),
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.testTag("insights_cycles_range"),
        )
        Text(stringResource(R.string.insights_bars_caption, cycles.lengths.size), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        val most = cycles.lengths.max()
        cycles.lengths.forEachIndexed { index, days ->
            BarRow(stringResource(R.string.insights_cycle_n, index + 1), days, most, pluralStringResource(R.plurals.insights_days, days, days))
        }
    }
}

@Composable
private fun PeriodsCard(periods: PeriodLengthStats?) {
    MoonCard(Modifier.testTag("insights_periods_card")) {
        MoonSectionHeader(stringResource(R.string.insights_periods_heading))
        if (periods == null) {
            Text(stringResource(R.string.insights_periods_none), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("insights_periods_none"))
            return@MoonCard
        }
        Text(
            pluralStringResource(R.plurals.insights_average_days, periods.average, periods.average),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.testTag("insights_periods_average"),
        )
        Text(stringResource(R.string.insights_range, periods.shortest, periods.longest), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("insights_periods_range"))
        Text(stringResource(R.string.insights_periods_caption), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        val most = periods.lengths.max()
        periods.lengths.forEachIndexed { index, days ->
            BarRow(stringResource(R.string.insights_period_n, index + 1), days, most, pluralStringResource(R.plurals.insights_days, days, days))
        }
    }
}

private data class LabelledCount(val label: String, val days: Int)

@Composable
private fun TagsCard(tag: String, heading: String, empty: String, counts: List<LabelledCount>) {
    MoonCard(Modifier.testTag(tag)) {
        MoonSectionHeader(heading)
        if (counts.isEmpty()) {
            Text(empty, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            return@MoonCard
        }
        Text(
            pluralStringResource(R.plurals.insights_tags_caption, InsightsCalculator.TAG_WINDOW_DAYS, InsightsCalculator.TAG_WINDOW_DAYS),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val most = counts.maxOf { it.days }
        counts.forEach { BarRow(it.label, it.days, most, pluralStringResource(R.plurals.insights_days, it.days, it.days)) }
    }
}

@Composable
private fun CoverageCard(coverage: LoggingCoverage) {
    MoonCard(Modifier.testTag("insights_coverage_card")) {
        MoonSectionHeader(stringResource(R.string.insights_coverage_heading))
        Text(
            stringResource(R.string.insights_coverage_value, coverage.loggedDays, coverage.windowDays),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.testTag("insights_coverage_value"),
        )
        Text(stringResource(R.string.insights_coverage_hint), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * One labelled bar. The bar is only a picture: the label and the value are text, so nothing depends on seeing it,
 * and a screen reader announces the row as one sentence.
 */
@Composable
private fun BarRow(label: String, value: Int, max: Int, valueText: String) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 36.dp).semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MoonSpacing.Small),
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.width(96.dp))
        Box(
            Modifier.weight(1f).height(12.dp).background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(6.dp)),
        ) {
            Box(
                Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(if (max > 0) (value.toFloat() / max).coerceIn(0.04f, 1f) else 0f)
                    .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(6.dp)),
            )
        }
        Text(valueText, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.End, modifier = Modifier.width(72.dp))
    }
}

@Composable
private fun symptomLabel(symptom: Symptom): String = stringResource(
    when (symptom) {
        Symptom.CRAMPS -> R.string.insights_symptom_cramps
        Symptom.HEADACHE -> R.string.insights_symptom_headache
        Symptom.BACK_PAIN -> R.string.insights_symptom_back_pain
        Symptom.BLOATING -> R.string.insights_symptom_bloating
        Symptom.BREAST_TENDERNESS -> R.string.insights_symptom_breast_tenderness
        Symptom.FATIGUE -> R.string.insights_symptom_fatigue
        Symptom.NAUSEA -> R.string.insights_symptom_nausea
        Symptom.ACNE -> R.string.insights_symptom_acne
        Symptom.CRAVINGS -> R.string.insights_symptom_cravings
        Symptom.INSOMNIA -> R.string.insights_symptom_insomnia
    },
)

@Composable
private fun moodLabel(mood: Mood): String = stringResource(
    when (mood) {
        Mood.HAPPY -> R.string.insights_mood_happy
        Mood.CALM -> R.string.insights_mood_calm
        Mood.ENERGETIC -> R.string.insights_mood_energetic
        Mood.ANXIOUS -> R.string.insights_mood_anxious
        Mood.IRRITABLE -> R.string.insights_mood_irritable
        Mood.SAD -> R.string.insights_mood_sad
        Mood.LOW -> R.string.insights_mood_low
        Mood.EMOTIONAL -> R.string.insights_mood_emotional
    },
)

package dev.kamidanji.moon.feature.logging

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.kamidanji.moon.core.designsystem.MoonCard
import dev.kamidanji.moon.core.designsystem.MoonChipGroup
import dev.kamidanji.moon.core.designsystem.MoonEmptyState
import dev.kamidanji.moon.core.designsystem.MoonScreen
import dev.kamidanji.moon.core.designsystem.MoonSectionHeader
import dev.kamidanji.moon.core.designsystem.MoonSpacing
import dev.kamidanji.moon.domain.cycle.CycleDay
import dev.kamidanji.moon.domain.cycle.CycleUseCases
import dev.kamidanji.moon.domain.cycle.FlowIntensity
import dev.kamidanji.moon.domain.cycle.Mood
import dev.kamidanji.moon.domain.cycle.Symptom
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * Entry point used by the app's navigation. [date] is the day to show (null means today); when it changes
 * (for example the calendar asks for another day) the form switches to that day.
 */
@Composable
fun LoggingRoute(useCases: CycleUseCases, date: LocalDate?) {
    val viewModel: LoggingViewModel = viewModel(factory = LoggingViewModel.factory(useCases, date))
    LaunchedEffect(date) { viewModel.showDate(date ?: useCases.today()) }
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    LoggingScreen(
        state = state,
        onPreviousDay = viewModel::previousDay,
        onNextDay = viewModel::nextDay,
        onFlow = viewModel::setFlow,
        onSymptom = viewModel::toggleSymptom,
        onMood = viewModel::toggleMood,
        onNote = viewModel::setNote,
        onSave = viewModel::save,
        onClear = viewModel::clear,
    )
}

@Composable
fun LoggingScreen(
    state: LoggingUiState,
    onPreviousDay: () -> Unit,
    onNextDay: () -> Unit,
    onFlow: (FlowIntensity) -> Unit,
    onSymptom: (Symptom) -> Unit,
    onMood: (Mood) -> Unit,
    onNote: (String) -> Unit,
    onSave: () -> Unit,
    onClear: () -> Unit,
) {
    var confirmClear by rememberSaveable { mutableStateOf(false) }
    MoonScreen(title = stringResource(R.string.logging_title)) {
        DateRow(state, onPreviousDay, onNextDay)
        if (state.loadFailed) {
            MoonEmptyState(Icons.Filled.Edit, stringResource(R.string.logging_load_failed_title), stringResource(R.string.logging_load_failed_message))
            return@MoonScreen
        }
        if (state.loading) {
            Text(stringResource(R.string.logging_loading), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = MoonSpacing.Medium).testTag("logging_loading"))
            return@MoonScreen
        }
        val enabled = !state.busy
        Column(verticalArrangement = Arrangement.spacedBy(MoonSpacing.Medium), modifier = Modifier.padding(top = MoonSpacing.Medium)) {
            MoonCard {
                MoonSectionHeader(stringResource(R.string.logging_flow_heading))
                Text(stringResource(R.string.logging_flow_hint), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                MoonChipGroup(
                    options = FlowIntensity.entries,
                    selected = setOfNotNull(state.flow),
                    label = { flowLabel(it) },
                    onToggle = onFlow,
                    tagPrefix = "logging_flow",
                    enabled = enabled,
                )
            }
            MoonCard {
                MoonSectionHeader(stringResource(R.string.logging_symptoms_heading))
                MoonChipGroup(Symptom.entries, state.symptoms, { symptomLabel(it) }, onSymptom, "logging_symptom", enabled = enabled)
            }
            MoonCard {
                MoonSectionHeader(stringResource(R.string.logging_mood_heading))
                MoonChipGroup(Mood.entries, state.moods, { moodLabel(it) }, onMood, "logging_mood", enabled = enabled)
            }
            MoonCard {
                MoonSectionHeader(stringResource(R.string.logging_note_heading))
                OutlinedTextField(
                    value = state.note,
                    onValueChange = onNote,
                    label = { Text(stringResource(R.string.logging_note_label)) },
                    enabled = enabled,
                    minLines = 3,
                    isError = state.noteTooLong,
                    supportingText = {
                        Text(
                            if (state.noteTooLong) stringResource(R.string.logging_note_too_long)
                            else stringResource(R.string.logging_note_counter, state.note.length, CycleDay.MAX_NOTE_LENGTH),
                        )
                    },
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, autoCorrectEnabled = false),
                    modifier = Modifier.fillMaxWidth().testTag("logging_note"),
                )
            }
            Button(onClick = onSave, enabled = state.canSave, modifier = Modifier.fillMaxWidth().testTag("logging_save")) {
                Text(stringResource(R.string.logging_save))
            }
            if (state.canClear) {
                TextButton(onClick = { confirmClear = true }, modifier = Modifier.fillMaxWidth().testTag("logging_clear")) {
                    Text(stringResource(R.string.logging_clear), color = MaterialTheme.colorScheme.error)
                }
            }
            state.message?.let { message ->
                Text(
                    text = stringResource(messageText(message)),
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (message == LoggingMessage.Saved || message == LoggingMessage.Cleared) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }.testTag("logging_message"),
                )
            }
        }
    }
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text(stringResource(R.string.logging_clear_title)) },
            text = { Text(stringResource(R.string.logging_clear_message)) },
            confirmButton = {
                TextButton(onClick = { confirmClear = false; onClear() }, modifier = Modifier.testTag("logging_clear_confirm")) {
                    Text(stringResource(R.string.logging_clear_confirm), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text(stringResource(R.string.logging_clear_cancel)) } },
        )
    }
}

@Composable
private fun DateRow(state: LoggingUiState, onPrevious: () -> Unit, onNext: () -> Unit) {
    val locale = LocalConfiguration.current.locales[0]
    val formatted = remember(state.date, locale) { DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).withLocale(locale).format(state.date) }
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onPrevious, enabled = !state.busy, modifier = Modifier.testTag("logging_previous")) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.logging_previous_day))
            }
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(formatted, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center, modifier = Modifier.semantics { heading() }.testTag("logging_date"))
                Text(
                    text = when {
                        state.loading || state.loadFailed -> ""
                        state.existing -> stringResource(R.string.logging_status_logged)
                        else -> stringResource(R.string.logging_status_not_logged)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("logging_status"),
                )
            }
            IconButton(onClick = onNext, enabled = state.canGoNext && !state.busy, modifier = Modifier.testTag("logging_next")) {
                Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = stringResource(R.string.logging_next_day))
            }
        }
    }
}

private fun messageText(message: LoggingMessage): Int = when (message) {
    LoggingMessage.Saved -> R.string.logging_message_saved
    LoggingMessage.Cleared -> R.string.logging_message_cleared
    LoggingMessage.NoteTooLong -> R.string.logging_message_note_too_long
    LoggingMessage.DateInFuture -> R.string.logging_message_future
    LoggingMessage.SaveFailed -> R.string.logging_message_save_failed
    LoggingMessage.ClearFailed -> R.string.logging_message_clear_failed
}

@Composable
private fun flowLabel(flow: FlowIntensity): String = stringResource(
    when (flow) {
        FlowIntensity.NONE -> R.string.logging_flow_none
        FlowIntensity.SPOTTING -> R.string.logging_flow_spotting
        FlowIntensity.LIGHT -> R.string.logging_flow_light
        FlowIntensity.MEDIUM -> R.string.logging_flow_medium
        FlowIntensity.HEAVY -> R.string.logging_flow_heavy
    },
)

@Composable
private fun symptomLabel(symptom: Symptom): String = stringResource(
    when (symptom) {
        Symptom.CRAMPS -> R.string.symptom_cramps
        Symptom.HEADACHE -> R.string.symptom_headache
        Symptom.BACK_PAIN -> R.string.symptom_back_pain
        Symptom.BLOATING -> R.string.symptom_bloating
        Symptom.BREAST_TENDERNESS -> R.string.symptom_breast_tenderness
        Symptom.FATIGUE -> R.string.symptom_fatigue
        Symptom.NAUSEA -> R.string.symptom_nausea
        Symptom.ACNE -> R.string.symptom_acne
        Symptom.CRAVINGS -> R.string.symptom_cravings
        Symptom.INSOMNIA -> R.string.symptom_insomnia
    },
)

@Composable
private fun moodLabel(mood: Mood): String = stringResource(
    when (mood) {
        Mood.HAPPY -> R.string.mood_happy
        Mood.CALM -> R.string.mood_calm
        Mood.ENERGETIC -> R.string.mood_energetic
        Mood.ANXIOUS -> R.string.mood_anxious
        Mood.IRRITABLE -> R.string.mood_irritable
        Mood.SAD -> R.string.mood_sad
        Mood.LOW -> R.string.mood_low
        Mood.EMOTIONAL -> R.string.mood_emotional
    },
)

package dev.kamidanji.moon.feature.calendar

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.kamidanji.moon.core.designsystem.MoonCard
import dev.kamidanji.moon.core.designsystem.MoonEmptyState
import dev.kamidanji.moon.core.designsystem.MoonScreen
import dev.kamidanji.moon.core.designsystem.MoonSpacing
import dev.kamidanji.moon.domain.cycle.CycleDay
import dev.kamidanji.moon.domain.cycle.CycleUseCases
import dev.kamidanji.moon.domain.cycle.FlowIntensity
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.time.temporal.WeekFields
import java.util.Locale

/** Entry point used by the app's navigation. [onLogDate] opens the logging screen for a date. */
@Composable
fun CalendarRoute(useCases: CycleUseCases, onLogDate: (LocalDate) -> Unit) {
    val viewModel: CalendarViewModel = viewModel(factory = CalendarViewModel.factory(useCases))
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.refreshToday() }
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    CalendarScreen(
        state = state,
        onPreviousMonth = viewModel::previousMonth,
        onNextMonth = viewModel::nextMonth,
        onToday = viewModel::goToToday,
        onSelect = viewModel::selectDate,
        onLogDate = onLogDate,
    )
}

@Composable
fun CalendarScreen(
    state: CalendarUiState,
    onPreviousMonth: () -> Unit,
    onNextMonth: () -> Unit,
    onToday: () -> Unit,
    onSelect: (LocalDate) -> Unit,
    onLogDate: (LocalDate) -> Unit,
) {
    val locale = LocalConfiguration.current.locales[0]
    MoonScreen(title = stringResource(R.string.calendar_title)) {
        // Cells are square and sized by width; cap it so wide screens (tablets) keep a usable month grid.
        Column(Modifier.widthIn(max = 560.dp)) {
            MonthHeader(state.month, locale, onPreviousMonth, onNextMonth, onToday)
            Box(Modifier.padding(top = MoonSpacing.Medium)) {
                when {
                    state.failed -> MoonEmptyState(Icons.Filled.DateRange, stringResource(R.string.calendar_failed_title), stringResource(R.string.calendar_failed_message))
                    else -> MonthGrid(state, locale, onSelect)
                }
            }
            if (state.loading) {
                Text(stringResource(R.string.calendar_loading), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = MoonSpacing.Medium).testTag("calendar_loading"))
            }
            Legend()
            state.selected?.let { SelectedDayCard(it, state.selectedDay, state.today, locale, onLogDate) }
        }
    }
}

@Composable
private fun MonthHeader(month: YearMonth, locale: Locale, onPrevious: () -> Unit, onNext: () -> Unit, onToday: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onPrevious, modifier = Modifier.testTag("calendar_previous")) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.calendar_previous_month))
        }
        Text(
            text = remember(month, locale) { DateTimeFormatter.ofPattern("LLLL yyyy", locale).format(month.atDay(1)) },
            style = MaterialTheme.typography.titleLarge,
            textAlign = TextAlign.Center,
            modifier = Modifier.weight(1f).semantics { heading() }.testTag("calendar_month_title"),
        )
        IconButton(onClick = onNext, modifier = Modifier.testTag("calendar_next")) {
            Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = stringResource(R.string.calendar_next_month))
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        TextButton(onClick = onToday, modifier = Modifier.testTag("calendar_today")) { Text(stringResource(R.string.calendar_today)) }
    }
}

@Composable
private fun MonthGrid(state: CalendarUiState, locale: Locale, onSelect: (LocalDate) -> Unit) {
    val firstDay = remember(locale) { WeekFields.of(locale).firstDayOfWeek }
    val weeks = remember(state.month, firstDay) { weeksOf(state.month, firstDay) }
    val dateFormat = remember(locale) { DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).withLocale(locale) }
    val periodLabel = stringResource(R.string.calendar_state_period)
    val loggedLabel = stringResource(R.string.calendar_state_logged)
    val notLoggedLabel = stringResource(R.string.calendar_state_not_logged)
    val todayLabel = stringResource(R.string.calendar_state_today)

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth()) {
            (0 until 7).map { firstDay.plus(it.toLong()) }.forEach { dow ->
                Text(
                    text = dow.getDisplayName(TextStyle.NARROW, locale),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f).clearAndSetSemantics { },
                )
            }
        }
        weeks.forEach { week ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                week.forEach { date ->
                    if (date == null) {
                        Box(Modifier.weight(1f).aspectRatio(1f))
                    } else {
                        val data = state.data
                        val isFlow = data?.isFlowDay(date) == true
                        val logged = data?.days?.containsKey(date) == true
                        val status = when {
                            isFlow -> periodLabel
                            logged -> loggedLabel
                            else -> notLoggedLabel
                        }
                        val description = stringResource(
                            R.string.calendar_day_description,
                            dateFormat.format(date),
                            if (date == state.today) "$status, $todayLabel" else status,
                        )
                        DayCell(
                            date = date,
                            isFlow = isFlow,
                            isLoggedNoFlow = logged && !isFlow,
                            isToday = date == state.today,
                            isSelected = date == state.selected,
                            description = description,
                            onClick = { onSelect(date) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DayCell(
    date: LocalDate,
    isFlow: Boolean,
    isLoggedNoFlow: Boolean,
    isToday: Boolean,
    isSelected: Boolean,
    description: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val border = when {
        isSelected -> BorderStroke(2.dp, colors.primary)
        isToday -> BorderStroke(1.dp, colors.onSurfaceVariant)
        else -> null
    }
    Box(
        modifier = modifier
            .aspectRatio(1f)
            .clip(CircleShape)
            .background(if (isFlow) colors.secondaryContainer else androidx.compose.ui.graphics.Color.Transparent)
            .then(if (border != null) Modifier.border(border, CircleShape) else Modifier)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) {
                contentDescription = description
                selected = isSelected
            }
            .testTag("calendar_day_$date"),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = date.dayOfMonth.toString(),
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = if (isToday) FontWeight.Bold else FontWeight.Normal,
                color = if (isFlow) colors.onSecondaryContainer else colors.onBackground,
            )
            Box(
                Modifier
                    .padding(top = 2.dp)
                    .size(5.dp)
                    .clip(CircleShape)
                    .background(if (isLoggedNoFlow) colors.tertiary else androidx.compose.ui.graphics.Color.Transparent),
            )
        }
    }
}

@Composable
private fun Legend() {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.padding(top = MoonSpacing.Medium), horizontalArrangement = Arrangement.spacedBy(MoonSpacing.Large), verticalAlignment = Alignment.CenterVertically) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MoonSpacing.Small)) {
            Box(Modifier.size(14.dp).clip(CircleShape).background(colors.secondaryContainer))
            Text(stringResource(R.string.calendar_legend_period), style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MoonSpacing.Small)) {
            Box(Modifier.size(7.dp).clip(CircleShape).background(colors.tertiary))
            Text(stringResource(R.string.calendar_legend_logged), style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
        }
    }
}

@Composable
private fun SelectedDayCard(date: LocalDate, day: CycleDay?, today: LocalDate, locale: Locale, onLogDate: (LocalDate) -> Unit) {
    MoonCard(Modifier.padding(top = MoonSpacing.Medium).testTag("calendar_selected_card")) {
        Text(
            DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).withLocale(locale).format(date),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.semantics { heading() },
        )
        if (day == null) {
            Text(stringResource(R.string.calendar_selected_not_logged), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("calendar_selected_status"))
        } else {
            Text(stringResource(R.string.calendar_selected_flow, flowLabel(day.flow)), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("calendar_selected_status"))
            if (day.symptoms.isNotEmpty()) Text(pluralStringResource(R.plurals.calendar_selected_symptoms, day.symptoms.size, day.symptoms.size), style = MaterialTheme.typography.bodyMedium)
            if (day.moods.isNotEmpty()) Text(pluralStringResource(R.plurals.calendar_selected_moods, day.moods.size, day.moods.size), style = MaterialTheme.typography.bodyMedium)
            if (day.note.isNotEmpty()) Text(stringResource(R.string.calendar_selected_has_note), style = MaterialTheme.typography.bodyMedium)
        }
        if (date.isAfter(today)) {
            Text(stringResource(R.string.calendar_future_day), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else if (day == null) {
            Button(onClick = { onLogDate(date) }, modifier = Modifier.fillMaxWidth().testTag("calendar_log_day")) { Text(stringResource(R.string.calendar_action_log)) }
        } else {
            FilledTonalButton(onClick = { onLogDate(date) }, modifier = Modifier.fillMaxWidth().testTag("calendar_log_day")) { Text(stringResource(R.string.calendar_action_edit)) }
        }
    }
}

@Composable
private fun flowLabel(flow: FlowIntensity): String = stringResource(
    when (flow) {
        FlowIntensity.NONE -> R.string.calendar_flow_none
        FlowIntensity.SPOTTING -> R.string.calendar_flow_spotting
        FlowIntensity.LIGHT -> R.string.calendar_flow_light
        FlowIntensity.MEDIUM -> R.string.calendar_flow_medium
        FlowIntensity.HEAVY -> R.string.calendar_flow_heavy
    },
)

/** The month as rows of seven cells, starting on [firstDay]; cells outside the month are null. */
internal fun weeksOf(month: YearMonth, firstDay: DayOfWeek): List<List<LocalDate?>> {
    val leading = (month.atDay(1).dayOfWeek.value - firstDay.value + 7) % 7
    val cells: List<LocalDate?> = List(leading) { null } + (1..month.lengthOfMonth()).map { month.atDay(it) }
    return cells.chunked(7).map { week -> week + List(7 - week.size) { null } }
}

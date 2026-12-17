package dev.kamidanji.moon.feature.settings

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.text.format.DateFormat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.kamidanji.moon.core.common.ReminderPrefs
import dev.kamidanji.moon.core.designsystem.MoonCard
import dev.kamidanji.moon.core.designsystem.MoonSectionHeader
import dev.kamidanji.moon.core.designsystem.MoonSpacing
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** Which switch the user pressed while Moon still needed the notification permission. */
private enum class PendingReminder { Daily, HeadsUp }

/** True when Android will show Moon's notifications (permission granted and not switched off in system settings). */
private fun notificationsAllowed(context: Context): Boolean {
    val manager = context.getSystemService(NotificationManager::class.java)
    return manager?.areNotificationsEnabled() ?: false
}

/** True when the app can still ask: Android 13+ and the permission has not been granted. */
private fun canAskForPermission(context: Context): Boolean =
    Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED

/**
 * The reminders card. Nothing is asked of Android until the user turns a reminder on; then a plain explanation
 * comes first, and the system dialog only after they agree. If notifications are refused or blocked, the reminder
 * stays off and the card says why, with a button to Android's notification settings.
 */
@Composable
fun RemindersCard(viewModel: RemindersViewModel) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var allowed by remember { mutableStateOf(notificationsAllowed(context)) }
    var pending by rememberSaveable { mutableStateOf<PendingReminder?>(null) }
    var explaining by rememberSaveable { mutableStateOf(false) }
    var blocked by rememberSaveable { mutableStateOf(false) }
    var pickingTime by rememberSaveable { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        allowed = notificationsAllowed(context)
        if (allowed) blocked = false
    }

    fun turnOn(which: PendingReminder) {
        when (which) {
            PendingReminder.Daily -> viewModel.setDailyEnabled(true)
            PendingReminder.HeadsUp -> viewModel.setHeadsUpEnabled(true)
        }
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        allowed = notificationsAllowed(context)
        val which = pending
        pending = null
        if (granted && allowed && which != null) {
            blocked = false
            turnOn(which)
        } else {
            blocked = true
        }
    }

    fun request(which: PendingReminder) {
        if (allowed) {
            turnOn(which)
        } else if (canAskForPermission(context)) {
            pending = which
            explaining = true
        } else {
            blocked = true // switched off in system settings: only the user can change that
        }
    }

    MoonCard(Modifier.testTag("reminders_card")) {
        MoonSectionHeader(stringResource(R.string.reminders_heading))
        Text(
            stringResource(R.string.reminders_description),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (!state.loaded) return@MoonCard
        val prefs = state.prefs

        SwitchRow(
            title = stringResource(R.string.reminders_daily_title),
            summary = stringResource(R.string.reminders_daily_summary),
            checked = prefs.dailyEnabled,
            tag = "reminders_daily_switch",
        ) { on -> if (on) request(PendingReminder.Daily) else viewModel.setDailyEnabled(false) }
        if (prefs.dailyEnabled) {
            OutlinedButton(
                onClick = { pickingTime = true },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("reminders_time_button"),
            ) { Text(stringResource(R.string.reminders_time_button, formatMinute(prefs.dailyMinuteOfDay))) }
        }

        SwitchRow(
            title = stringResource(R.string.reminders_headsup_title),
            summary = stringResource(R.string.reminders_headsup_summary),
            checked = prefs.headsUpEnabled,
            tag = "reminders_headsup_switch",
        ) { on -> if (on) request(PendingReminder.HeadsUp) else viewModel.setHeadsUpEnabled(false) }
        Text(
            stringResource(R.string.reminders_headsup_needs_cycles),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("reminders_headsup_note"),
        )
        if (prefs.headsUpEnabled) {
            Text(stringResource(R.string.reminders_lead_title), style = MaterialTheme.typography.titleSmall)
            Column(Modifier.selectableGroup()) {
                for (days in ReminderPrefs.MIN_LEAD_DAYS..ReminderPrefs.MAX_LEAD_DAYS) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .selectable(selected = prefs.headsUpLeadDays == days, role = Role.RadioButton, onClick = { viewModel.setLeadDays(days) })
                            .testTag("reminders_lead_$days"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MoonSpacing.Small),
                    ) {
                        RadioButton(selected = prefs.headsUpLeadDays == days, onClick = null)
                        Text(pluralStringResource(R.plurals.reminders_lead_days, days, days), style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        }

        if (blocked && !allowed) {
            Column(Modifier.testTag("reminders_blocked"), verticalArrangement = Arrangement.spacedBy(MoonSpacing.Small)) {
                Text(stringResource(R.string.reminders_blocked), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                OutlinedButton(
                    onClick = {
                        context.startActivity(
                            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("reminders_open_settings"),
                ) { Text(stringResource(R.string.reminders_open_settings)) }
            }
        }
        if (state.saveFailed) {
            Text(stringResource(R.string.reminders_save_failed), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("reminders_save_failed"))
        }
        Text(
            stringResource(R.string.reminders_privacy_note),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    if (explaining) {
        AlertDialog(
            onDismissRequest = { explaining = false; pending = null },
            title = { Text(stringResource(R.string.reminders_explain_title)) },
            text = { Text(stringResource(R.string.reminders_explain_message)) },
            confirmButton = {
                TextButton(
                    onClick = { explaining = false; permission.launch(Manifest.permission.POST_NOTIFICATIONS) },
                    modifier = Modifier.testTag("reminders_explain_continue"),
                ) { Text(stringResource(R.string.reminders_explain_continue)) }
            },
            dismissButton = {
                TextButton(onClick = { explaining = false; pending = null }, modifier = Modifier.testTag("reminders_explain_cancel")) {
                    Text(stringResource(R.string.reminders_explain_cancel))
                }
            },
        )
    }
    if (pickingTime) {
        TimeDialog(
            initialMinute = state.prefs.dailyMinuteOfDay,
            onConfirm = { viewModel.setDailyTime(it); pickingTime = false },
            onDismiss = { pickingTime = false },
        )
    }
}

@Composable
private fun SwitchRow(title: String, summary: String, checked: Boolean, tag: String, onChange: (Boolean) -> Unit) {
    val onText = stringResource(R.string.reminders_state_on)
    val offText = stringResource(R.string.reminders_state_off)
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .selectable(selected = checked, role = Role.Switch, onClick = { onChange(!checked) })
            .testTag(tag)
            .semantics { stateDescription = if (checked) onText else offText },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MoonSpacing.Medium),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(summary, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TimeDialog(initialMinute: Int, onConfirm: (Int) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val picker = rememberTimePickerState(initialMinute / 60, initialMinute % 60, DateFormat.is24HourFormat(context))
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.reminders_time_dialog_title)) },
        text = { TimePicker(state = picker) },
        confirmButton = {
            TextButton(onClick = { onConfirm(picker.hour * 60 + picker.minute) }, modifier = Modifier.testTag("reminders_time_confirm")) {
                Text(stringResource(R.string.reminders_time_confirm))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.reminders_explain_cancel)) } },
    )
}

private fun formatMinute(minuteOfDay: Int): String {
    val time = LocalTime.of(minuteOfDay / 60, minuteOfDay % 60)
    return time.format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT))
}

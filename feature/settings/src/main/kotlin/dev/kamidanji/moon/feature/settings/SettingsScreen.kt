package dev.kamidanji.moon.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.kamidanji.moon.core.common.AppUpdates
import dev.kamidanji.moon.core.common.AutoLockOption
import dev.kamidanji.moon.core.common.BackupLocation
import dev.kamidanji.moon.core.common.BiometricSupport
import dev.kamidanji.moon.core.common.DataBackup
import dev.kamidanji.moon.core.common.ReminderSettings
import dev.kamidanji.moon.core.common.SecuritySettings
import dev.kamidanji.moon.core.designsystem.MoonCard
import dev.kamidanji.moon.core.designsystem.MoonScreen
import dev.kamidanji.moon.core.designsystem.MoonSectionHeader
import dev.kamidanji.moon.core.designsystem.MoonSpacing

/** Entry point used by the app's navigation: connects the screen to its ViewModel. */
@Composable
fun SettingsRoute(settings: SecuritySettings, updates: AppUpdates, backup: DataBackup, reminders: ReminderSettings) {
    val settingsViewModel: SettingsViewModel = viewModel(factory = SettingsViewModel.factory(settings))
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { settingsViewModel.refresh() }
    val state by settingsViewModel.uiState.collectAsStateWithLifecycle()
    val changePinViewModel: ChangePinViewModel = viewModel(factory = ChangePinViewModel.factory(settings))
    val changePin by changePinViewModel.uiState.collectAsStateWithLifecycle()
    // Anything typed is wiped when the app goes to the background or this screen is left.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { changePinViewModel.cancel() }
    DisposableEffect(changePinViewModel) { onDispose { changePinViewModel.cancel() } }
    val backupViewModel: BackupViewModel = viewModel(factory = BackupViewModel.factory(backup))
    val backupState by backupViewModel.uiState.collectAsStateWithLifecycle()
    // The system file picker puts this app in the background; the view model knows to keep the export password then.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { backupViewModel.onStopped() }
    DisposableEffect(backupViewModel) { onDispose { backupViewModel.cancel() } }
    val saveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        backupViewModel.pickerClosed()
        if (uri != null) backupViewModel.export(BackupLocation(uri.toString()), backupViewModel.fields.password.toChars())
    }
    val openLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        backupViewModel.pickerClosed()
        if (uri != null) backupViewModel.openImport(BackupLocation(uri.toString()))
    }
    if (backupState.stage != BackupStage.Closed) {
        BackHandler(onBack = backupViewModel::onBack)
        BackupScreen(
            state = backupState,
            fields = backupViewModel.fields,
            actions = BackupActions(
                onChooseSaveLocation = {
                    backupViewModel.pickerOpened()
                    saveLauncher.launch(backupViewModel.suggestedFileName())
                },
                onReadBackup = { backupViewModel.readBackup(backupViewModel.fields.password.toChars()) },
                onConfirmReplace = backupViewModel::confirmReplace,
                onBack = backupViewModel::onBack,
                onCancel = backupViewModel::cancel,
                onFinish = backupViewModel::finish,
            ),
            passwordProblem = backupViewModel::passwordProblem,
        )
        return
    }
    if (changePin.active) {
        BackHandler(onBack = changePinViewModel::onBack)
        ChangePinScreen(
            state = changePin,
            actions = ChangePinActions(
                onDigit = changePinViewModel::onDigit,
                onBackspace = changePinViewModel::onBackspace,
                onSubmit = changePinViewModel::onSubmit,
                onBack = changePinViewModel::onBack,
                onCancel = changePinViewModel::cancel,
            ),
        )
        return
    }
    val remindersViewModel: RemindersViewModel = viewModel(factory = RemindersViewModel.factory(reminders))
    val updatesViewModel: UpdatesViewModel = viewModel(factory = UpdatesViewModel.factory(updates))
    val updatesState by updatesViewModel.uiState.collectAsStateWithLifecycle()
    SettingsScreen(
        state = state,
        onBiometricChange = { enable -> if (enable) settingsViewModel.enableBiometric() else settingsViewModel.disableBiometric() },
        onAutoLock = settingsViewModel::setAutoLock,
        onDismissMessage = settingsViewModel::dismissMessage,
        pinChanged = changePin.changed,
        onChangePin = changePinViewModel::start,
        onDismissPinChanged = changePinViewModel::dismissChanged,
        updates = updatesState,
        updateActions = UpdateActions(
            onCheck = updatesViewModel::check,
            onDownload = updatesViewModel::download,
            onInstall = updatesViewModel::install,
            onCancel = updatesViewModel::cancel,
            onPermissionPromptShown = updatesViewModel::permissionPromptShown,
        ),
        remindersCard = { RemindersCard(remindersViewModel) },
        onExportBackup = backupViewModel::openExport,
        onImportBackup = {
            backupViewModel.pickerOpened()
            openLauncher.launch(arrayOf("*/*"))
        },
    )
}

@Composable
fun SettingsScreen(
    state: SettingsUiState,
    onBiometricChange: (Boolean) -> Unit,
    onAutoLock: (AutoLockOption) -> Unit,
    onDismissMessage: () -> Unit,
    pinChanged: Boolean,
    onChangePin: () -> Unit,
    onDismissPinChanged: () -> Unit,
    updates: UpdatesUiState,
    updateActions: UpdateActions,
    onExportBackup: () -> Unit,
    onImportBackup: () -> Unit,
    backupBusy: Boolean = false,
    remindersCard: @Composable () -> Unit = {},
) {
    MoonScreen(title = stringResource(R.string.settings_title)) {
        if (!state.loaded) {
            Text(stringResource(R.string.settings_loading), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("settings_loading"))
            return@MoonScreen
        }
        Column(verticalArrangement = Arrangement.spacedBy(MoonSpacing.Medium)) {
            state.message?.let { MessageRow(it, onDismissMessage) }
            MoonCard {
                MoonSectionHeader(stringResource(R.string.settings_security_heading))
                BiometricRow(state, onBiometricChange)
                ChangePinRow(state.busy, pinChanged, onChangePin, onDismissPinChanged)
            }
            MoonCard {
                MoonSectionHeader(stringResource(R.string.settings_autolock_heading))
                Text(stringResource(R.string.settings_autolock_description), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Column(Modifier.selectableGroup()) {
                    AutoLockOption.entries.forEach { option ->
                        AutoLockRow(option, selected = state.autoLock == option, enabled = !state.busy, onSelect = { onAutoLock(option) })
                    }
                }
            }
            remindersCard()
            BackupCard(onExportBackup, onImportBackup, enabled = !state.busy && !backupBusy)
            UpdatesCard(updates, updateActions)
            MoonCard {
                MoonSectionHeader(stringResource(R.string.settings_privacy_heading))
                Text(stringResource(R.string.settings_privacy_message), style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}

@Composable
private fun BackupCard(onExport: () -> Unit, onImport: () -> Unit, enabled: Boolean) {
    MoonCard {
        MoonSectionHeader(stringResource(R.string.settings_backup_heading))
        Text(stringResource(R.string.settings_backup_description), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedButton(onClick = onExport, enabled = enabled, modifier = Modifier.fillMaxWidth().testTag("settings_backup_export")) {
            Text(stringResource(R.string.settings_backup_export))
        }
        OutlinedButton(onClick = onImport, enabled = enabled, modifier = Modifier.fillMaxWidth().testTag("settings_backup_import")) {
            Text(stringResource(R.string.settings_backup_import))
        }
    }
}

@Composable
private fun ChangePinRow(busy: Boolean, changed: Boolean, onChangePin: () -> Unit, onDismiss: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(MoonSpacing.Small), modifier = Modifier.padding(top = MoonSpacing.Small)) {
        Text(stringResource(R.string.settings_changepin_title), style = MaterialTheme.typography.titleMedium)
        Text(
            stringResource(R.string.settings_changepin_description),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (changed) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
                Text(
                    stringResource(R.string.settings_changepin_done),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f).testTag("settings_changepin_done"),
                )
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.settings_changepin_done_dismiss)) }
            }
        }
        OutlinedButton(onClick = onChangePin, enabled = !busy, modifier = Modifier.fillMaxWidth().testTag("settings_change_pin")) {
            Text(stringResource(R.string.settings_changepin_action))
        }
    }
}

@Composable
private fun BiometricRow(state: SettingsUiState, onChange: (Boolean) -> Unit) {
    val canTurnOn = state.biometricSupport == BiometricSupport.Available
    // Turning it off is always possible; turning it on only when the phone can do it.
    val enabled = !state.busy && (state.biometricEnabled || canTurnOn)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = state.biometricEnabled, enabled = enabled, role = Role.Switch, onValueChange = onChange)
            .padding(vertical = MoonSpacing.Small)
            .testTag("settings_biometric"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MoonSpacing.Medium),
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.settings_biometric_title), style = MaterialTheme.typography.titleMedium)
            Text(
                stringResource(biometricDescription(state)),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("settings_biometric_description"),
            )
        }
        Switch(checked = state.biometricEnabled, onCheckedChange = null, enabled = enabled)
    }
}

private fun biometricDescription(state: SettingsUiState): Int = when {
    state.biometricEnabled -> R.string.settings_biometric_on
    else -> when (state.biometricSupport) {
        BiometricSupport.Available -> R.string.settings_biometric_off
        BiometricSupport.NoneEnrolled -> R.string.settings_biometric_none_enrolled
        BiometricSupport.NoHardware -> R.string.settings_biometric_no_hardware
        BiometricSupport.TemporarilyUnavailable -> R.string.settings_biometric_temporarily_unavailable
        BiometricSupport.Unsupported -> R.string.settings_biometric_unsupported
    }
}

@Composable
private fun AutoLockRow(option: AutoLockOption, selected: Boolean, enabled: Boolean, onSelect: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onSelect)
            .padding(vertical = MoonSpacing.Small)
            .testTag("settings_autolock_${option.name}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MoonSpacing.Medium),
    ) {
        RadioButton(selected = selected, onClick = null, enabled = enabled)
        Text(
            stringResource(if (option == AutoLockOption.Immediately) R.string.settings_autolock_immediately else R.string.settings_autolock_one_minute),
            style = MaterialTheme.typography.bodyLarge,
        )
    }
}

@Composable
private fun MessageRow(message: SettingsMessage, onDismiss: () -> Unit) {
    MoonCard(Modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag("settings_message")) {
        val text = when (message) {
            is SettingsMessage.BiometricUnavailable -> biometricDescription(SettingsUiState(biometricSupport = message.support))
            SettingsMessage.BiometricCancelled -> R.string.settings_message_biometric_cancelled
            SettingsMessage.BiometricLockedOut -> R.string.settings_message_biometric_locked_out
            SettingsMessage.BiometricFailed -> R.string.settings_message_biometric_failed
            SettingsMessage.AutoLockNotSaved -> R.string.settings_message_autolock_not_saved
        }
        Text(stringResource(text), style = MaterialTheme.typography.bodyLarge)
        TextButton(onClick = onDismiss) { Text(stringResource(R.string.settings_message_dismiss)) }
    }
}

package dev.kamidanji.moon.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.delete
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import dev.kamidanji.moon.core.common.BackupPasswordProblem
import dev.kamidanji.moon.core.common.BackupPreview
import dev.kamidanji.moon.core.designsystem.MoonCard
import dev.kamidanji.moon.core.designsystem.MoonScreen
import dev.kamidanji.moon.core.designsystem.MoonSpacing
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** The two password boxes. Held by the route (not saved across rotation or process death on purpose). */
class BackupFields(val password: TextFieldState = TextFieldState(), val confirm: TextFieldState = TextFieldState()) {
    fun clear() { password.edit { delete(0, length) }; confirm.edit { delete(0, length) } }
}

class BackupActions(
    val onChooseSaveLocation: () -> Unit,
    val onReadBackup: () -> Unit,
    val onConfirmReplace: () -> Unit,
    val onBack: () -> Unit,
    val onCancel: () -> Unit,
    val onFinish: () -> Unit,
)

/** A copy of what was typed. The caller owns it and must zero it. */
internal fun TextFieldState.toChars(): CharArray = text.let { t -> CharArray(t.length) { t[it] } }

/** The export and import pages, shown in place of the Settings list. */
@Composable
fun BackupScreen(
    state: BackupUiState,
    fields: BackupFields,
    actions: BackupActions,
    passwordProblem: (CharArray) -> BackupPasswordProblem?,
) {
    val title = when (state.stage) {
        BackupStage.ExportForm -> R.string.backup_export_title
        BackupStage.ImportPassword, BackupStage.ImportConfirm -> R.string.backup_import_title
        BackupStage.Done -> if (state.doneKind == BackupKind.Export) R.string.backup_export_title else R.string.backup_import_title
        BackupStage.Closed -> R.string.backup_title
    }
    MoonScreen(title = stringResource(title)) {
        Column(
            modifier = Modifier.fillMaxWidth().testTag("backup_screen"),
            verticalArrangement = Arrangement.spacedBy(MoonSpacing.Medium),
        ) {
            when (state.stage) {
                BackupStage.ExportForm -> ExportForm(state, fields, actions, passwordProblem)
                BackupStage.ImportPassword -> ImportPassword(state, fields, actions)
                BackupStage.ImportConfirm -> ImportConfirm(state, actions)
                BackupStage.Done -> Done(state, actions)
                BackupStage.Closed -> Unit
            }
        }
    }
}

@Composable
private fun Explanation(text: String, tag: String? = null) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = if (tag != null) Modifier.testTag(tag) else Modifier,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PasswordField(state: TextFieldState, label: String, tag: String, show: Boolean, enabled: Boolean, isError: Boolean = false, support: String? = null) {
    OutlinedSecureTextField(
        state = state,
        label = { Text(label) },
        enabled = enabled,
        isError = isError,
        supportingText = support?.let { { Text(it) } },
        // No autocorrect or suggestions learn from this; copy and cut are blocked by the secure field itself.
        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
        textObfuscationMode = if (show) TextObfuscationMode.Visible else TextObfuscationMode.Hidden,
        modifier = Modifier.fillMaxWidth().testTag(tag),
    )
}

@Composable
private fun ShowPasswordToggle(show: Boolean, onChange: (Boolean) -> Unit, enabled: Boolean) {
    Row(
        modifier = Modifier.fillMaxWidth().toggleable(value = show, enabled = enabled, role = Role.Checkbox, onValueChange = onChange).testTag("backup_show_password"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = show, onCheckedChange = null, enabled = enabled)
        Text(stringResource(R.string.backup_show_password), modifier = Modifier.padding(start = MoonSpacing.Small))
    }
}

@Composable
private fun MessageText(message: BackupMessage?) {
    if (message == null) return
    val text = when (message) {
        is BackupMessage.WeakPassword -> stringResource(passwordProblemText(message.problem))
        BackupMessage.NothingToExport -> stringResource(R.string.backup_msg_nothing_to_export)
        BackupMessage.WriteFailed -> stringResource(R.string.backup_msg_write_failed)
        BackupMessage.Unavailable -> stringResource(R.string.backup_msg_unavailable)
        BackupMessage.WrongPasswordOrDamaged -> stringResource(R.string.backup_msg_wrong_password)
        BackupMessage.NotABackup -> stringResource(R.string.backup_msg_not_a_backup)
        BackupMessage.UnsupportedVersion -> stringResource(R.string.backup_msg_unsupported_version)
        BackupMessage.TooLarge -> stringResource(R.string.backup_msg_too_large)
        BackupMessage.InvalidContent -> stringResource(R.string.backup_msg_invalid_content)
        BackupMessage.ReadFailed -> stringResource(R.string.backup_msg_read_failed)
        BackupMessage.SaveFailed -> stringResource(R.string.backup_msg_save_failed)
        BackupMessage.NothingPending -> stringResource(R.string.backup_msg_nothing_pending)
    }
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.error,
        modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }.testTag("backup_message"),
    )
}

private fun passwordProblemText(problem: BackupPasswordProblem) = when (problem) {
    BackupPasswordProblem.TooShort -> R.string.backup_pw_too_short
    BackupPasswordProblem.TooLong -> R.string.backup_pw_too_long
    BackupPasswordProblem.Repetitive -> R.string.backup_pw_repetitive
}

@Composable
private fun Busy(label: Int) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MoonSpacing.Medium), modifier = Modifier.testTag("backup_busy")) {
        CircularProgressIndicator()
        Text(stringResource(label), modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    }
}

@Composable
private fun ExportForm(state: BackupUiState, fields: BackupFields, actions: BackupActions, passwordProblem: (CharArray) -> BackupPasswordProblem?) {
    var show by remember { mutableStateOf(false) }
    // Evaluated from what is typed right now; the copy is wiped straight away.
    val chars = fields.password.toChars()
    val problem = try { passwordProblem(chars) } finally { chars.fill('\u0000') }
    val typed = fields.password.text.isNotEmpty()
    val matches = fields.password.text.toString() == fields.confirm.text.toString()
    val confirmTyped = fields.confirm.text.isNotEmpty()
    val canExport = problem == null && matches && !state.busy

    Explanation(stringResource(R.string.backup_export_explanation))
    MoonCard {
        Text(stringResource(R.string.backup_export_warning), style = MaterialTheme.typography.bodyMedium)
    }
    PasswordField(
        fields.password, stringResource(R.string.backup_password_label), "backup_password", show, !state.busy,
        isError = typed && problem != null,
        support = when {
            !typed -> stringResource(R.string.backup_password_hint)
            problem != null -> stringResource(passwordProblemText(problem))
            else -> stringResource(R.string.backup_password_ok)
        },
    )
    PasswordField(
        fields.confirm, stringResource(R.string.backup_confirm_label), "backup_confirm", show, !state.busy,
        isError = confirmTyped && !matches,
        support = if (confirmTyped && !matches) stringResource(R.string.backup_confirm_mismatch) else null,
    )
    ShowPasswordToggle(show, { show = it }, !state.busy)
    MessageText(state.message)
    if (state.busy) Busy(R.string.backup_working_export)
    Button(onClick = actions.onChooseSaveLocation, enabled = canExport, modifier = Modifier.fillMaxWidth().testTag("backup_choose_location")) {
        Text(stringResource(R.string.backup_action_choose_location))
    }
    TextButton(onClick = actions.onCancel, enabled = !state.busy, modifier = Modifier.testTag("backup_cancel")) { Text(stringResource(R.string.backup_action_cancel)) }
}

@Composable
private fun ImportPassword(state: BackupUiState, fields: BackupFields, actions: BackupActions) {
    var show by remember { mutableStateOf(false) }
    Explanation(stringResource(R.string.backup_import_explanation))
    PasswordField(fields.password, stringResource(R.string.backup_import_password_label), "backup_password", show, !state.busy)
    ShowPasswordToggle(show, { show = it }, !state.busy)
    MessageText(state.message)
    if (state.busy) Busy(R.string.backup_working_read)
    Button(
        onClick = actions.onReadBackup,
        enabled = fields.password.text.isNotEmpty() && !state.busy,
        modifier = Modifier.fillMaxWidth().testTag("backup_open"),
    ) { Text(stringResource(R.string.backup_action_open)) }
    TextButton(onClick = actions.onCancel, enabled = !state.busy, modifier = Modifier.testTag("backup_cancel")) { Text(stringResource(R.string.backup_action_cancel)) }
}

private fun formatDate(date: LocalDate?): String =
    date?.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)) ?: ""

@Composable
private fun ImportConfirm(state: BackupUiState, actions: BackupActions) {
    var understood by remember { mutableStateOf(false) }
    val preview: BackupPreview = state.preview ?: return
    MoonCard {
        Text(stringResource(R.string.backup_preview_heading), style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
        Text(
            if (preview.dayCount == 0) stringResource(R.string.backup_preview_empty)
            else stringResource(R.string.backup_preview_days, preview.dayCount, formatDate(preview.firstDate), formatDate(preview.lastDate)),
            modifier = Modifier.testTag("backup_preview"),
        )
        Text(
            stringResource(R.string.backup_preview_current, preview.currentDayCount),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("backup_preview_current"),
        )
    }
    Text(
        stringResource(R.string.backup_replace_warning),
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.error,
        modifier = Modifier.testTag("backup_replace_warning"),
    )
    Row(
        modifier = Modifier.fillMaxWidth().toggleable(value = understood, enabled = !state.busy, role = Role.Checkbox, onValueChange = { understood = it }).testTag("backup_confirm_checkbox"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = understood, onCheckedChange = null, enabled = !state.busy)
        Text(stringResource(R.string.backup_replace_checkbox), modifier = Modifier.padding(start = MoonSpacing.Small))
    }
    MessageText(state.message)
    if (state.busy) Busy(R.string.backup_working_apply)
    Button(
        onClick = actions.onConfirmReplace,
        enabled = understood && !state.busy,
        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
        modifier = Modifier.fillMaxWidth().testTag("backup_replace"),
    ) { Text(stringResource(R.string.backup_action_replace)) }
    TextButton(onClick = actions.onBack, enabled = !state.busy, modifier = Modifier.testTag("backup_back")) { Text(stringResource(R.string.backup_action_back)) }
    TextButton(onClick = actions.onCancel, enabled = !state.busy, modifier = Modifier.testTag("backup_cancel")) { Text(stringResource(R.string.backup_action_cancel)) }
}

@Composable
private fun Done(state: BackupUiState, actions: BackupActions) {
    val exported = state.doneKind == BackupKind.Export
    MoonCard {
        Text(
            if (exported) stringResource(R.string.backup_done_export, state.doneDayCount) else stringResource(R.string.backup_done_import, state.doneDayCount),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag("backup_done_message"),
        )
        if (exported) {
            Text(stringResource(R.string.backup_done_export_reminder), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("backup_done_reminder"))
        } else {
            Text(stringResource(R.string.backup_done_import_note), style = MaterialTheme.typography.bodyMedium)
        }
    }
    Button(onClick = actions.onFinish, modifier = Modifier.fillMaxWidth().testTag("backup_done")) { Text(stringResource(R.string.backup_action_done)) }
}

package dev.kamidanji.moon.feature.settings

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.kamidanji.moon.core.common.AvailableUpdate
import dev.kamidanji.moon.core.common.UpdateError
import dev.kamidanji.moon.core.common.UpdateState
import dev.kamidanji.moon.core.designsystem.MoonCard
import dev.kamidanji.moon.core.designsystem.MoonSectionHeader
import dev.kamidanji.moon.core.designsystem.MoonSpacing

/** What the buttons on the updates card do. */
data class UpdateActions(
    val onCheck: () -> Unit,
    val onDownload: () -> Unit,
    val onInstall: () -> Unit,
    val onCancel: () -> Unit,
    val onPermissionPromptShown: () -> Unit,
)

@Composable
fun UpdatesCard(state: UpdatesUiState, actions: UpdateActions) {
    val context = LocalContext.current
    MoonCard(Modifier.testTag("updates_card")) {
        MoonSectionHeader(stringResource(R.string.updates_heading))
        Text(
            stringResource(R.string.updates_version, state.currentVersion),
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.testTag("updates_version"),
        )
        Text(
            stringResource(R.string.updates_privacy_note),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Column(
            Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
            verticalArrangement = Arrangement.spacedBy(MoonSpacing.Small),
        ) {
            when (val s = state.update) {
                UpdateState.Idle -> CheckButton(actions.onCheck, R.string.updates_check)
                UpdateState.Checking -> Busy(R.string.updates_checking)
                UpdateState.UpToDate -> {
                    Status(R.string.updates_up_to_date)
                    CheckButton(actions.onCheck, R.string.updates_check_again)
                }
                is UpdateState.Available -> {
                    AvailableInfo(s.update)
                    Button(onClick = actions.onDownload, modifier = Modifier.fillMaxWidth().testTag("updates_download")) {
                        Text(stringResource(R.string.updates_download))
                    }
                }
                is UpdateState.Downloading -> {
                    AvailableInfo(s.update)
                    val progress = if (s.update.sizeBytes > 0) (s.downloadedBytes.toFloat() / s.update.sizeBytes).coerceIn(0f, 1f) else 0f
                    Status(R.string.updates_downloading, (progress * 100).toInt())
                    LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().testTag("updates_progress"))
                    OutlinedButton(onClick = actions.onCancel, modifier = Modifier.fillMaxWidth().testTag("updates_cancel")) {
                        Text(stringResource(R.string.updates_cancel))
                    }
                }
                is UpdateState.Ready -> {
                    Status(R.string.updates_ready, s.update.version)
                    Text(stringResource(R.string.updates_ready_hint), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Button(onClick = actions.onInstall, modifier = Modifier.fillMaxWidth().testTag("updates_install")) {
                        Text(stringResource(R.string.updates_install))
                    }
                    if (state.needsInstallPermission) InstallPermissionPrompt(onOpened = actions.onPermissionPromptShown)
                }
                is UpdateState.WaitingForInstaller -> Status(R.string.updates_waiting_installer, s.update.version)
                is UpdateState.Failed -> {
                    Text(
                        stringResource(errorText(s.error)),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("updates_error"),
                    )
                    s.update?.let {
                        Button(onClick = actions.onDownload, modifier = Modifier.fillMaxWidth().testTag("updates_download")) {
                            Text(stringResource(R.string.updates_retry_download))
                        }
                    }
                    CheckButton(actions.onCheck, R.string.updates_check_again)
                }
            }
        }
    }
}

@Composable
private fun CheckButton(onClick: () -> Unit, label: Int) {
    OutlinedButton(onClick = onClick, modifier = Modifier.fillMaxWidth().testTag("updates_check")) { Text(stringResource(label)) }
}

@Composable
private fun Status(text: Int, vararg args: Any) {
    Text(stringResource(text, *args), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("updates_status"))
}

@Composable
private fun Busy(text: Int) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MoonSpacing.Medium)) {
        CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 3.dp)
        Text(stringResource(text), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("updates_status"))
    }
}

@Composable
private fun AvailableInfo(update: AvailableUpdate) {
    val size = Formatter.formatShortFileSize(LocalContext.current, update.sizeBytes)
    Text(stringResource(R.string.updates_available, update.version, size), style = MaterialTheme.typography.titleMedium, modifier = Modifier.testTag("updates_status"))
    if (update.notes.isNotBlank()) {
        Text(stringResource(R.string.updates_notes_heading), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        // Release notes are shown as plain text on purpose: no markup, no links.
        Text(update.notes, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("updates_notes"))
    }
}

@Composable
private fun InstallPermissionPrompt(onOpened: () -> Unit) {
    val context = LocalContext.current
    Column(Modifier.testTag("updates_permission_message"), verticalArrangement = Arrangement.spacedBy(MoonSpacing.Small)) {
        Text(stringResource(R.string.updates_permission_needed), style = MaterialTheme.typography.bodyMedium)
        OutlinedButton(
            onClick = {
                context.startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
                onOpened()
            },
            modifier = Modifier.fillMaxWidth().testTag("updates_open_permission_settings"),
        ) { Text(stringResource(R.string.updates_open_settings)) }
    }
}

private fun errorText(error: UpdateError): Int = when (error) {
    UpdateError.Network -> R.string.updates_error_network
    UpdateError.RateLimited -> R.string.updates_error_rate_limited
    UpdateError.ServerError -> R.string.updates_error_server
    UpdateError.InvalidRelease, UpdateError.Blocked -> R.string.updates_error_invalid_release
    UpdateError.InstalledVersionUnreadable -> R.string.updates_error_version_unreadable
    UpdateError.InsufficientStorage -> R.string.updates_error_storage
    UpdateError.ChecksumUnavailable, UpdateError.ChecksumMismatch, UpdateError.SizeMismatch -> R.string.updates_error_download_corrupt
    UpdateError.PackageUnreadable, UpdateError.PackageRejected -> R.string.updates_error_package_rejected
    UpdateError.FileChanged, UpdateError.InstallFailed -> R.string.updates_error_install_failed
}

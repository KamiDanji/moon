package dev.kamidanji.moon.lock

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.kamidanji.moon.R
import dev.kamidanji.moon.core.designsystem.MoonPinDots
import dev.kamidanji.moon.core.designsystem.MoonPinPad
import dev.kamidanji.moon.core.designsystem.MoonSpacing
import dev.kamidanji.moon.core.security.PinProblem
import dev.kamidanji.moon.core.security.PinRules
import dev.kamidanji.moon.core.security.RecoveryReason

/** What the lock screens can ask the rest of the app to do. Biometric actions are separate because they need the Activity. */
class LockActions(
    val onDigit: (Char) -> Unit,
    val onBackspace: () -> Unit,
    val onSubmit: () -> Unit,
    val onRestartEntry: () -> Unit,
    val onForgotPin: () -> Unit,
    val onCancelForgotPin: () -> Unit,
    val onBiometricUnlock: () -> Unit,
    val onBiometricRecover: () -> Unit,
    val onEnableBiometric: () -> Unit,
    val onSkipBiometric: () -> Unit,
    val onErase: () -> Unit,
)

@Composable
private fun LockPage(content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = MoonSpacing.Large, vertical = MoonSpacing.Large),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(MoonSpacing.Medium, Alignment.CenterVertically),
    ) { content() }
}

@Composable
fun LoadingScreen() = LockPage { CircularProgressIndicator() ; Text(stringResource(R.string.loading)) }

@Composable
private fun Heading(title: String, subtitle: String? = null) {
    Text(title, style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.onBackground, textAlign = TextAlign.Center)
    if (subtitle != null) {
        Text(subtitle, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
    }
}

@Composable
private fun Message(message: LockMessage?, lockoutSeconds: Int) {
    if (message == null) return
    val text = when (message) {
        is LockMessage.WeakPin -> stringResource(
            when (message.problem) {
                PinProblem.TooShort -> R.string.msg_pin_too_short
                PinProblem.TooLong -> R.string.msg_pin_too_long
                PinProblem.NonDigit -> R.string.msg_pin_non_digit
                PinProblem.AllIdentical -> R.string.msg_pin_identical
                PinProblem.Sequential -> R.string.msg_pin_sequential
            },
        )
        LockMessage.PinsDoNotMatch -> stringResource(R.string.msg_pins_do_not_match)
        is LockMessage.IncorrectPin ->
            if (message.attemptsBeforeLockout > 0) stringResource(R.string.msg_incorrect_pin, message.attemptsBeforeLockout)
            else stringResource(R.string.msg_incorrect_pin_final)
        LockMessage.LockedOut -> stringResource(R.string.msg_locked_out, lockoutSeconds)
        LockMessage.DatabaseCouldNotOpen -> stringResource(R.string.msg_database_failed)
        LockMessage.GenericError -> stringResource(R.string.msg_generic_error)
        LockMessage.BiometricsChanged -> stringResource(R.string.msg_biometrics_changed)
        LockMessage.BiometricFailed -> stringResource(R.string.msg_biometric_failed)
        LockMessage.ResetFailed -> stringResource(R.string.msg_reset_failed)
        LockMessage.PinResetFailed -> stringResource(R.string.msg_pin_reset_failed)
    }
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
}

@Composable
private fun PinEntry(state: LockUiState, actions: LockActions) {
    val resources = LocalResources.current
    MoonPinDots(
        length = state.pinLength,
        maxLength = PinRules.MAX_LENGTH,
        description = stringResource(R.string.pin_entered_count, state.pinLength),
    )
    Message(state.message, state.lockoutSeconds)
    Spacer(Modifier.height(MoonSpacing.Small))
    MoonPinPad(
        onDigit = actions.onDigit,
        onBackspace = actions.onBackspace,
        enabled = !state.busy && state.lockoutSeconds == 0,
        backspaceLabel = stringResource(R.string.pin_delete),
        digitDescription = { resources.getString(R.string.pin_digit, it.toString()) },
    )
}

/** First-time setup, and "set a new PIN" after biometric recovery. Two entries: enter, then confirm. */
@Composable
fun SetPinScreen(state: LockUiState, actions: LockActions, recovery: Boolean) {
    val confirming = state.step == PinStep.Confirm
    LockPage {
        Heading(
            title = stringResource(
                when {
                    confirming -> R.string.setup_confirm_title
                    recovery -> R.string.newpin_title
                    else -> R.string.setup_title
                },
            ),
            subtitle = stringResource(
                when {
                    confirming -> R.string.setup_confirm_subtitle
                    recovery -> R.string.newpin_subtitle
                    else -> R.string.setup_subtitle
                },
            ),
        )
        PinEntry(state, actions)
        Button(onClick = actions.onSubmit, enabled = state.canSubmit, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(if (confirming) R.string.action_confirm else R.string.action_continue))
        }
        if (confirming) {
            TextButton(onClick = actions.onRestartEntry, enabled = !state.busy) { Text(stringResource(R.string.action_back)) }
        }
    }
}

@Composable
fun OfferBiometricScreen(state: LockUiState, actions: LockActions) = LockPage {
    Heading(stringResource(R.string.offer_title), stringResource(R.string.offer_message))
    Message(state.message, 0)
    Button(onClick = actions.onEnableBiometric, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.offer_enable))
    }
    TextButton(onClick = actions.onSkipBiometric, enabled = !state.busy) { Text(stringResource(R.string.offer_skip)) }
}

@Composable
fun UnlockScreen(state: LockUiState, actions: LockActions) = LockPage {
    Heading(stringResource(R.string.unlock_title), stringResource(R.string.unlock_subtitle))
    PinEntry(state, actions)
    Button(onClick = actions.onSubmit, enabled = state.canSubmit, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.action_unlock))
    }
    if (state.biometricEnabled) {
        OutlinedButton(onClick = actions.onBiometricUnlock, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.action_use_biometric))
        }
    }
    TextButton(onClick = actions.onForgotPin, enabled = !state.busy) { Text(stringResource(R.string.action_forgot_pin)) }
}

@Composable
fun ForgotPinScreen(state: LockUiState, actions: LockActions) = LockPage {
    Heading(stringResource(R.string.forgot_title), stringResource(R.string.forgot_message))
    Message(state.message, 0)
    if (state.biometricEnabled) {
        Text(stringResource(R.string.forgot_biometric_heading), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
        Text(stringResource(R.string.forgot_biometric_message), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
        Button(onClick = actions.onBiometricRecover, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.forgot_biometric_action))
        }
    } else {
        Text(stringResource(R.string.forgot_no_biometric), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
    }
    HorizontalDivider(Modifier.padding(vertical = MoonSpacing.Small))
    EraseSection(busy = state.busy, onErase = actions.onErase)
    TextButton(onClick = actions.onCancelForgotPin, enabled = !state.busy) { Text(stringResource(R.string.action_cancel)) }
}

@Composable
fun RecoveryScreen(state: LockUiState, actions: LockActions) = LockPage {
    Heading(
        title = stringResource(R.string.recovery_title),
        subtitle = stringResource(
            if (state.recoveryReason == RecoveryReason.KeysLost) R.string.recovery_keys_lost else R.string.recovery_data_corrupt,
        ),
    )
    Message(state.message, 0)
    EraseSection(busy = state.busy, onErase = actions.onErase)
}

/** The irreversible action: it stays disabled until the person ticks the acknowledgement. */
@Composable
private fun EraseSection(busy: Boolean, onErase: () -> Unit) {
    var understood by rememberSaveable { mutableStateOf(false) }
    Text(stringResource(R.string.erase_heading), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.error)
    Text(stringResource(R.string.erase_warning), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
    Row(
        modifier = Modifier.fillMaxWidth().toggleable(value = understood, role = Role.Checkbox, enabled = !busy, onValueChange = { understood = it }),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = understood, onCheckedChange = null, enabled = !busy)
        Text(stringResource(R.string.erase_checkbox), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(start = MoonSpacing.Small))
    }
    Button(
        onClick = onErase,
        enabled = understood && !busy,
        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
        modifier = Modifier.fillMaxWidth(),
    ) { Text(stringResource(R.string.erase_action)) }
}

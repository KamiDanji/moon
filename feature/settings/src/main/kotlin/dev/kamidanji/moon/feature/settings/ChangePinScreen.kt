package dev.kamidanji.moon.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import dev.kamidanji.moon.core.common.NewPinProblem
import dev.kamidanji.moon.core.common.PinLimits
import dev.kamidanji.moon.core.designsystem.MoonPinDots
import dev.kamidanji.moon.core.designsystem.MoonPinPad
import dev.kamidanji.moon.core.designsystem.MoonScreen
import dev.kamidanji.moon.core.designsystem.MoonSpacing

class ChangePinActions(
    val onDigit: (Char) -> Unit,
    val onBackspace: () -> Unit,
    val onSubmit: () -> Unit,
    val onBack: () -> Unit,
    val onCancel: () -> Unit,
)

/** The three-step change-PIN page, shown in place of the Settings list. PIN digits never leave the keypad callbacks. */
@Composable
fun ChangePinScreen(state: ChangePinUiState, actions: ChangePinActions) {
    val resources = LocalResources.current
    MoonScreen(title = stringResource(R.string.changepin_title)) {
        Column(
            modifier = Modifier.fillMaxWidth().testTag("changepin_screen"),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(MoonSpacing.Medium),
        ) {
            Text(
                stringResource(
                    when (state.step) {
                        ChangePinStep.Current -> R.string.changepin_step_current
                        ChangePinStep.New -> R.string.changepin_step_new
                        ChangePinStep.Confirm -> R.string.changepin_step_confirm
                    },
                ),
                style = MaterialTheme.typography.titleLarge,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { heading(); liveRegion = LiveRegionMode.Polite }.testTag("changepin_step"),
            )
            Text(
                stringResource(
                    when (state.step) {
                        ChangePinStep.Current -> R.string.changepin_hint_current
                        ChangePinStep.New -> R.string.changepin_hint_new
                        ChangePinStep.Confirm -> R.string.changepin_hint_confirm
                    },
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            MoonPinDots(
                length = state.pinLength,
                maxLength = PinLimits.MAX_LENGTH,
                description = stringResource(R.string.changepin_digits_entered, state.pinLength),
                modifier = Modifier.testTag("changepin_dots"),
            )
            MessageText(state)
            if (state.busy) CircularProgressIndicator(modifier = Modifier.testTag("changepin_busy"))
            Spacer(Modifier.height(MoonSpacing.Small))
            MoonPinPad(
                onDigit = actions.onDigit,
                onBackspace = actions.onBackspace,
                enabled = !state.busy && state.lockoutSeconds == 0,
                backspaceLabel = stringResource(R.string.changepin_delete),
                digitDescription = { resources.getString(R.string.changepin_digit, it.toString()) },
            )
            Button(
                onClick = actions.onSubmit,
                enabled = state.canSubmit,
                modifier = Modifier.fillMaxWidth().testTag("changepin_submit"),
            ) {
                Text(stringResource(if (state.step == ChangePinStep.Confirm) R.string.changepin_action_change else R.string.changepin_action_continue))
            }
            if (state.step != ChangePinStep.Current) {
                TextButton(onClick = actions.onBack, enabled = !state.busy, modifier = Modifier.testTag("changepin_back")) {
                    Text(stringResource(R.string.changepin_action_back))
                }
            }
            TextButton(onClick = actions.onCancel, modifier = Modifier.testTag("changepin_cancel")) {
                Text(stringResource(R.string.changepin_action_cancel))
            }
        }
    }
}

@Composable
private fun MessageText(state: ChangePinUiState) {
    val message = state.message ?: return
    val text = when (message) {
        is ChangePinMessage.WrongCurrent ->
            if (message.attemptsBeforeLockout > 0) stringResource(R.string.changepin_msg_wrong_current, message.attemptsBeforeLockout)
            else stringResource(R.string.changepin_msg_wrong_current_final)
        ChangePinMessage.LockedOut -> stringResource(R.string.changepin_msg_locked_out, state.lockoutSeconds)
        is ChangePinMessage.InvalidNew -> stringResource(
            when (message.problem) {
                NewPinProblem.TooShort -> R.string.changepin_msg_too_short
                NewPinProblem.TooLong -> R.string.changepin_msg_too_long
                NewPinProblem.NonDigit -> R.string.changepin_msg_non_digit
                NewPinProblem.AllIdentical -> R.string.changepin_msg_identical
                NewPinProblem.Sequential -> R.string.changepin_msg_sequential
            },
        )
        ChangePinMessage.SameAsCurrent -> stringResource(R.string.changepin_msg_same)
        ChangePinMessage.Mismatch -> stringResource(R.string.changepin_msg_mismatch)
        ChangePinMessage.RecoveryRequired -> stringResource(R.string.changepin_msg_recovery)
        ChangePinMessage.Failed -> stringResource(R.string.changepin_msg_failed)
    }
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.error,
        textAlign = TextAlign.Center,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag("changepin_message"),
    )
}

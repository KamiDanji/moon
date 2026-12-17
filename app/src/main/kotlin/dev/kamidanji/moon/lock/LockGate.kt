package dev.kamidanji.moon.lock

import android.content.Context
import android.content.ContextWrapper
import androidx.compose.animation.Crossfade
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.kamidanji.moon.AppContainer
import dev.kamidanji.moon.R
import dev.kamidanji.moon.core.designsystem.MoonMotion
import dev.kamidanji.moon.core.security.BiometricAuthorizer
import dev.kamidanji.moon.core.security.BiometricPromptAuthorizer

/**
 * Shows [content] only while the app is unlocked; otherwise shows setup, unlock or recovery.
 * The app's screens are not even composed while locked.
 */
@Composable
fun LockGate(container: AppContainer, content: @Composable () -> Unit) {
    val viewModel: LockViewModel = viewModel(factory = LockViewModel.factory(container))
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    val context = LocalContext.current
    val unlockTitle = stringResource(R.string.biometric_title)
    val unlockSubtitle = stringResource(R.string.biometric_subtitle)
    val enableTitle = stringResource(R.string.biometric_enable_title)
    val cancel = stringResource(R.string.action_cancel)
    // The prompt needs a FragmentActivity. If there is none (a test host), the biometric buttons do nothing.
    fun authorizer(title: String): BiometricAuthorizer? =
        context.findFragmentActivity()?.let { BiometricPromptAuthorizer(it, title, unlockSubtitle, cancel) }

    val actions = remember(viewModel, context, unlockTitle, enableTitle) {
        LockActions(
            onDigit = viewModel::onDigit,
            onBackspace = viewModel::onBackspace,
            onSubmit = viewModel::onSubmit,
            onRestartEntry = viewModel::onRestartEntry,
            onForgotPin = viewModel::onForgotPin,
            onCancelForgotPin = viewModel::onCancelForgotPin,
            onBiometricUnlock = { authorizer(unlockTitle)?.let(viewModel::unlockWithBiometric) },
            onBiometricRecover = { authorizer(unlockTitle)?.let(viewModel::recoverWithBiometric) },
            onEnableBiometric = { authorizer(enableTitle)?.let(viewModel::enableBiometric) },
            onSkipBiometric = viewModel::skipBiometricOffer,
            onErase = viewModel::eraseAndReset,
        )
    }

    Crossfade(targetState = state.screen, animationSpec = MoonMotion.medium(), label = "lock") { screen ->
        when (screen) {
            LockScreen.Loading -> LoadingScreen()
            LockScreen.Setup -> SetPinScreen(state, actions, recovery = false)
            LockScreen.NewPin -> SetPinScreen(state, actions, recovery = true)
            LockScreen.OfferBiometric -> OfferBiometricScreen(state, actions)
            LockScreen.Unlock -> UnlockScreen(state, actions)
            LockScreen.ForgotPin -> ForgotPinScreen(state, actions)
            LockScreen.Recovery -> RecoveryScreen(state, actions)
            LockScreen.Unlocked -> content()
        }
    }
}

internal fun Context.findFragmentActivity(): FragmentActivity? {
    var c: Context? = this
    while (c is ContextWrapper) {
        if (c is FragmentActivity) return c
        c = c.baseContext
    }
    return null
}

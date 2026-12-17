package dev.kamidanji.moon.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import dev.kamidanji.moon.AppContainer
import dev.kamidanji.moon.R
import dev.kamidanji.moon.core.security.BiometricPromptAuthorizer
import dev.kamidanji.moon.feature.settings.SettingsRoute
import dev.kamidanji.moon.lock.findFragmentActivity

/**
 * Settings needs a biometric prompt to turn biometrics on, but the settings feature must not know about
 * the security module. This destination hands the container a prompt tied to the current screen, and takes it
 * back as soon as the screen leaves composition so no Activity is retained.
 */
@Composable
fun SettingsDestination(container: AppContainer) {
    val context = LocalContext.current
    val title = stringResource(R.string.biometric_enable_title)
    val subtitle = stringResource(R.string.biometric_subtitle)
    val cancel = stringResource(R.string.action_cancel)
    DisposableEffect(container, context, title, subtitle, cancel) {
        container.settingsAuthorizer = context.findFragmentActivity()?.let { BiometricPromptAuthorizer(it, title, subtitle, cancel) }
        onDispose { container.settingsAuthorizer = null }
    }
    SettingsRoute(container.securitySettings, container.appUpdates, container.dataBackup, container.reminders)
}

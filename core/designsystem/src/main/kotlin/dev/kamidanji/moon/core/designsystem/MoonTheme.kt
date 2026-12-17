package dev.kamidanji.moon.core.designsystem

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext

/**
 * Moon's Material 3 Expressive theme.
 *
 * @param darkTheme follows the system setting by default.
 * @param dynamicColor off by default so Moon's own identity is not replaced by the wallpaper palette. Turning it
 *   on (Android 12+) is possible but nothing in the app does so yet.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun MoonTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    val colors = when {
        dynamicColor && Build.VERSION.SDK_INT >= 31 -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> MoonColors.Dark
        else -> MoonColors.Light
    }
    MaterialExpressiveTheme(
        colorScheme = colors,
        motionScheme = MoonMotion.scheme(),
        shapes = MoonShapes.Default,
        typography = MoonTypography.Default,
        content = content,
    )
}

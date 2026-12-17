package dev.kamidanji.moon.core.designsystem

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

/**
 * Moon's colour schemes, built from the four brand colours ([MoonPalette]).
 *
 * The brand colours are light pastels, so they sit in the *container* roles (where dark text goes on top of
 * them) and in the dark theme's primary roles. The light theme's `primary`, `secondary` and `tertiary` are deeper
 * tones of the same hues so that text and controls stay readable on warm cream. `MoonColorsTest` checks the
 * text/background pairs against WCAG AA (4.5:1).
 */
object MoonColors {
    val Light: ColorScheme = lightColorScheme(
        primary = Color(0xFF6E4F86),
        onPrimary = Color(0xFFFFFFFF),
        primaryContainer = MoonPalette.Lavender,
        onPrimaryContainer = Color(0xFF2E1A3D),
        secondary = Color(0xFF8A4A58),
        onSecondary = Color(0xFFFFFFFF),
        secondaryContainer = MoonPalette.DustyRose,
        onSecondaryContainer = Color(0xFF4A1F2A),
        tertiary = Color(0xFF3F6A4B),
        onTertiary = Color(0xFFFFFFFF),
        tertiaryContainer = MoonPalette.Sage,
        onTertiaryContainer = Color(0xFF14301F),
        background = MoonPalette.WarmCream,
        onBackground = Color(0xFF2B2430),
        surface = MoonPalette.WarmCream,
        onSurface = Color(0xFF2B2430),
        surfaceVariant = Color(0xFFEDE4DF),
        onSurfaceVariant = Color(0xFF52484F),
        surfaceTint = Color(0xFF6E4F86),
        surfaceContainerLowest = Color(0xFFFFFDF9),
        surfaceContainerLow = Color(0xFFF3EDE2),
        surfaceContainer = Color(0xFFEFE8DC),
        surfaceContainerHigh = Color(0xFFEAE2D6),
        surfaceContainerHighest = Color(0xFFE4DCD0),
        outline = Color(0xFF7A6F78),
        outlineVariant = Color(0xFFD3C9CF),
        error = Color(0xFFB3261E),
        onError = Color(0xFFFFFFFF),
        errorContainer = Color(0xFFF9DEDC),
        onErrorContainer = Color(0xFF410E0B),
        inverseSurface = Color(0xFF3F3844),
        inverseOnSurface = Color(0xFFF6EEF2),
        inversePrimary = MoonPalette.Lavender,
    )

    val Dark: ColorScheme = darkColorScheme(
        primary = MoonPalette.Lavender,
        onPrimary = Color(0xFF38204A),
        primaryContainer = Color(0xFF55406A),
        onPrimaryContainer = Color(0xFFEBD6F7),
        secondary = MoonPalette.DustyRose,
        onSecondary = Color(0xFF4A1F2A),
        secondaryContainer = Color(0xFF6A3744),
        onSecondaryContainer = Color(0xFFFFD9DF),
        tertiary = MoonPalette.Sage,
        onTertiary = Color(0xFF14301F),
        tertiaryContainer = Color(0xFF2F5238),
        onTertiaryContainer = Color(0xFFC3E3CA),
        background = Color(0xFF16121A),
        onBackground = Color(0xFFE9E1EA),
        surface = Color(0xFF16121A),
        onSurface = Color(0xFFE9E1EA),
        surfaceVariant = Color(0xFF4A4350),
        onSurfaceVariant = Color(0xFFCFC5D2),
        surfaceTint = MoonPalette.Lavender,
        surfaceContainerLowest = Color(0xFF110D15),
        surfaceContainerLow = Color(0xFF1E1923),
        surfaceContainer = Color(0xFF231D28),
        surfaceContainerHigh = Color(0xFF2D2733),
        surfaceContainerHighest = Color(0xFF38313E),
        outline = Color(0xFF988E9C),
        outlineVariant = Color(0xFF4A4350),
        error = Color(0xFFFFB4AB),
        onError = Color(0xFF690005),
        errorContainer = Color(0xFF93000A),
        onErrorContainer = Color(0xFFFFDAD6),
        inverseSurface = Color(0xFFE9E1EA),
        inverseOnSurface = Color(0xFF332D38),
        inversePrimary = Color(0xFF6E4F86),
    )
}

package dev.kamidanji.moon.core.designsystem

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import kotlin.math.pow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MoonColorsTest {
    private fun channel(v: Int): Double {
        val c = v / 255.0
        return if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    }

    private fun luminance(color: Color): Double {
        val argb = color.toArgb()
        return 0.2126 * channel((argb shr 16) and 0xFF) + 0.7152 * channel((argb shr 8) and 0xFF) + 0.0722 * channel(argb and 0xFF)
    }

    private fun contrast(a: Color, b: Color): Double {
        val (hi, lo) = luminance(a).let { la -> luminance(b).let { lb -> maxOf(la, lb) to minOf(la, lb) } }
        return (hi + 0.05) / (lo + 0.05)
    }

    private fun textPairs(c: ColorScheme) = mapOf(
        "onBackground/background" to (c.onBackground to c.background),
        "onSurface/surface" to (c.onSurface to c.surface),
        "onSurfaceVariant/surfaceVariant" to (c.onSurfaceVariant to c.surfaceVariant),
        "onSurfaceVariant/surface" to (c.onSurfaceVariant to c.surface),
        "onSurface/surfaceContainer" to (c.onSurface to c.surfaceContainer),
        "onSurfaceVariant/surfaceContainer" to (c.onSurfaceVariant to c.surfaceContainer),
        "onSurface/surfaceContainerHighest" to (c.onSurface to c.surfaceContainerHighest),
        "onPrimary/primary" to (c.onPrimary to c.primary),
        "onPrimaryContainer/primaryContainer" to (c.onPrimaryContainer to c.primaryContainer),
        "onSecondary/secondary" to (c.onSecondary to c.secondary),
        "onSecondaryContainer/secondaryContainer" to (c.onSecondaryContainer to c.secondaryContainer),
        "onTertiary/tertiary" to (c.onTertiary to c.tertiary),
        "onTertiaryContainer/tertiaryContainer" to (c.onTertiaryContainer to c.tertiaryContainer),
        "onError/error" to (c.onError to c.error),
        "onErrorContainer/errorContainer" to (c.onErrorContainer to c.errorContainer),
        "primary text on background" to (c.primary to c.background),
        "inverseOnSurface/inverseSurface" to (c.inverseOnSurface to c.inverseSurface),
        "error text on background" to (c.error to c.background),
    )

    private fun assertReadable(name: String, scheme: ColorScheme) {
        val failures = textPairs(scheme).filter { (_, p) -> contrast(p.first, p.second) < 4.5 }
            .map { (label, p) -> "$label = ${"%.2f".format(contrast(p.first, p.second))}" }
        assertTrue("$name theme pairs below WCAG AA 4.5:1: $failures", failures.isEmpty())
    }

    @Test fun lightThemeTextMeetsWcagAa() = assertReadable("light", MoonColors.Light)

    @Test fun darkThemeTextMeetsWcagAa() = assertReadable("dark", MoonColors.Dark)

    @Test fun brandColoursAreKeptWhereTheBrandIsMeant() {
        assertEquals(MoonPalette.WarmCream, MoonColors.Light.background)
        assertEquals(MoonPalette.Lavender, MoonColors.Light.primaryContainer)
        assertEquals(MoonPalette.DustyRose, MoonColors.Light.secondaryContainer)
        assertEquals(MoonPalette.Sage, MoonColors.Light.tertiaryContainer)
        assertEquals(MoonPalette.Lavender, MoonColors.Dark.primary)
        assertEquals(MoonPalette.DustyRose, MoonColors.Dark.secondary)
        assertEquals(MoonPalette.Sage, MoonColors.Dark.tertiary)
    }

    @Test fun lightAndDarkAreActuallyDifferent() {
        assertNotEquals(MoonColors.Light.background, MoonColors.Dark.background)
        assertTrue(luminance(MoonColors.Light.background) > 0.5)
        assertTrue(luminance(MoonColors.Dark.background) < 0.05)
    }

    @Test fun theBrandPastelsAloneWouldNotBeReadableAsTextOnCream() {
        // Documents why the light theme uses deeper tones for primary: Lavender on Warm cream fails AA.
        assertTrue(contrast(MoonPalette.Lavender, MoonPalette.WarmCream) < 3.0)
    }
}

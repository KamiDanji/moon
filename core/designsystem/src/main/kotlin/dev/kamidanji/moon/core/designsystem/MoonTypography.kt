package dev.kamidanji.moon.core.designsystem

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * Material 3 type scale with a softer, more open feel: medium-weight headings and
 * generous line heights for readability. System fonts only (no bundled font, so no extra dependency).
 */
object MoonTypography {
    private val base = Typography()

    val Default: Typography = base.copy(
        displayLarge = base.displayLarge.soft(FontWeight.Medium),
        displayMedium = base.displayMedium.soft(FontWeight.Medium),
        displaySmall = base.displaySmall.soft(FontWeight.Medium),
        headlineLarge = base.headlineLarge.soft(FontWeight.Medium),
        headlineMedium = base.headlineMedium.soft(FontWeight.Medium),
        headlineSmall = base.headlineSmall.soft(FontWeight.Medium),
        titleLarge = base.titleLarge.soft(FontWeight.Medium),
        titleMedium = base.titleMedium.soft(FontWeight.Medium),
        titleSmall = base.titleSmall.soft(FontWeight.Medium),
        bodyLarge = base.bodyLarge.copy(lineHeight = 26.sp, letterSpacing = 0.3.sp),
        bodyMedium = base.bodyMedium.copy(lineHeight = 22.sp, letterSpacing = 0.25.sp),
        bodySmall = base.bodySmall.copy(lineHeight = 18.sp),
        labelLarge = base.labelLarge.soft(FontWeight.Medium),
    )

    private fun TextStyle.soft(weight: FontWeight) = copy(fontWeight = weight)
}

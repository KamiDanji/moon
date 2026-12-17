package dev.kamidanji.moon.core.designsystem

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MotionScheme

/**
 * Motion for Moon: calm and subtle. Uses the Material 3 *standard* motion scheme (smooth, barely any overshoot)
 * rather than the bouncier expressive one, plus a few shared durations.
 */
object MoonMotion {
    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    fun scheme(): MotionScheme = MotionScheme.standard()

    const val ShortMillis = 150
    const val MediumMillis = 300

    fun <T> short() = tween<T>(ShortMillis, easing = FastOutSlowInEasing)
    fun <T> medium() = tween<T>(MediumMillis, easing = FastOutSlowInEasing)
}

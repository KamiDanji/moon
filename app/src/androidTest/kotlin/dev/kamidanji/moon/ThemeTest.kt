package dev.kamidanji.moon

import android.content.res.Configuration
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import dev.kamidanji.moon.core.designsystem.MoonColors
import dev.kamidanji.moon.core.designsystem.MoonTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class ThemeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun switchingBetweenLightAndDarkChangesTheColours() {
        var dark by mutableStateOf(false)
        var background = Color.Unspecified
        var primary = Color.Unspecified
        compose.setContent {
            MoonTheme(darkTheme = dark) {
                background = MaterialTheme.colorScheme.background
                primary = MaterialTheme.colorScheme.primary
                Box {}
            }
        }
        compose.waitForIdle()
        assertEquals(MoonColors.Light.background, background)
        assertEquals(MoonColors.Light.primary, primary)

        dark = true
        compose.waitForIdle()
        assertEquals(MoonColors.Dark.background, background)
        assertEquals(MoonColors.Dark.primary, primary)

        dark = false
        compose.waitForIdle()
        assertEquals(MoonColors.Light.background, background)
    }

    private fun themeFor(uiMode: Int): Color {
        var background = Color.Unspecified
        val config = Configuration(compose.activity.resources.configuration).apply {
            this.uiMode = (this.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or uiMode
        }
        compose.setContent {
            CompositionLocalProvider(LocalConfiguration provides config) {
                MoonTheme { background = MaterialTheme.colorScheme.background; Box {} }
            }
        }
        compose.waitForIdle()
        return background
    }

    @Test fun followsTheSystemDarkModeSettingByDefault() {
        assertEquals(MoonColors.Dark.background, themeFor(Configuration.UI_MODE_NIGHT_YES))
    }

    @Test fun followsTheSystemLightModeSettingByDefault() {
        assertEquals(MoonColors.Light.background, themeFor(Configuration.UI_MODE_NIGHT_NO))
    }

    @Test fun dynamicColourDoesNotOverrideTheMoonIdentityByDefault() {
        var primary = Color.Unspecified
        compose.setContent { MoonTheme(darkTheme = false) { primary = MaterialTheme.colorScheme.primary; Box {} } }
        compose.waitForIdle()
        assertEquals(MoonColors.Light.primary, primary) // on API 36, which supports dynamic colour
    }
}

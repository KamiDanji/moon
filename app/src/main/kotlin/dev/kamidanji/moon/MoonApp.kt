package dev.kamidanji.moon

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import dev.kamidanji.moon.core.designsystem.MoonTheme
import dev.kamidanji.moon.lock.LockGate
import dev.kamidanji.moon.navigation.MoonShell

/**
 * Root composable: the theme, the lock gate, and, only while unlocked, the navigation shell.
 * [darkTheme] defaults to the system setting (null); tests pass an explicit value.
 */
@Composable
fun MoonApp(container: AppContainer, darkTheme: Boolean? = null) {
    // The surface gives every screen (including the lock screens) the theme's background and default text colour.
    val content: @Composable () -> Unit = {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background, contentColor = MaterialTheme.colorScheme.onBackground) {
            LockGate(container) { MoonShell(container) }
        }
    }
    if (darkTheme == null) MoonTheme(content = content) else MoonTheme(darkTheme = darkTheme, content = content)
}

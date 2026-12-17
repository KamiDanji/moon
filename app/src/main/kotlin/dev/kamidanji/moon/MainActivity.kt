package dev.kamidanji.moon

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import dev.kamidanji.moon.feature.home.HomeScreen

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Keeps cycle data out of screenshots, screen recordings and the recent-apps thumbnail.
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        // Structural placeholder: top-level navigation and MoonTheme arrive in the next ticket.
        setContent {
            MaterialTheme {
                Surface { HomeScreen() }
            }
        }
    }
}

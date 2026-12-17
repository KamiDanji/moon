package dev.kamidanji.moon.navigation

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Settings
import androidx.compose.ui.graphics.vector.ImageVector
import dev.kamidanji.moon.R

/** The five top-level destinations, in navigation order. Home is the start destination. */
enum class MoonDestination(val route: String, @StringRes val label: Int, val icon: ImageVector) {
    Home("home", R.string.nav_home, Icons.Filled.Home),
    Calendar("calendar", R.string.nav_calendar, Icons.Filled.DateRange),
    Logging("logging", R.string.nav_logging, Icons.Filled.Edit),
    Insights("insights", R.string.nav_insights, Icons.Filled.Info),
    Settings("settings", R.string.nav_settings, Icons.Filled.Settings),
}

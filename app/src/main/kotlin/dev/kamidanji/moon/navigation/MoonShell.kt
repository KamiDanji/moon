package dev.kamidanji.moon.navigation

import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import dev.kamidanji.moon.core.designsystem.MoonMotion
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.navArgument
import dev.kamidanji.moon.AppContainer
import java.time.LocalDate
import dev.kamidanji.moon.feature.calendar.CalendarRoute
import dev.kamidanji.moon.feature.home.HomeRoute
import dev.kamidanji.moon.feature.insights.InsightsRoute
import dev.kamidanji.moon.feature.logging.LoggingRoute
import dev.kamidanji.moon.feature.settings.SettingsRoute

/**
 * The app once unlocked: a navigation bar on phones, a rail on larger screens (chosen by the adaptive
 * navigation suite), and the five destinations.
 *
 * Switching tabs keeps one entry per tab and restores its state. Back from any other tab goes to Home;
 * back from Home leaves the app.
 */
@Composable
fun MoonShell(container: AppContainer) {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = backStackEntry?.destination

    NavigationSuiteScaffold(
        navigationSuiteItems = {
            MoonDestination.entries.forEach { destination ->
                item(
                    selected = currentDestination?.hierarchy?.any { it.route?.substringBefore('?') == destination.route } == true,
                    onClick = {
                        navController.navigate(destination.route) {
                            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                            launchSingleTop = true
                            restoreState = true
                        }
                    },
                    icon = { Icon(destination.icon, contentDescription = null) },
                    label = { Text(stringResource(destination.label)) },
                    modifier = Modifier.testTag("nav_${destination.route}"),
                )
            }
        },
    ) {
        NavHost(
            navController = navController,
            startDestination = MoonDestination.Home.route,
            enterTransition = { fadeIn(MoonMotion.medium()) },
            exitTransition = { fadeOut(MoonMotion.short()) },
            popEnterTransition = { fadeIn(MoonMotion.medium()) },
            popExitTransition = { fadeOut(MoonMotion.short()) },
        ) {
            composable(MoonDestination.Home.route) {
                HomeRoute(container.cycleUseCases, onLogToday = { navController.openLogging(null) })
            }
            composable(MoonDestination.Calendar.route) {
                CalendarRoute(container.cycleUseCases, onLogDate = { navController.openLogging(it) })
            }
            composable(
                route = LOGGING_PATTERN,
                arguments = listOf(navArgument(LOGGING_DATE_ARG) { type = NavType.StringType; nullable = true; defaultValue = null }),
            ) { entry ->
                val date = entry.arguments?.getString(LOGGING_DATE_ARG)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
                LoggingRoute(container.cycleUseCases, date)
            }
            composable(MoonDestination.Insights.route) { InsightsRoute(container.cycleUseCases) }
            composable(MoonDestination.Settings.route) { SettingsDestination(container) }
        }
    }
}

private const val LOGGING_DATE_ARG = "date"
private val LOGGING_PATTERN = "${MoonDestination.Logging.route}?$LOGGING_DATE_ARG={$LOGGING_DATE_ARG}"

/** Opens the logging tab for [date] (today when null) from another screen. */
private fun NavHostController.openLogging(date: LocalDate?) {
    val route = if (date == null) MoonDestination.Logging.route else "${MoonDestination.Logging.route}?$LOGGING_DATE_ARG=$date"
    navigate(route) {
        popUpTo(graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
    }
}

package dev.kamidanji.moon

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** The Settings "Reminders" card inside the real app shell, with the real (isolated) reminder service. */
class RemindersUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val env = TestContainer()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun allowed() = context.getSystemService(NotificationManager::class.java).areNotificationsEnabled()

    @Before fun provision() = env.provision()

    @After fun cleanUp() = env.cleanUp()

    private fun openSettings() {
        compose.setContent { MoonApp(env.container, darkTheme = false) }
        compose.waitForTag("home_today_card")
        compose.onNodeWithTag("nav_settings").performClick()
        compose.waitForTag("reminders_card")
    }

    private fun tap(tag: String) = compose.onNodeWithTag(tag).performScrollTo().performClick()
    private fun gone(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty()

    @Test fun everythingStartsOffAndTheHeadsUpExplainsWhatItNeeds() {
        openSettings()
        compose.onNodeWithTag("reminders_daily_switch").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("reminders_headsup_note").performScrollTo().assertIsDisplayed()
        assertTrue(gone("reminders_time_button"))
        assertTrue(gone("reminders_lead_2"))
    }

    @Test fun turningOnAReminderExplainsFirstAndNotNowLeavesItOff() {
        assumeFalse("notifications are already allowed on this device", allowed())
        openSettings()
        tap("reminders_daily_switch")
        compose.waitForTag("reminders_explain_continue")
        compose.onNodeWithTag("reminders_explain_cancel").performClick()
        compose.waitForIdle()
        assertTrue(gone("reminders_time_button"))
        assertTrue(gone("reminders_explain_continue"))
    }

    @Test fun withNotificationsAllowedTheChoicesAreShownAndKept() {
        InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        assumeTrue("notifications are blocked in system settings", allowed())
        openSettings()
        tap("reminders_daily_switch")
        compose.waitForTag("reminders_time_button")
        tap("reminders_headsup_switch")
        compose.waitForTag("reminders_lead_3")
        tap("reminders_lead_3")
        compose.waitForIdle()
        // Leave and come back: the choices are read from the saved record.
        compose.onNodeWithTag("nav_home").performClick()
        compose.waitForTag("home_today_card")
        compose.onNodeWithTag("nav_settings").performClick()
        compose.waitForTag("reminders_time_button")
        compose.onNodeWithTag("reminders_lead_3").performScrollTo().assertIsDisplayed()
        tap("reminders_daily_switch")
        compose.waitUntil(5_000) { gone("reminders_time_button") }
    }
}

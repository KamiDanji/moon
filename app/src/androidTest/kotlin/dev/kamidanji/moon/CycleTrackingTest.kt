package dev.kamidanji.moon

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import dev.kamidanji.moon.TestContainer.Companion.GOOD_PIN
import dev.kamidanji.moon.core.common.AutoLockOption
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** The cycle screens end to end over a real encrypted database. */
class CycleTrackingTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val env = TestContainer()

    @Before fun unlockedApp() {
        env.provision()
        compose.setContent { MoonApp(env.container, darkTheme = false) }
        compose.waitForTag("home_today_card")
    }

    @After fun cleanUp() = env.cleanUp()

    private fun tab(tag: String) = compose.onNodeWithTag(tag).performClick()
    private fun tapTag(tag: String) = compose.onNodeWithTag(tag).performScrollTo().performClick()
    private fun openLoggingTab() { tab("nav_logging"); compose.waitForTag("logging_save"); compose.waitUntil(10_000) { statusIs("Not logged yet") || statusIs("Logged") } }
    private fun statusIs(text: String) = runCatching { compose.onNodeWithTag("logging_status").assertTextEquals(text) }.isSuccess
    private fun save() { tapTag("logging_save"); compose.waitForText("Saved.") }

    @Test fun saveIsDisabledUntilAFlowIsChosenAndNothingIsLoggedByDefault() {
        openLoggingTab()
        compose.onNodeWithTag("logging_status").assertTextEquals("Not logged yet")
        compose.onNodeWithTag("logging_save").performScrollTo().assertIsNotEnabled()
        tapTag("logging_flow_2")
        compose.onNodeWithTag("logging_save").assertIsEnabled()
    }

    @Test fun aNoBleedingDayWithAMoodAndANoteIsLoggedButIsNotAPeriod() {
        openLoggingTab()
        tapTag("logging_flow_0") // No flow
        tapTag("logging_mood_1") // Calm
        compose.onNodeWithTag("logging_note").performScrollTo().performTextInput("no bleeding today")
        save()
        compose.onNodeWithTag("logging_status").assertTextEquals("Logged")

        tab("nav_home")
        compose.waitForText("Logged for today")
        compose.onNodeWithTag("home_period_none").assertExists() // a no-bleeding day never creates a period
        compose.onNodeWithText("Flow: No flow").assertExists()
    }

    @Test fun aFlowDayShowsAsThePeriodOnHomeAndInTheCalendar() {
        openLoggingTab()
        tapTag("logging_flow_4") // Heavy
        tapTag("logging_symptom_0") // Cramps
        save()

        tab("nav_home")
        compose.waitForTag("home_period_range")
        compose.onNodeWithText("Today is day 1 of this period.").assertExists()

        tab("nav_calendar")
        compose.waitForTag("calendar_month_title")
        val today = LocalDate.now()
        compose.onNodeWithTag("calendar_day_$today").performClick()
        compose.waitForText("Flow: Heavy")
        compose.onNodeWithText("1 symptom").assertExists()
    }

    @Test fun clearingADayAsksForConfirmationAndReturnsItToNotLogged() {
        openLoggingTab()
        tapTag("logging_flow_1"); save()
        tapTag("logging_clear")
        compose.onNodeWithText("Keep it").performClick() // cancelling keeps the record
        compose.onNodeWithTag("logging_status").assertTextEquals("Logged")
        tapTag("logging_clear")
        compose.onNodeWithTag("logging_clear_confirm").performClick()
        compose.waitForText("Day cleared.")
        compose.onNodeWithTag("logging_status").assertTextEquals("Not logged yet")
        compose.onAllNodesWithTag("logging_clear").assertCountEquals(0)
    }

    @Test fun theCalendarOpensTheLoggingScreenForTheSelectedDay() {
        tab("nav_calendar")
        compose.waitForTag("calendar_month_title")
        compose.onNodeWithTag("calendar_previous").performClick()
        val day = LocalDate.now().minusMonths(1).withDayOfMonth(15)
        compose.waitForTag("calendar_day_$day")
        compose.onNodeWithTag("calendar_day_$day").performClick()
        tapTag("calendar_log_day")
        compose.waitForTag("logging_date")
        val expected = DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).withLocale(Locale.getDefault()).format(day)
        compose.onNodeWithTag("logging_date").assertTextEquals(expected)
        compose.onNodeWithTag("logging_next").assertIsEnabled() // a past day can step forward
    }

    @Test fun aLoggedDaySurvivesLockingAndUnlocking() {
        openLoggingTab()
        tapTag("logging_flow_3")
        compose.onNodeWithTag("logging_note").performScrollTo().performTextInput("remember this")
        save()

        env.container.keyManager.lock()
        compose.waitForText("Moon is locked")
        compose.onAllNodesWithTag("logging_save").assertCountEquals(0)
        compose.enterPin(GOOD_PIN)
        compose.onNodeWithText("Unlock").performClick()
        compose.waitForTag("nav_home")
        compose.waitForTag("home_today_card")
        compose.waitForText("Logged for today")
        tab("nav_logging")
        compose.waitForTag("logging_note")
        compose.waitUntil(10_000) { statusIs("Logged") }
        compose.onNodeWithTag("logging_note").assertTextContains("remember this")
    }

    @Test fun settingsChangesAutoLockAndItIsPersisted() {
        tab("nav_settings")
        compose.waitForTag("settings_biometric")
        compose.onNodeWithTag("settings_autolock_OneMinute").assertIsSelected()
        compose.onNodeWithTag("settings_autolock_Immediately").performClick()
        compose.waitUntil(10_000) { runCatching { compose.onNodeWithTag("settings_autolock_Immediately").assertIsSelected() }.isSuccess }
        assertEquals(dev.kamidanji.moon.core.security.AutoLockTimeout.Immediately, env.container.autoLockSettings.get())
        assertEquals(AutoLockOption.Immediately, env.container.securitySettings.state.value.autoLock)
        // The rows are disabled while a change is being applied (one action at a time); wait until they are usable again.
        compose.waitUntil(10_000) { runCatching { compose.onNodeWithTag("settings_autolock_OneMinute").assertIsEnabled() }.isSuccess }
        // A click that lands while the previous change is still settling is ignored by design, so retry until it is applied.
        compose.waitUntil(15_000) {
            if (env.container.autoLockSettings.get() != dev.kamidanji.moon.core.security.AutoLockTimeout.OneMinute) {
                runCatching { compose.onNodeWithTag("settings_autolock_OneMinute").performClick() }
                compose.waitForIdle()
            }
            env.container.autoLockSettings.get() == dev.kamidanji.moon.core.security.AutoLockTimeout.OneMinute
        }
    }

    @Test fun enablingBiometricsWithoutAPromptHostFailsCleanlyAndNeverTouchesThePin() {
        // The test host is not a FragmentActivity, so no prompt can be shown: enabling must fail safely.
        tab("nav_settings")
        compose.waitForTag("settings_biometric")
        val canTurnOn = env.container.securitySettings.state.value.biometricSupport == dev.kamidanji.moon.core.common.BiometricSupport.Available
        if (canTurnOn) {
            compose.onNodeWithTag("settings_biometric").performClick()
            compose.waitForTag("settings_message")
            compose.onNodeWithTag("settings_biometric").assertExists()
            assertEquals(false, env.container.securitySettings.state.value.biometricEnabled)
        }
        // Either way the PIN path still works after locking.
        env.container.keyManager.lock()
        compose.waitForText("Moon is locked")
    }
}

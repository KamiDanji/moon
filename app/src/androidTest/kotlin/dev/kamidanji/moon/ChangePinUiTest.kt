package dev.kamidanji.moon

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.Lifecycle
import dev.kamidanji.moon.core.security.SecurityState
import dev.kamidanji.moon.core.security.UnlockResult
import dev.kamidanji.moon.domain.cycle.CycleDay
import dev.kamidanji.moon.domain.cycle.FlowIntensity
import dev.kamidanji.moon.domain.cycle.LogDayResult
import java.time.LocalDate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** The Change PIN flow inside the real app shell, over a real encrypted database and an isolated key set. */
class ChangePinUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val env = TestContainer()
    private val today = LocalDate.now()
    private val newPin = "908172"

    @Before fun openSettings() {
        env.provision()
        runBlocking { assertEquals(LogDayResult.Saved, env.container.cycleUseCases.logDay(CycleDay(today, FlowIntensity.MEDIUM, note = "kept"))) }
        compose.setContent { MoonApp(env.container, darkTheme = false) }
        compose.waitForTag("home_today_card")
        compose.onNodeWithTag("nav_settings").performClick()
        compose.waitForTag("settings_change_pin")
    }

    @After fun cleanUp() = env.cleanUp()

    private fun tap(tag: String) = compose.onNodeWithTag(tag).performScrollTo().performClick()
    private fun present(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
    private fun textShown(text: String) = compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    private fun open() { tap("settings_change_pin"); compose.waitForTag("changepin_screen") }
    private fun submit() = compose.onNodeWithTag("changepin_submit").performClick()

    private fun enterCurrentAndNew(current: String, new: String) {
        compose.waitForText("Enter your current PIN")
        compose.enterPin(current); submit()
        compose.waitForText("Choose a new PIN")
        compose.enterPin(new); submit()
        compose.waitForText("Enter the new PIN again")
    }

    private fun fullChange(current: String, new: String, confirm: String = new) {
        open(); enterCurrentAndNew(current, new)
        compose.enterPin(confirm); submit()
    }

    private fun readDay(): CycleDay? = runBlocking { withTimeout(10_000) { env.container.cycleUseCases.observeDay(today).first() } }

    @Test fun changingThePinWorksEndToEndAndTheDataSurvives() {
        fullChange(TestContainer.GOOD_PIN, newPin)
        compose.waitForTag("settings_changepin_done")
        assertEquals("the app stays unlocked after a change", SecurityState.Unlocked, env.container.keyManager.state.value)
        assertTrue("the Settings list is shown again", present("settings_change_pin"))

        env.container.keyManager.lock()
        compose.waitForText("Moon is locked")
        runBlocking {
            val old = env.container.keyManager.unlockWithPin(TestContainer.GOOD_PIN.toCharArray())
            assertTrue("the old PIN must no longer work: $old", old is UnlockResult.Incorrect)
            assertEquals(UnlockResult.Success, env.container.keyManager.unlockWithPin(newPin.toCharArray()))
        }
        assertEquals("kept", readDay()?.note)
    }

    @Test fun theNewPinAlsoWorksOnTheRealLockScreenAfterARestart() {
        fullChange(TestContainer.GOOD_PIN, newPin)
        compose.waitForTag("settings_changepin_done")
        env.container.keyManager.lock()
        compose.waitForText("Moon is locked")
        compose.enterPin(newPin)
        compose.onNodeWithText("Unlock").performClick()
        compose.waitForTag("home_today_card")
        assertEquals("kept", readDay()?.note)
    }

    @Test fun aWrongCurrentPinChangesNothingAndShowsTheTriesLeft() {
        fullChange(TestContainer.WRONG_PIN, newPin)
        compose.waitForText("not your current PIN")
        compose.waitForText("Enter your current PIN")
        assertTrue(textShown("more tries"))
        compose.onNodeWithTag("changepin_cancel").performClick()
        compose.waitForTag("settings_change_pin")
        env.container.keyManager.lock()
        compose.waitForText("Moon is locked")
        runBlocking { assertEquals(UnlockResult.Success, env.container.keyManager.unlockWithPin(TestContainer.GOOD_PIN.toCharArray())) }
    }

    @Test fun aWeakNewPinIsExplainedAndTheCurrentPinDoesNotHaveToBeTypedAgain() {
        fullChange(TestContainer.GOOD_PIN, "111111")
        compose.waitForText("Use more than one different digit")
        compose.waitForText("Choose a new PIN")
        // Still on the "new PIN" step: a good PIN now completes the change with the original current PIN.
        compose.enterPin(newPin); submit()
        compose.waitForText("Enter the new PIN again")
        compose.enterPin(newPin); submit()
        compose.waitForTag("settings_changepin_done")
        env.container.keyManager.lock()
        runBlocking { assertEquals(UnlockResult.Success, env.container.keyManager.unlockWithPin(newPin.toCharArray())) }
    }

    @Test fun aStraightRunIsRefusedToo() {
        fullChange(TestContainer.GOOD_PIN, "234567")
        compose.waitForText("Avoid straight runs")
    }

    @Test fun theSamePinIsRefused() {
        fullChange(TestContainer.GOOD_PIN, TestContainer.GOOD_PIN)
        compose.waitForText("must be different from your current PIN")
        compose.waitForText("Choose a new PIN")
    }

    @Test fun aMismatchedConfirmationAsksForTheNewPinAgainAndChangesNothing() {
        fullChange(TestContainer.GOOD_PIN, newPin, confirm = "908173")
        compose.waitForText("did not match")
        compose.waitForText("Choose a new PIN")
        compose.onNodeWithTag("changepin_cancel").performClick()
        compose.waitForTag("settings_change_pin")
        env.container.keyManager.lock()
        runBlocking { assertEquals(UnlockResult.Success, env.container.keyManager.unlockWithPin(TestContainer.GOOD_PIN.toCharArray())) }
    }

    @Test fun continueNeedsSixDigitsAndTheKeypadStopsAtTwelve() {
        open()
        compose.waitForText("Enter your current PIN")
        compose.enterPin("48151")
        compose.onNodeWithTag("changepin_submit").assertIsNotEnabled()
        compose.enterPin("6")
        compose.onNodeWithTag("changepin_submit").assertIsEnabled()
        compose.enterPin("1234567")
        // 13 digits pressed in total; only 12 count.
        compose.onNodeWithContentDescription("12 digits entered").assertExists()
    }

    @Test fun backAndCancelReturnToSettingsWithoutChangingAnything() {
        open()
        compose.enterPin(TestContainer.GOOD_PIN); submit()
        compose.waitForText("Choose a new PIN")
        compose.onNodeWithTag("changepin_back").performClick()
        compose.waitForText("Enter your current PIN")
        compose.onNodeWithTag("changepin_cancel").performClick()
        compose.waitForTag("settings_change_pin")
        assertTrue(!present("changepin_screen"))
        assertTrue("no success note after a cancel", !present("settings_changepin_done"))
    }

    @Test fun leavingTheAppWhileTypingWipesTheEntryAndClosesTheScreen() {
        open()
        compose.enterPin("4815")
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.waitForTag("settings_change_pin")
        assertTrue("the change screen must be closed", !present("changepin_screen"))
        open()
        compose.onNodeWithTag("changepin_submit").assertIsNotEnabled() // nothing was kept
    }

    @Test fun switchingTabsClosesTheScreenAndForgetsTheEntry() {
        open()
        compose.enterPin("4815")
        compose.onNodeWithTag("nav_home").performClick()
        compose.waitForTag("home_today_card")
        compose.onNodeWithTag("nav_settings").performClick()
        compose.waitForTag("settings_change_pin")
        open()
        compose.onNodeWithTag("changepin_submit").assertIsNotEnabled()
    }

    @Test fun repeatedWrongCurrentPinsLeadToALockoutThatDisablesTheKeypad() {
        open()
        var lockedOut = false
        for (attempt in 1..12) {
            if (lockedOut) break
            compose.waitForText("Enter your current PIN")
            compose.enterPin(TestContainer.WRONG_PIN); submit()
            compose.waitForText("Choose a new PIN")
            compose.enterPin(newPin); submit()
            compose.waitForText("Enter the new PIN again")
            compose.enterPin(newPin); submit()
            compose.waitUntil(20_000) { textShown("not your current PIN") || textShown("Too many attempts") }
            lockedOut = textShown("Too many attempts")
        }
        assertTrue("a lockout must begin after repeated wrong PINs", lockedOut)
        compose.onNodeWithContentDescription("Digit 1").assertIsNotEnabled()
        compose.onNodeWithTag("changepin_submit").assertIsNotEnabled()
        assertNotNull(compose.onNodeWithTag("changepin_message").fetchSemanticsNode())
    }
}

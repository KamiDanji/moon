package dev.kamidanji.moon

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import dev.kamidanji.moon.TestContainer.Companion.GOOD_PIN
import dev.kamidanji.moon.TestContainer.Companion.WRONG_PIN
import dev.kamidanji.moon.core.security.SecurityState
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class LockGateTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val env = TestContainer()

    @After fun cleanUp() = env.cleanUp()

    private fun show() = compose.setContent { MoonApp(env.container, darkTheme = false) }

    private fun tap(text: String) = compose.onNodeWithText(text).performClick()

    /** After setup the app may offer biometric unlock (when the device has a biometric enrolled). Skip it if so. */
    private fun skipBiometricOfferIfShown() {
        compose.waitUntil(20_000) {
            compose.onAllNodesWithTag("nav_home").fetchSemanticsNodes().isNotEmpty() ||
                compose.onAllNodesWithText("Not now").fetchSemanticsNodes().isNotEmpty()
        }
        if (compose.onAllNodesWithText("Not now").fetchSemanticsNodes().isNotEmpty()) tap("Not now")
        compose.waitForTag("nav_home")
    }

    private fun assertAppHidden() {
        compose.onAllNodesWithTag("nav_home").assertCountEquals(0)
        compose.onAllNodesWithText("Nothing here yet").assertCountEquals(0)
    }

    // ---------------------------------------------------------------- first-time setup

    @Test fun firstRunAsksForAPinAndHidesTheApp() {
        show()
        compose.waitForText("Create a PIN")
        assertAppHidden()
    }

    @Test fun setupCreatesThePinThenShowsTheApp() {
        show()
        compose.waitForText("Create a PIN")
        compose.onNodeWithText("Continue").assertIsNotEnabled()
        compose.enterPin(GOOD_PIN)
        compose.onNodeWithText("Continue").assertIsEnabled()
        tap("Continue")
        compose.waitForText("Confirm your PIN")
        compose.enterPin(GOOD_PIN)
        tap("Confirm")
        skipBiometricOfferIfShown()
        assertEquals(SecurityState.Unlocked, env.container.keyManager.state.value)
    }

    @Test fun aWeakPinIsRejectedWithAnExplanation() {
        show()
        compose.waitForText("Create a PIN")
        compose.enterPin("123456")
        tap("Continue")
        compose.waitForText("Avoid straight runs")
        compose.onAllNodesWithText("Confirm your PIN").assertCountEquals(0)
        assertEquals(SecurityState.Uninitialized, env.container.keyManager.state.value)
    }

    @Test fun aPinThatIsTooShortCannotBeSubmitted() {
        show()
        compose.waitForText("Create a PIN")
        compose.enterPin("48151")
        compose.onNodeWithText("Continue").assertIsNotEnabled()
    }

    @Test fun mismatchedConfirmationStartsOverAndSetsNothing() {
        show()
        compose.waitForText("Create a PIN")
        compose.enterPin(GOOD_PIN)
        tap("Continue")
        compose.waitForText("Confirm your PIN")
        compose.enterPin("481517")
        tap("Confirm")
        compose.waitForText("did not match")
        compose.waitForText("Create a PIN")
        assertEquals(SecurityState.Uninitialized, env.container.keyManager.state.value)
    }

    // ---------------------------------------------------------------- locking and unlocking

    @Test fun lockingHidesTheAppAndTheCorrectPinBringsItBack() {
        env.provision()
        show()
        compose.waitForTag("nav_home")

        env.container.keyManager.lock()
        compose.waitForText("Moon is locked")
        assertAppHidden()

        compose.enterPin(GOOD_PIN)
        tap("Unlock")
        compose.waitForTag("nav_home")
        compose.waitForText("Nothing here yet")
    }

    @Test fun aWrongPinShowsAnErrorAndKeepsTheAppHidden() {
        env.provision()
        env.container.keyManager.lock()
        show()
        compose.waitForText("Moon is locked")
        compose.enterPin(WRONG_PIN)
        tap("Unlock")
        compose.waitForText("Incorrect PIN")
        assertAppHidden()
        assertEquals(SecurityState.Locked, env.container.keyManager.state.value)
    }

    @Test fun repeatedWrongPinsShowALockoutAndDisableEntry() {
        env.provision()
        env.container.keyManager.lock()
        show()
        compose.waitForText("Moon is locked")
        repeat(4) {
            compose.enterPin(WRONG_PIN)
            tap("Unlock")
            compose.waitForText("Incorrect PIN")
        }
        compose.enterPin(WRONG_PIN)
        tap("Unlock")
        compose.waitForText("Too many attempts")
        compose.onNodeWithText("Unlock").assertIsNotEnabled()
        assertAppHidden()
    }

    @Test fun coldStartOverExistingKeysAsksForThePin() {
        env.provision()
        env.restart() // a new "process": nothing unlocked in memory
        show()
        compose.waitForText("Moon is locked")
        assertAppHidden()
    }

    // ---------------------------------------------------------------- forgotten PIN and reset

    @Test fun forgottenPinWithoutBiometricsOffersOnlyEraseAndNeedsConfirmation() {
        env.provision()
        env.container.keyManager.lock()
        show()
        compose.waitForText("Moon is locked")
        tap("Forgot PIN?")
        compose.waitForText("Forgot your PIN?")
        compose.onAllNodesWithText("Unlock with biometrics").assertCountEquals(0) // not enabled, so no such route
        compose.onNodeWithText("Erase everything and start over").assertIsNotEnabled()
        compose.onNodeWithText("Cancel").performClick()
        compose.waitForText("Moon is locked")
        assertEquals(SecurityState.Locked, env.container.keyManager.state.value) // nothing was erased
    }

    @Test fun eraseAndResetStartsOverOnlyAfterTheWarningIsAcknowledged() {
        env.provision()
        env.container.keyManager.lock()
        show()
        compose.waitForText("Moon is locked")
        tap("Forgot PIN?")
        compose.waitForText("Forgot your PIN?")
        compose.onNodeWithText("Erase everything and start over").assertIsNotEnabled()
        tap("I understand that all my data will be permanently deleted")
        compose.onNodeWithText("Erase everything and start over").assertIsEnabled()
        tap("Erase everything and start over")
        compose.waitForText("Create a PIN")
        assertEquals(SecurityState.Uninitialized, env.container.keyManager.state.value)
        assertAppHidden()
    }

    @Test fun lostKeysShowTheRecoveryScreenAndNeverASilentNewKey() {
        env.provision()
        env.restart()
        env.deleteKeystoreEntry("pin.wrap") // keys vanish (for example a restore onto another phone)
        env.restart()
        show()
        compose.waitForText("Moon can’t open its data")
        assertTrue(env.container.keyManager.state.value is SecurityState.RecoveryRequired)
        assertAppHidden()
        compose.onAllNodesWithText("Create a PIN").assertCountEquals(0)
        compose.onNodeWithText("Erase everything and start over").assertIsNotEnabled()
        // Only an explicit erase moves forward.
        tap("I understand that all my data will be permanently deleted")
        tap("Erase everything and start over")
        compose.waitForText("Create a PIN")
        runBlocking { assertEquals(SecurityState.Uninitialized, env.container.keyManager.state.value) }
    }
}

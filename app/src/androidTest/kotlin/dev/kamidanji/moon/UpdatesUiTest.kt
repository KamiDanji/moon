package dev.kamidanji.moon

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import dev.kamidanji.moon.core.common.InstallRequest
import dev.kamidanji.moon.core.common.UpdateError
import dev.kamidanji.moon.core.common.UpdateState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** The Settings "App updates" card inside the real app shell, driven by a scripted update source. */
class UpdatesUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val fake = FakeAppUpdates()
    private val env = TestContainer(fake)

    @Before fun openSettings() {
        env.provision()
        compose.setContent { MoonApp(env.container, darkTheme = false) }
        compose.waitForTag("home_today_card")
        compose.onNodeWithTag("nav_settings").performClick()
        compose.waitForTag("updates_card")
    }

    @After fun cleanUp() = env.cleanUp()

    private fun tap(tag: String) = compose.onNodeWithTag(tag).performScrollTo().performClick()
    private fun gone(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty()

    @Test fun showsTheVersionAndNeverContactsAnyoneByItself() {
        compose.onNodeWithTag("updates_version").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Version 0.1.0").assertExists()
        compose.onNodeWithTag("updates_check").performScrollTo().assertIsDisplayed()
        compose.waitForIdle(); Thread.sleep(500)
        assertEquals("opening Settings must not start a check", 0, fake.checks)
    }

    @Test fun theUpToDateResultCanBeCheckedAgain() {
        tap("updates_check")
        compose.waitForText("You're up to date.")
        tap("updates_check")
        compose.waitUntil(10_000) { fake.checks == 2 }
    }

    @Test fun anAvailableUpdateShowsItsVersionSizeAndPlainTextNotes() {
        fake.checkResult = UpdateState.Available(fake.update)
        tap("updates_check")
        compose.waitForTag("updates_download")
        compose.onNodeWithTag("updates_status").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Version 0.2.0 is available", substring = true).assertExists()
        compose.onNodeWithTag("updates_notes").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Adds the update checker", substring = true).assertExists()
    }

    @Test fun downloadThenInstallWalksThroughEachStep() {
        fake.checkResult = UpdateState.Available(fake.update)
        tap("updates_check")
        tap("updates_download")
        compose.waitForTag("updates_install")
        compose.onNodeWithText("Version 0.2.0 is downloaded and verified.").assertExists()
        assertEquals(1, fake.downloads)
        assertEquals("install must wait for its own button", 0, fake.installs)
        tap("updates_install")
        compose.waitForText("Waiting for Android to confirm the install of version 0.2.0…")
        assertEquals(1, fake.installs)
        compose.waitUntil(5_000) { gone("updates_install") }
    }

    @Test fun missingInstallPermissionExplainsTheNextStep() {
        fake.checkResult = UpdateState.Ready(fake.update)
        fake.installRequest = InstallRequest.NeedsInstallPermission
        tap("updates_check")
        tap("updates_install")
        compose.waitForTag("updates_permission_message")
        compose.onNodeWithTag("updates_open_permission_settings").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("updates_install").assertExists() // still there: the user can try again afterwards
    }

    @Test fun aDownloadInProgressShowsProgressAndCancel() {
        fake.stateFlow.value = UpdateState.Downloading(fake.update, 7_150_000)
        compose.waitForTag("updates_progress")
        compose.onNodeWithText("Downloading… 50%").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("updates_cancel").performScrollTo().assertIsDisplayed()
    }

    @Test fun failuresAreExplainedInPlainLanguageAndCanBeRetried() {
        fake.checkResult = UpdateState.Failed(UpdateError.Network)
        tap("updates_check")
        compose.waitForTag("updates_error")
        compose.onNodeWithText("Couldn't reach GitHub. Check your connection and try again.").performScrollTo().assertIsDisplayed()
        fake.checkResult = UpdateState.UpToDate
        tap("updates_check")
        compose.waitForText("You're up to date.")
    }

    @Test fun aCorruptDownloadOffersToRetryAndSaysNothingWasInstalled() {
        fake.stateFlow.value = UpdateState.Failed(UpdateError.ChecksumMismatch, fake.update)
        compose.waitForTag("updates_error")
        compose.onNodeWithText("The download didn't pass its safety check and was deleted. Nothing was installed.").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("updates_download").performScrollTo().assertIsDisplayed()
    }

    @Test fun thePrivacyCardNoLongerClaimsThereIsNoInternetAccess() {
        compose.onNodeWithText("update check you start yourself", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("no internet access", substring = true, ignoreCase = true).assertDoesNotExist()
    }
}

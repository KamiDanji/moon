package dev.kamidanji.moon

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.performTextClearance
import dev.kamidanji.moon.core.common.BackupLocation
import kotlinx.coroutines.runBlocking
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.platform.app.InstrumentationRegistry
import dev.kamidanji.moon.domain.cycle.CycleDay
import dev.kamidanji.moon.domain.cycle.FlowIntensity
import dev.kamidanji.moon.domain.cycle.Mood
import dev.kamidanji.moon.domain.cycle.Symptom
import java.io.File
import java.time.LocalDate
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/**
 * Developer aid, not a regression test: renders the main screens in light and dark and saves PNGs so the design
 * can be looked at. Needs `-e screenshots true`; otherwise it is skipped. (MainActivity itself sets FLAG_SECURE,
 * so the real window cannot be screenshotted by design; this renders the same composables in a test host.)
 */
class ScreenshotTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val fakeUpdates = FakeAppUpdates()
    private val env = TestContainer(fakeUpdates)
    private val picker = FakeFilePicker()
    private val out = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "screenshots")

    @After fun cleanUp() = env.cleanUp()

    private fun shot(name: String) {
        out.mkdirs()
        File(out, "$name.png").outputStream().use { compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** A few months of plausible data, relative to today so the current and previous month both have markers. */
    private fun seedData() = kotlinx.coroutines.runBlocking {
        val u = env.container.cycleUseCases
        val today = LocalDate.now()
        fun flow(offset: Long, f: FlowIntensity, symptoms: Set<Symptom> = emptySet(), moods: Set<Mood> = emptySet(), note: String = "") =
            CycleDay(today.minusDays(offset), f, symptoms, moods, note)
        listOf(
            flow(9, FlowIntensity.LIGHT, setOf(Symptom.CRAMPS)), flow(8, FlowIntensity.HEAVY, setOf(Symptom.CRAMPS, Symptom.BACK_PAIN), setOf(Mood.LOW)),
            flow(7, FlowIntensity.MEDIUM, moods = setOf(Mood.CALM), note = "Rested."), flow(6, FlowIntensity.LIGHT), flow(5, FlowIntensity.SPOTTING),
            flow(1, FlowIntensity.NONE, setOf(Symptom.HEADACHE), setOf(Mood.CALM), "No bleeding, mild headache."),
            flow(38, FlowIntensity.LIGHT), flow(37, FlowIntensity.HEAVY, setOf(Symptom.FATIGUE)), flow(36, FlowIntensity.MEDIUM), flow(35, FlowIntensity.LIGHT),
            flow(30, FlowIntensity.NONE, moods = setOf(Mood.HAPPY)),
        ).forEach { check(u.logDay(it) == dev.kamidanji.moon.domain.cycle.LogDayResult.Saved) }
    }

    /** The typed note leaves the soft keyboard open, which distorts the capture; close it first. */
    private fun hideKeyboard() {
        compose.runOnUiThread {
            val window = compose.activity.window
            androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).hide(androidx.core.view.WindowInsetsCompat.Type.ime())
            window.decorView.clearFocus()
        }
        compose.waitForIdle()
    }

    @Test fun light() = capture(dark = false, mode = "light")

    @Test fun dark() = capture(dark = true, mode = "dark")

    private fun capture(dark: Boolean, mode: String) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("screenshots") == "true")
        val tag = InstrumentationRegistry.getArguments().getString("tag") ?: "phone"
        compose.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides object : ActivityResultRegistryOwner {
                override val activityResultRegistry: ActivityResultRegistry = picker
            }) { MoonApp(env.container, darkTheme = dark) }
        }

        compose.waitForText("Create a PIN")
        compose.enterPin("4815")
        compose.waitForIdle()
        shot("$tag-$mode-1-setup")

        env.provision() // the app notices and shows the unlocked shell
        compose.waitForTag("home_today_card")
        compose.waitForIdle(); Thread.sleep(600)
        var n = 2
        fun next(name: String) { compose.waitForIdle(); Thread.sleep(600); shot("$tag-$mode-${n++}-$name") }
        next("home-empty")

        seedData()
        compose.waitForTag("home_period_range")
        next("home")

        compose.onNodeWithTag("nav_calendar").performClick()
        compose.waitForTag("calendar_month_title")
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("calendar_loading").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithTag("calendar_day_${LocalDate.now()}").performClick()
        next("calendar")
        compose.onNodeWithTag("calendar_previous").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("calendar_loading").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithTag("calendar_day_${LocalDate.now().minusMonths(1).withDayOfMonth(10)}").performClick()
        next("calendar-previous-month")

        compose.onNodeWithTag("nav_logging").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("logging_status").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("logging_flow_3").performScrollTo().performClick()
        compose.onNodeWithTag("logging_symptom_0").performScrollTo().performClick()
        compose.onNodeWithTag("logging_symptom_5").performScrollTo().performClick()
        compose.onNodeWithTag("logging_mood_1").performScrollTo().performClick()
        compose.onNodeWithTag("logging_note").performScrollTo().performTextInput("Felt better after a walk.")
        hideKeyboard()
        compose.onNodeWithTag("logging_date").performScrollTo()
        next("logging-top")
        compose.onNodeWithTag("logging_save").performScrollTo()
        next("logging-bottom")
        compose.onNodeWithTag("logging_previous").performScrollTo().performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("logging_clear").fetchSemanticsNodes().isNotEmpty() }
        next("logging-existing-day")

        compose.onNodeWithTag("nav_insights").performClick()
        compose.waitForText("No insights yet")
        next("insights")

        compose.onNodeWithTag("nav_settings").performClick()
        compose.waitForTag("settings_biometric")
        next("settings")
        compose.onNodeWithTag("settings_change_pin").performScrollTo()
        next("settings-security")
        compose.onNodeWithTag("settings_change_pin").performClick()
        compose.waitForTag("changepin_screen")
        compose.enterPin("246")
        next("changepin-current")
        compose.enterPin("810")
        compose.onNodeWithTag("changepin_submit").performClick()
        compose.waitForIdle()
        compose.enterPin("1111")
        next("changepin-new")
        compose.onNodeWithTag("changepin_cancel").performClick()
        compose.waitForTag("settings_biometric")
        fun updatesShot(name: String, state: dev.kamidanji.moon.core.common.UpdateState) {
            fakeUpdates.stateFlow.value = state
            compose.waitForIdle()
            compose.onNodeWithTag("updates_card").performScrollTo()
            next(name)
        }
        updatesShot("settings-updates-available", dev.kamidanji.moon.core.common.UpdateState.Available(fakeUpdates.update))
        updatesShot("settings-updates-downloading", dev.kamidanji.moon.core.common.UpdateState.Downloading(fakeUpdates.update, 7_150_000))
        updatesShot("settings-updates-ready", dev.kamidanji.moon.core.common.UpdateState.Ready(fakeUpdates.update))
        updatesShot("settings-updates-failed", dev.kamidanji.moon.core.common.UpdateState.Failed(dev.kamidanji.moon.core.common.UpdateError.Network))

        // Backup pages (the system picker is replaced by a fake that answers with a file in the cache folder).
        val backupFile = File(env.context.cacheDir, "screenshot.moonbackup").also { it.delete() }
        runBlocking { env.container.dataBackup.export(BackupLocation(Uri.fromFile(backupFile).toString()), "correct horse battery".toCharArray()) }
        compose.onNodeWithTag("settings_backup_export").performScrollTo()
        next("settings-backup")
        compose.onNodeWithTag("settings_backup_export").performClick()
        compose.waitForTag("backup_password")
        compose.onNodeWithTag("backup_password").performTextInput("correct horse battery")
        compose.onNodeWithTag("backup_confirm").performTextInput("correct horse batter")
        hideKeyboard()
        next("backup-export-mismatch")
        compose.onNodeWithTag("backup_confirm").performTextInput("y")
        hideKeyboard()
        next("backup-export-ready")
        compose.onNodeWithTag("backup_choose_location").performScrollTo()
        next("backup-export-ready-bottom")
        compose.onNodeWithTag("backup_cancel").performScrollTo().performClick()
        compose.waitForTag("settings_backup_import")
        picker.answer = Uri.fromFile(backupFile)
        compose.onNodeWithTag("settings_backup_import").performScrollTo().performClick()
        compose.waitForTag("backup_open")
        compose.onNodeWithTag("backup_password").performTextInput("wrong password!")
        compose.onNodeWithTag("backup_open").performClick()
        compose.waitForTag("backup_message")
        hideKeyboard()
        next("backup-import-wrong-password")
        compose.onNodeWithTag("backup_password").performTextClearance()
        compose.onNodeWithTag("backup_password").performTextInput("correct horse battery")
        compose.onNodeWithTag("backup_open").performClick()
        compose.waitForTag("backup_replace")
        hideKeyboard()
        next("backup-import-confirm")
        compose.onNodeWithTag("backup_confirm_checkbox").performScrollTo().performClick()
        next("backup-import-confirm-checked")
        compose.onNodeWithTag("backup_cancel").performScrollTo().performClick()
        compose.waitForTag("settings_backup_import")
        backupFile.delete()

        env.container.keyManager.lock()
        compose.waitForText("Moon is locked")
        compose.enterPin("48")
        compose.waitForIdle()
        Thread.sleep(600)
        shot("$tag-$mode-$n-unlock"); n++
        compose.onNodeWithText("Forgot PIN?").performClick()
        compose.waitForText("Forgot your PIN?")
        compose.waitForIdle()
        shot("$tag-$mode-$n-forgot")
    }
}

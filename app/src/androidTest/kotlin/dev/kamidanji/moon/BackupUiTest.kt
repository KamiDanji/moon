package dev.kamidanji.moon

import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.Lifecycle
import dev.kamidanji.moon.core.common.ApplyBackupResult
import dev.kamidanji.moon.core.common.AutoLockOption
import dev.kamidanji.moon.core.common.BackupLocation
import dev.kamidanji.moon.core.common.ExportResult
import dev.kamidanji.moon.core.security.SecurityState
import dev.kamidanji.moon.core.security.UnlockResult
import dev.kamidanji.moon.domain.cycle.CycleDay
import dev.kamidanji.moon.domain.cycle.FlowIntensity
import dev.kamidanji.moon.domain.cycle.LogDayResult
import dev.kamidanji.moon.domain.cycle.Mood
import dev.kamidanji.moon.domain.cycle.Symptom
import java.io.File
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * Export and import through the real Settings screens over a real encrypted database and real key stretching.
 *
 * The system file picker is another app and cannot be driven from here, so it is replaced by an
 * [ActivityResultRegistry] that answers each request with a chosen file location (or "cancelled"). Everything else —
 * screens, view model, backup manager, ContentResolver file access, encryption, Room — is the real thing.
 */
class BackupUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val env = TestContainer()
    private val dir = File(env.context.cacheDir, "backup-ui-${System.nanoTime()}")
    private val password = "correct horse battery"

    private val days = listOf(
        CycleDay(LocalDate.of(2026, 3, 1), FlowIntensity.HEAVY, setOf(Symptom.CRAMPS), setOf(Mood.LOW), "private note"),
        CycleDay(LocalDate.of(2026, 3, 2), FlowIntensity.NONE),
        CycleDay(LocalDate.of(2026, 2, 3), FlowIntensity.SPOTTING, moods = setOf(Mood.CALM)),
    ).sortedBy { it.date }

    private val picker = FakeFilePicker()
    private fun file(name: String = "b.moonbackup") = File(dir, name)
    private fun uri(name: String = "b.moonbackup") = Uri.fromFile(file(name))
    private fun location(name: String = "b.moonbackup") = BackupLocation(uri(name).toString())

    @Before fun openSettings() {
        dir.mkdirs()
        env.provision()
        runBlocking { days.forEach { assertEquals(LogDayResult.Saved, env.container.cycleUseCases.logDay(it)) } }
        compose.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides object : ActivityResultRegistryOwner {
                override val activityResultRegistry: ActivityResultRegistry = picker
            }) { MoonApp(env.container, darkTheme = false) }
        }
        compose.waitForTag("home_today_card")
        compose.onNodeWithTag("nav_settings").performClick()
        compose.waitForTag("settings_backup_export")
    }

    @After fun cleanUp() { dir.deleteRecursively(); env.cleanUp() }

    private fun tap(tag: String) = compose.onNodeWithTag(tag).performScrollTo().performClick()
    private fun present(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
    private fun type(tag: String, text: String) = compose.onNodeWithTag(tag).performScrollTo().performTextInput(text)
    private val repo get() = env.container.cycleRepository

    private fun openExport() { tap("settings_backup_export"); compose.waitForTag("backup_password") }
    private fun fillExport(pw: String = password, confirm: String = pw) { type("backup_password", pw); type("backup_confirm", confirm) }
    private fun exportViaUi() {
        picker.answer = uri(); openExport(); fillExport(); tap("backup_choose_location"); compose.waitForTag("backup_done_message")
    }
    private fun openImport(name: String = "b.moonbackup") {
        picker.answer = uri(name); tap("settings_backup_import"); compose.waitForTag("backup_open")
    }
    private fun wipe() = runBlocking { repo.replaceAll(emptyList()) }

    // ------------------------------------------------------------------ settings card

    @Test fun settingsShowsTheBackupCardWithBothActions() {
        compose.onNodeWithTag("settings_backup_export").assertIsEnabled()
        compose.onNodeWithTag("settings_backup_import").assertIsEnabled()
    }

    // ------------------------------------------------------------------ export

    @Test fun exportButtonStaysDisabledUntilThePasswordIsStrongEnoughAndRepeatedCorrectly() {
        openExport()
        compose.onNodeWithTag("backup_choose_location").assertIsNotEnabled()
        type("backup_password", "short")
        compose.waitForText("Use at least 10 characters.")
        compose.onNodeWithTag("backup_choose_location").assertIsNotEnabled()
        type("backup_password", "er but long enough")
        compose.waitForText("Good.")
        compose.onNodeWithTag("backup_choose_location").assertIsNotEnabled() // not repeated yet
        type("backup_confirm", "something else entirely")
        compose.waitForText("The passwords do not match.")
        compose.onNodeWithTag("backup_choose_location").assertIsNotEnabled()
    }

    @Test fun aRepeatedCharacterPasswordIsRefused() {
        openExport()
        type("backup_password", "aaaaaaaaaaaa")
        compose.waitForText("Use more than one different character.")
        compose.onNodeWithTag("backup_choose_location").assertIsNotEnabled()
    }

    private fun obscured(tag: String): Boolean {
        val config = compose.onNodeWithTag(tag).fetchSemanticsNode().config
        val v = config.first { it.key.name == "IsPasswordObfuscated" }.value
        @Suppress("UNCHECKED_CAST")
        return ((v as? () -> Boolean)?.invoke() ?: v) as Boolean
    }

    @Test fun theBoxesHideWhatIsTypedUntilShowPasswordIsChecked() {
        openExport()
        type("backup_password", "visibleprobe99"); type("backup_confirm", "visibleprobe99")
        assertTrue("password hidden by default", obscured("backup_password"))
        assertTrue("repeat box hidden by default", obscured("backup_confirm"))
        tap("backup_show_password")
        assertFalse(obscured("backup_password"))
        assertFalse(obscured("backup_confirm"))
        tap("backup_show_password")
        assertTrue("hidden again", obscured("backup_password"))
    }

    @Test fun theImportPasswordBoxIsHiddenToo() = runBlocking<Unit> {
        env.container.dataBackup.export(location(), password.toCharArray())
        openImport(); type("backup_password", "visibleprobe99")
        assertTrue(obscured("backup_password"))
    }

    @Test fun exportingThroughTheScreensWritesAnEncryptedFileAndShowsTheReminder() {
        exportViaUi()
        compose.onNodeWithTag("backup_done_message").assertTextContains("3 logged days", substring = true)
        compose.onNodeWithTag("backup_done_reminder").assertTextContains("cannot recover", substring = true)
        assertEquals("the system picker was asked for the suggested name", 1, picker.requests.size)
        assertTrue((picker.requests[0] as String).endsWith(".moonbackup"))
        assertTrue(file().length() > 100)
        val text = String(file().readBytes(), Charsets.ISO_8859_1)
        for (needle in listOf("2026-03-01", "cramps", "heavy", "private note")) assertFalse("found '$needle'", text.contains(needle))
        tap("backup_done")
        compose.waitForTag("settings_backup_export")
        assertFalse(present("backup_screen"))
    }

    @Test fun theExportedFileOpensWithThePasswordAndRestoresTheDays() = runBlocking<Unit> {
        exportViaUi()
        wipe()
        assertEquals(0, repo.allDays().size)
        assertEquals(ApplyBackupResult.NothingPending, env.container.dataBackup.applyBackup())
        val read = env.container.dataBackup.readBackup(location(), password.toCharArray())
        assertTrue(read.toString(), read is dev.kamidanji.moon.core.common.ReadBackupResult.Ready)
        env.container.dataBackup.applyBackup()
        assertEquals(days, repo.allDays())
    }

    @Test fun cancellingThePickerKeepsThePasswordAndTheFormSoAnotherPlaceCanBeChosen() {
        picker.answer = null
        openExport(); fillExport()
        tap("backup_choose_location")
        compose.waitUntil(10_000) { picker.requests.size == 1 }
        compose.waitForTag("backup_choose_location")
        compose.onNodeWithTag("backup_choose_location").assertIsEnabled() // the typed password is still there
        assertFalse(file().exists())
        picker.answer = uri(); tap("backup_choose_location"); compose.waitForTag("backup_done_message")
        assertTrue(file().length() > 100)
    }

    @Test fun anUnwritableLocationShowsAnErrorAndLeavesNothingBehind() {
        picker.answer = Uri.fromFile(File(dir, "missing-folder/x.moonbackup"))
        openExport(); fillExport(); tap("backup_choose_location")
        compose.waitForTag("backup_message")
        compose.onNodeWithTag("backup_message").assertTextContains("could not be saved", substring = true)
        assertFalse(present("backup_done_message"))
    }

    @Test fun nothingToExportIsSaidPlainly() {
        wipe()
        picker.answer = uri(); openExport(); fillExport(); tap("backup_choose_location")
        compose.waitForTag("backup_message")
        compose.onNodeWithTag("backup_message").assertTextContains("nothing to back up", substring = true, ignoreCase = true)
        assertFalse(file().exists())
    }

    @Test fun cancelOnTheExportPageReturnsToSettingsAndForgetsThePassword() {
        openExport(); fillExport()
        tap("backup_cancel")
        compose.waitForTag("settings_backup_export")
        openExport()
        compose.onNodeWithTag("backup_choose_location").assertIsNotEnabled() // fields are empty again
    }

    // ------------------------------------------------------------------ import

    @Test fun importNeedsAPasswordBeforeItOpensAnything() = runBlocking<Unit> {
        assertEquals(ExportResult.Success(3), env.container.dataBackup.export(location(), password.toCharArray()))
        openImport()
        compose.onNodeWithTag("backup_open").assertIsNotEnabled()
        type("backup_password", "x")
        compose.onNodeWithTag("backup_open").assertIsEnabled()
    }

    @Test fun aWrongPasswordShowsAnErrorAndChangesNothing() = runBlocking<Unit> {
        env.container.dataBackup.export(location(), password.toCharArray())
        openImport(); type("backup_password", "not the password!"); tap("backup_open")
        compose.waitForTag("backup_message")
        compose.onNodeWithTag("backup_message").assertTextContains("does not open this file", substring = true)
        assertEquals(days, repo.allDays())
        assertFalse(present("backup_replace"))
    }

    @Test fun aFileThatIsNotABackupIsNamedAsSuch() {
        file().writeText("this is just a text file, not a moon backup at all, definitely not")
        openImport(); type("backup_password", password); tap("backup_open")
        compose.waitForTag("backup_message")
        compose.onNodeWithTag("backup_message").assertTextContains("not a Moon backup", substring = true)
    }

    @Test fun replaceStaysDisabledUntilTheWarningIsAcknowledgedThenRestoresEverything() = runBlocking<Unit> {
        env.container.dataBackup.export(location(), password.toCharArray())
        repo.upsert(CycleDay(LocalDate.of(2025, 1, 1), FlowIntensity.LIGHT, note = "added after the backup"))
        assertEquals(4, repo.allDays().size)

        openImport(); type("backup_password", password); tap("backup_open")
        compose.waitForTag("backup_preview")
        compose.onNodeWithTag("backup_preview").assertTextContains("3 logged days", substring = true)
        compose.onNodeWithTag("backup_preview_current").assertTextContains("4", substring = true)
        compose.onNodeWithTag("backup_replace_warning").assertTextContains("cannot be undone", substring = true)
        assertEquals("nothing is replaced before the confirmation", 4, repo.allDays().size)
        compose.onNodeWithTag("backup_replace").performScrollTo().assertIsNotEnabled()

        tap("backup_confirm_checkbox")
        compose.onNodeWithTag("backup_replace").performScrollTo().assertIsEnabled()
        tap("backup_replace")
        compose.waitForTag("backup_done_message")
        compose.onNodeWithTag("backup_done_message").assertTextContains("3 logged days", substring = true)
        assertEquals("replaced, not merged", days, repo.allDays())
        tap("backup_done")
        compose.waitForTag("settings_backup_import")
    }

    @Test fun backFromTheConfirmationDiscardsTheOpenedBackupSoItCannotBeAppliedLater() = runBlocking<Unit> {
        env.container.dataBackup.export(location(), password.toCharArray())
        wipe()
        openImport(); type("backup_password", password); tap("backup_open")
        compose.waitForTag("backup_replace")
        tap("backup_back")
        compose.waitForTag("backup_open")
        assertEquals(ApplyBackupResult.NothingPending, env.container.dataBackup.applyBackup())
        assertEquals(0, repo.allDays().size)
    }

    @Test fun cancelOnTheConfirmationLeavesTheCurrentDataUntouched() = runBlocking<Unit> {
        env.container.dataBackup.export(location(), password.toCharArray())
        repo.upsert(CycleDay(LocalDate.of(2025, 1, 1), FlowIntensity.LIGHT))
        openImport(); type("backup_password", password); tap("backup_open")
        compose.waitForTag("backup_replace")
        tap("backup_cancel")
        compose.waitForTag("settings_backup_import")
        assertEquals(4, repo.allDays().size)
        assertEquals(ApplyBackupResult.NothingPending, env.container.dataBackup.applyBackup())
    }

    @Test fun cancellingThePickerForAnImportChangesNothing() {
        picker.answer = null
        tap("settings_backup_import")
        compose.waitUntil(10_000) { picker.requests.size == 1 }
        assertTrue(present("settings_backup_import"))
        assertFalse(present("backup_open"))
    }

    // ------------------------------------------------------------------ leaving the app, locking and the picker allowance

    @Test fun leavingTheAppDropsTheOpenedBackupAndTheTypedPassword() = runBlocking<Unit> {
        env.container.dataBackup.export(location(), password.toCharArray())
        wipe()
        openImport(); type("backup_password", password); tap("backup_open")
        compose.waitForTag("backup_replace")
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.waitForTag("settings_backup_import")
        assertFalse(present("backup_replace"))
        assertEquals(ApplyBackupResult.NothingPending, env.container.dataBackup.applyBackup())
        assertEquals(0, repo.allDays().size)
    }

    @Test fun leavingTheAppWhileTypingAnExportPasswordWipesIt() {
        openExport(); fillExport()
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.waitForTag("settings_backup_export")
        openExport()
        compose.onNodeWithTag("backup_choose_location").assertIsNotEnabled()
    }

    @Test fun lockingTheAppEndsTheFlowAndNothingIsRestoredAfterUnlocking() = runBlocking<Unit> {
        env.container.dataBackup.export(location(), password.toCharArray())
        wipe()
        openImport(); type("backup_password", password); tap("backup_open")
        compose.waitForTag("backup_replace")
        env.container.keyManager.lock()
        compose.waitUntil(10_000) { env.container.keyManager.state.value != SecurityState.Unlocked }
        compose.waitUntil(10_000) { !present("backup_replace") }
        assertEquals(UnlockResult.Success, env.container.keyManager.unlockWithPin(TestContainer.GOOD_PIN.toCharArray()))
        compose.waitUntil(20_000) { present("home_today_card") || present("settings_backup_import") || present("backup_replace") || present("backup_open") }
        assertFalse("the confirmation must not come back after unlocking", present("backup_replace"))
        assertEquals("the opened backup was dropped on the way", ApplyBackupResult.NothingPending, env.container.dataBackup.applyBackup())
        assertEquals("nothing was restored", 0, repo.allDays().size)
    }

    @Test fun theSystemPickerDoesNotLockTheAppEvenWithImmediateAutoLockButTheAllowanceEnds() = runBlocking<Unit> {
        assertTrue(env.container.securitySettings.setAutoLock(AutoLockOption.Immediately))
        val backup = env.container.dataBackup
        backup.onSystemPickerOpened()
        env.container.onAppBackgrounded()
        assertEquals("the picker may keep the app open for a while", SecurityState.Unlocked, env.container.keyManager.state.value)
        env.container.onAppForegrounded()
        backup.onSystemPickerClosed()
        assertEquals(SecurityState.Unlocked, env.container.keyManager.state.value)

        env.container.onAppBackgrounded() // no picker now: the normal rule applies at once
        assertEquals(SecurityState.Locked::class, env.container.keyManager.state.value::class)
    }

    private fun stateWhilePickerIsOnTop(): () -> SecurityState {
        var seen: SecurityState? = null
        picker.whilePickerIsOnTop = {
            env.container.onAppBackgrounded() // the picker puts Moon in the background
            seen = env.container.keyManager.state.value
            env.container.onAppForegrounded()
        }
        return { checkNotNull(seen) { "the picker was never launched" } }
    }

    @Test fun exportAskingForAPlaceDoesNotLockTheAppWhileThePickerIsUpEvenWithImmediateAutoLock() = runBlocking<Unit> {
        assertTrue(env.container.securitySettings.setAutoLock(AutoLockOption.Immediately))
        val seen = stateWhilePickerIsOnTop()
        picker.answer = uri(); openExport(); fillExport(); tap("backup_choose_location"); compose.waitForTag("backup_done_message")
        assertEquals(SecurityState.Unlocked, seen())
    }

    @Test fun pickingAFileToImportDoesNotLockTheAppWhileThePickerIsUpEvenWithImmediateAutoLock() = runBlocking<Unit> {
        env.container.dataBackup.export(location(), password.toCharArray())
        assertTrue(env.container.securitySettings.setAutoLock(AutoLockOption.Immediately))
        val seen = stateWhilePickerIsOnTop()
        picker.answer = uri(); tap("settings_backup_import"); compose.waitForTag("backup_open")
        assertEquals(SecurityState.Unlocked, seen())
    }

    @Test fun afterAPickerIsCancelledTheAllowanceIsGoneAndImmediateAutoLockAppliesAgain() = runBlocking<Unit> {
        assertTrue(env.container.securitySettings.setAutoLock(AutoLockOption.Immediately))
        picker.answer = null
        tap("settings_backup_import")
        compose.waitUntil(10_000) { picker.requests.size == 1 }
        compose.waitUntil(10_000) { present("settings_backup_import") }
        env.container.onAppBackgrounded()
        assertTrue("locked at once, not after two minutes", env.container.keyManager.state.value != SecurityState.Unlocked)
    }

    @Test fun afterAnExportPickerReturnsTheAllowanceIsGoneAndImmediateAutoLockAppliesAgain() = runBlocking<Unit> {
        assertTrue(env.container.securitySettings.setAutoLock(AutoLockOption.Immediately))
        picker.answer = uri(); openExport(); fillExport(); tap("backup_choose_location"); compose.waitForTag("backup_done_message")
        env.container.onAppBackgrounded()
        assertTrue("locked at once, not after two minutes", env.container.keyManager.state.value != SecurityState.Unlocked)
    }
}

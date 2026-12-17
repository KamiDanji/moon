package dev.kamidanji.moon.feature.settings

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.insert
import dev.kamidanji.moon.core.common.ApplyBackupResult
import dev.kamidanji.moon.core.common.BackupLocation
import dev.kamidanji.moon.core.common.BackupPasswordProblem
import dev.kamidanji.moon.core.common.BackupPreview
import dev.kamidanji.moon.core.common.DataBackup
import dev.kamidanji.moon.core.common.ExportResult
import dev.kamidanji.moon.core.common.ReadBackupResult
import java.time.LocalDate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class BackupViewModelTest {
    private class FakeBackup : DataBackup {
        class Call(val where: BackupLocation, val array: CharArray, val text: String)

        val exports = mutableListOf<Call>()
        val reads = mutableListOf<Call>()
        var applies = 0
        var discards = 0
        var pickerOpened = 0
        var pickerClosed = 0
        var exportResult: ExportResult = ExportResult.Success(3)
        var readResult: ReadBackupResult = ReadBackupResult.Ready(PREVIEW)
        var applyResult: ApplyBackupResult = ApplyBackupResult.Replaced(3)
        var gate: CompletableDeferred<Unit>? = null
        var problem: BackupPasswordProblem? = null

        override fun suggestedFileName() = "moon-backup-2026-12-17.moonbackup"
        override fun passwordProblem(password: CharArray) = problem
        override suspend fun export(location: BackupLocation, password: CharArray): ExportResult {
            exports += Call(location, password, String(password)); gate?.await(); return exportResult
        }
        override suspend fun readBackup(location: BackupLocation, password: CharArray): ReadBackupResult {
            reads += Call(location, password, String(password)); gate?.await(); return readResult
        }
        override suspend fun applyBackup(): ApplyBackupResult { applies++; gate?.await(); return applyResult }
        override fun discardBackup() { discards++ }
        override fun onSystemPickerOpened() { pickerOpened++ }
        override fun onSystemPickerClosed() { pickerClosed++ }
    }

    private val dispatcher = StandardTestDispatcher()
    private val fake = FakeBackup()
    private val where = BackupLocation("content://picked/file")

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    private fun vm() = BackupViewModel(fake)
    private val BackupViewModel.s get() = uiState.value
    private fun TextFieldState.type(text: String) = edit { insert(length, text) }
    private fun BackupViewModel.typePassword(text: String) = fields.password.type(text)
    private fun BackupViewModel.exportNow(pw: String = "correct horse battery") {
        typePassword(pw); export(where, fields.password.toChars())
    }
    private fun BackupViewModel.openedImport(pw: String = "correct horse battery"): BackupViewModel {
        openImport(where); typePassword(pw); readBackup(fields.password.toChars()); return this
    }

    // ------------------------------------------------------------------ export

    @Test fun startsClosedAndOpeningExportShowsTheForm() {
        val vm = vm()
        assertEquals(BackupStage.Closed, vm.s.stage)
        vm.openExport()
        assertEquals(BackupStage.ExportForm, vm.s.stage)
    }

    @Test fun exportPassesTheTypedPasswordAndLocationAndEndsAtDone() {
        val vm = vm(); vm.openExport(); vm.exportNow()
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals(1, fake.exports.size)
        assertEquals("correct horse battery", fake.exports[0].text)
        assertEquals(where, fake.exports[0].where)
        assertEquals(BackupStage.Done, vm.s.stage)
        assertEquals(BackupKind.Export, vm.s.doneKind)
        assertEquals(3, vm.s.doneDayCount)
    }

    @Test fun thePasswordCopyHandedToTheBackupIsZeroedAfterwards() {
        val vm = vm(); vm.openExport(); vm.exportNow()
        dispatcher.scheduler.advanceUntilIdle()
        assertTrue("the char array must be wiped", fake.exports[0].array.all { it == '\u0000' })
    }

    @Test fun theTypedFieldsAreClearedAfterASuccessfulExport() {
        val vm = vm(); vm.openExport(); vm.fields.confirm.type("correct horse battery"); vm.exportNow()
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals(0, vm.fields.password.text.length)
        assertEquals(0, vm.fields.confirm.text.length)
    }

    @Test fun aFailedExportKeepsThePasswordSoAnotherPlaceCanBeTried() {
        fake.exportResult = ExportResult.WriteFailed
        val vm = vm(); vm.openExport(); vm.exportNow()
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals(BackupStage.ExportForm, vm.s.stage)
        assertEquals(BackupMessage.WriteFailed, vm.s.message)
        assertEquals("correct horse battery", vm.fields.password.text.toString())
        assertFalse(vm.s.busy)
        assertTrue("the copy handed over is still wiped", fake.exports[0].array.all { it == '\u0000' })
    }

    @Test fun everyExportFailureHasItsOwnMessage() {
        val cases = mapOf(
            ExportResult.NothingToExport to BackupMessage.NothingToExport,
            ExportResult.Unavailable to BackupMessage.Unavailable,
            ExportResult.InvalidPassword(BackupPasswordProblem.TooShort) to BackupMessage.WeakPassword(BackupPasswordProblem.TooShort),
            ExportResult.InvalidPassword(BackupPasswordProblem.Repetitive) to BackupMessage.WeakPassword(BackupPasswordProblem.Repetitive),
        )
        cases.forEach { (result, message) ->
            fake.exportResult = result
            val vm = vm(); vm.openExport(); vm.exportNow()
            dispatcher.scheduler.advanceUntilIdle()
            assertEquals(message, vm.s.message)
            assertEquals(BackupStage.ExportForm, vm.s.stage)
        }
    }

    @Test fun exportOutsideTheExportFormDoesNothingAndStillWipesThePassword() {
        val vm = vm()
        val chars = "correct horse battery".toCharArray()
        vm.export(where, chars)
        dispatcher.scheduler.advanceUntilIdle()
        assertTrue(fake.exports.isEmpty())
        assertTrue(chars.all { it == '\u0000' })
    }

    @Test fun aSecondExportWhileOneIsRunningIsIgnored() {
        fake.gate = CompletableDeferred()
        val vm = vm(); vm.openExport(); vm.exportNow()
        dispatcher.scheduler.runCurrent()
        assertTrue(vm.s.busy)
        val again = "another password".toCharArray()
        vm.export(where, again)
        dispatcher.scheduler.runCurrent()
        assertEquals(1, fake.exports.size)
        assertTrue("an ignored password is still wiped", again.all { it == '\u0000' })
        fake.gate!!.complete(Unit); dispatcher.scheduler.advanceUntilIdle()
    }

    // ------------------------------------------------------------------ import

    @Test fun pickingAFileOpensThePasswordPageAndDiscardsAnyOldBackup() {
        val vm = vm(); vm.openImport(where)
        assertEquals(BackupStage.ImportPassword, vm.s.stage)
        assertTrue(fake.discards >= 1)
    }

    @Test fun readingWithTheRightPasswordShowsThePreviewAndClearsTheField() {
        val vm = vm().openedImport()
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals(BackupStage.ImportConfirm, vm.s.stage)
        assertEquals(PREVIEW, vm.s.preview)
        assertEquals("correct horse battery", fake.reads[0].text)
        assertEquals(where, fake.reads[0].where)
        assertEquals(0, vm.fields.password.text.length)
        assertTrue(fake.reads[0].array.all { it == '\u0000' })
        assertEquals("nothing is replaced yet", 0, fake.applies)
    }

    @Test fun everyReadFailureStaysOnThePasswordPageWithItsOwnMessage() {
        val cases = mapOf(
            ReadBackupResult.WrongPasswordOrDamaged to BackupMessage.WrongPasswordOrDamaged,
            ReadBackupResult.NotABackup to BackupMessage.NotABackup,
            ReadBackupResult.UnsupportedVersion to BackupMessage.UnsupportedVersion,
            ReadBackupResult.TooLarge to BackupMessage.TooLarge,
            ReadBackupResult.InvalidContent to BackupMessage.InvalidContent,
            ReadBackupResult.ReadFailed to BackupMessage.ReadFailed,
            ReadBackupResult.Unavailable to BackupMessage.Unavailable,
        )
        cases.forEach { (result, message) ->
            fake.readResult = result
            val vm = vm().openedImport()
            dispatcher.scheduler.advanceUntilIdle()
            assertEquals(message, vm.s.message)
            assertEquals(BackupStage.ImportPassword, vm.s.stage)
            assertNull(vm.s.preview)
            assertFalse(vm.s.busy)
        }
    }

    @Test fun aWrongPasswordLeavesTheFieldSoItCanBeCorrected() {
        fake.readResult = ReadBackupResult.WrongPasswordOrDamaged
        val vm = vm().openedImport()
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals("correct horse battery", vm.fields.password.text.toString())
        assertTrue(fake.reads[0].array.all { it == '\u0000' })
    }

    @Test fun readingWithoutAPickedFileDoesNothing() {
        val vm = vm()
        val chars = "correct horse battery".toCharArray()
        vm.readBackup(chars)
        dispatcher.scheduler.advanceUntilIdle()
        assertTrue(fake.reads.isEmpty())
        assertTrue(chars.all { it == '\u0000' })
    }

    @Test fun confirmingReplacesAndEndsAtDoneWithTheCount() {
        val vm = vm().openedImport(); dispatcher.scheduler.advanceUntilIdle()
        vm.confirmReplace(); dispatcher.scheduler.advanceUntilIdle()
        assertEquals(1, fake.applies)
        assertEquals(BackupStage.Done, vm.s.stage)
        assertEquals(BackupKind.Import, vm.s.doneKind)
        assertEquals(3, vm.s.doneDayCount)
    }

    @Test fun confirmingBeforeABackupIsOpenDoesNothing() {
        val vm = vm(); vm.openImport(where)
        vm.confirmReplace(); dispatcher.scheduler.advanceUntilIdle()
        assertEquals(0, fake.applies)
    }

    @Test fun aFailedSaveStaysOnTheConfirmationSoItCanBeRetried() {
        fake.applyResult = ApplyBackupResult.SaveFailed
        val vm = vm().openedImport(); dispatcher.scheduler.advanceUntilIdle()
        vm.confirmReplace(); dispatcher.scheduler.advanceUntilIdle()
        assertEquals(BackupStage.ImportConfirm, vm.s.stage)
        assertEquals(BackupMessage.SaveFailed, vm.s.message)
        assertEquals(PREVIEW, vm.s.preview)
        fake.applyResult = ApplyBackupResult.Replaced(3)
        vm.confirmReplace(); dispatcher.scheduler.advanceUntilIdle()
        assertEquals(BackupStage.Done, vm.s.stage)
    }

    @Test fun lockedWhileApplyingReportsUnavailableAndKeepsTheConfirmation() {
        fake.applyResult = ApplyBackupResult.Unavailable
        val vm = vm().openedImport(); dispatcher.scheduler.advanceUntilIdle()
        vm.confirmReplace(); dispatcher.scheduler.advanceUntilIdle()
        assertEquals(BackupMessage.Unavailable, vm.s.message)
        assertEquals(BackupStage.ImportConfirm, vm.s.stage)
    }

    @Test fun ifThePendingBackupWasLostItGoesBackToThePasswordPage() {
        fake.applyResult = ApplyBackupResult.NothingPending
        val vm = vm().openedImport(); dispatcher.scheduler.advanceUntilIdle()
        vm.confirmReplace(); dispatcher.scheduler.advanceUntilIdle()
        assertEquals(BackupStage.ImportPassword, vm.s.stage)
        assertEquals(BackupMessage.NothingPending, vm.s.message)
        assertNull(vm.s.preview)
    }

    @Test fun aSecondConfirmWhileApplyingIsIgnored() {
        val vm = vm().openedImport(); dispatcher.scheduler.advanceUntilIdle()
        fake.gate = CompletableDeferred()
        vm.confirmReplace(); dispatcher.scheduler.runCurrent()
        vm.confirmReplace(); dispatcher.scheduler.runCurrent()
        assertEquals(1, fake.applies)
        fake.gate!!.complete(Unit); dispatcher.scheduler.advanceUntilIdle()
    }

    // ------------------------------------------------------------------ leaving, wiping and the system picker

    @Test fun backFromTheConfirmationDiscardsTheOpenedBackupAndReturnsToThePassword() {
        val vm = vm().openedImport(); dispatcher.scheduler.advanceUntilIdle()
        val before = fake.discards
        vm.onBack()
        assertEquals(BackupStage.ImportPassword, vm.s.stage)
        assertNull(vm.s.preview)
        assertEquals(before + 1, fake.discards)
    }

    @Test fun backFromAnyOtherPageClosesTheFlow() {
        val vm = vm(); vm.openExport(); vm.typePassword("something long enough")
        vm.onBack()
        assertEquals(BackupStage.Closed, vm.s.stage)
        assertEquals(0, vm.fields.password.text.length)
    }

    @Test fun cancelDiscardsTheOpenedBackupAndWipesEverything() {
        val vm = vm().openedImport(); dispatcher.scheduler.advanceUntilIdle()
        val before = fake.discards
        vm.cancel()
        assertEquals(BackupStage.Closed, vm.s.stage)
        assertEquals(before + 1, fake.discards)
        assertNull(vm.s.preview)
        vm.confirmReplace(); dispatcher.scheduler.advanceUntilIdle()
        assertEquals("a cancelled import can no longer be applied from the UI", 0, fake.applies)
    }

    @Test fun goingToTheBackgroundWipesTypedPasswordsAndTheOpenedBackup() {
        val vm = vm().openedImport(); dispatcher.scheduler.advanceUntilIdle()
        val before = fake.discards
        vm.onStopped()
        assertEquals(BackupStage.Closed, vm.s.stage)
        assertEquals(before + 1, fake.discards)
    }

    @Test fun goingToTheBackgroundWhileTheSystemPickerIsOpenKeepsTheExportPassword() {
        val vm = vm(); vm.openExport(); vm.typePassword("correct horse battery")
        vm.pickerOpened()
        vm.onStopped()
        assertEquals(BackupStage.ExportForm, vm.s.stage)
        assertEquals("correct horse battery", vm.fields.password.text.toString())
        assertEquals(1, fake.pickerOpened)
    }

    @Test fun afterThePickerReturnsALaterBackgroundingWipes() {
        val vm = vm(); vm.openExport(); vm.typePassword("correct horse battery")
        vm.pickerOpened(); vm.onStopped()
        vm.pickerClosed()
        assertEquals(1, fake.pickerClosed)
        vm.onStopped()
        assertEquals(BackupStage.Closed, vm.s.stage)
        assertEquals(0, vm.fields.password.text.length)
    }

    @Test fun backWhileBusyIsIgnored() {
        val vm = vm().openedImport(); dispatcher.scheduler.advanceUntilIdle()
        fake.gate = CompletableDeferred()
        vm.confirmReplace(); dispatcher.scheduler.runCurrent()
        assertTrue(vm.s.busy)
        vm.onBack()
        assertEquals("a running restore is not interrupted by Back", BackupStage.ImportConfirm, vm.s.stage)
        fake.gate!!.complete(Unit); dispatcher.scheduler.advanceUntilIdle()
        assertEquals(BackupStage.Done, vm.s.stage)
    }

    @Test fun cancellingWhileBusyFinishesTheCallThenWipesAndNeverLeavesAnApplyOpen() {
        fake.gate = CompletableDeferred()
        val vm = vm(); vm.openExport(); vm.exportNow()
        dispatcher.scheduler.runCurrent()
        vm.cancel()
        assertEquals("the field is wiped at once", 0, vm.fields.password.text.length)
        assertTrue("still running", vm.s.busy)
        fake.gate!!.complete(Unit); dispatcher.scheduler.advanceUntilIdle()
        assertEquals(BackupStage.Closed, vm.s.stage)
        assertFalse(vm.s.busy)
        assertTrue(fake.exports[0].array.all { it == '\u0000' })
    }

    @Test fun cancellingWhileReadingDiscardsTheBackupThatArrives() {
        fake.gate = CompletableDeferred()
        val vm = vm(); vm.openImport(where); vm.typePassword("correct horse battery"); vm.readBackup(vm.fields.password.toChars())
        dispatcher.scheduler.runCurrent()
        val before = fake.discards
        vm.cancel()
        fake.gate!!.complete(Unit); dispatcher.scheduler.advanceUntilIdle()
        assertEquals(BackupStage.Closed, vm.s.stage)
        assertTrue("the read that finished after cancel must be thrown away", fake.discards > before)
    }

    @Test fun clearingTheViewModelDiscardsTheBackupWipesFieldsAndClosesThePickerAllowance() {
        val vm = vm().openedImport(); dispatcher.scheduler.advanceUntilIdle()
        vm.pickerOpened()
        val closedBefore = fake.pickerClosed; val discardsBefore = fake.discards
        val m = BackupViewModel::class.java.getDeclaredMethod("onCleared").apply { isAccessible = true }
        m.invoke(vm)
        assertEquals(discardsBefore + 1, fake.discards)
        assertEquals(closedBefore + 1, fake.pickerClosed)
        assertFalse(vm.pickerOpen)
    }

    @Test fun uiStateNeverCarriesThePasswordText() {
        val vm = vm(); vm.openExport(); vm.typePassword("hunter2 hunter2 hunter2")
        assertFalse(vm.s.toString().contains("hunter2"))
    }

    @Test fun passwordPolicyAndFileNameComeFromTheBackup() {
        fake.problem = BackupPasswordProblem.TooShort
        val vm = vm()
        assertEquals(BackupPasswordProblem.TooShort, vm.passwordProblem("short".toCharArray()))
        assertEquals("moon-backup-2026-12-17.moonbackup", vm.suggestedFileName())
    }

    @Test fun passwordArrayContentsMatchWhatWasTyped() {
        val vm = vm(); vm.typePassword("pässwörd lång")
        assertArrayEquals("pässwörd lång".toCharArray(), vm.fields.password.toChars())
    }

    private companion object {
        val PREVIEW = BackupPreview(3, LocalDate.of(2026, 1, 1), LocalDate.of(2026, 3, 1), 7)
    }
}

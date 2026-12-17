package dev.kamidanji.moon.feature.logging

import dev.kamidanji.moon.domain.cycle.CycleDay
import dev.kamidanji.moon.domain.cycle.CycleRepository
import dev.kamidanji.moon.domain.cycle.CycleUseCases
import dev.kamidanji.moon.domain.cycle.FlowIntensity
import dev.kamidanji.moon.domain.cycle.InMemoryCycleRepository
import dev.kamidanji.moon.domain.cycle.Mood
import dev.kamidanji.moon.domain.cycle.Symptom
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LoggingViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val clock = Clock.fixed(Instant.parse("2026-03-15T12:00:00Z"), ZoneOffset.UTC)
    private fun d(s: String) = LocalDate.parse(s)
    private val repo = InMemoryCycleRepository()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    private fun vm(initial: LocalDate? = null, repository: CycleRepository = repo) = LoggingViewModel(CycleUseCases(repository, clock), initial)

    @Test fun opensOnTodayWithAnEmptyFormThatCannotBeSavedYet() = runTest(dispatcher) {
        val vm = vm(); assertTrue(vm.uiState.value.loading); advanceUntilIdle()
        val s = vm.uiState.value
        assertEquals(d("2026-03-15"), s.date); assertFalse(s.loading); assertFalse(s.existing)
        assertNull("nothing is chosen until the user chooses", s.flow)
        assertFalse(s.canSave); assertFalse(s.canClear); assertFalse(s.canGoNext)
    }

    @Test fun anInitialDateIsUsedButNeverInTheFuture() = runTest(dispatcher) {
        assertEquals(d("2026-03-05"), vm(d("2026-03-05")).uiState.value.date)
        assertEquals(d("2026-03-15"), vm(d("2026-04-01")).uiState.value.date)
    }

    @Test fun choosingAFlowEnablesSavingAndSavingLogsTheDay() = runTest(dispatcher) {
        val vm = vm(); advanceUntilIdle()
        vm.setFlow(FlowIntensity.HEAVY); vm.toggleSymptom(Symptom.CRAMPS); vm.toggleMood(Mood.LOW); vm.setNote("rough")
        assertTrue(vm.uiState.value.canSave)
        vm.save(); advanceUntilIdle()
        assertEquals(CycleDay(d("2026-03-15"), FlowIntensity.HEAVY, setOf(Symptom.CRAMPS), setOf(Mood.LOW), "rough"), repo.observeDay(d("2026-03-15")).first())
        val s = vm.uiState.value
        assertEquals(LoggingMessage.Saved, s.message); assertTrue(s.existing); assertFalse(s.dirty); assertFalse("nothing new to save", s.canSave)
    }

    @Test fun aNoFlowDayWithTagsAndANoteIsSavedAsAnExplicitNoneRecord() = runTest(dispatcher) {
        val vm = vm(); advanceUntilIdle()
        vm.setFlow(FlowIntensity.NONE); vm.toggleSymptom(Symptom.HEADACHE); vm.setNote("no bleeding"); vm.save(); advanceUntilIdle()
        val saved = repo.observeDay(d("2026-03-15")).first()
        assertEquals(FlowIntensity.NONE, saved?.flow); assertEquals(setOf(Symptom.HEADACHE), saved?.symptoms); assertEquals("no bleeding", saved?.note)
    }

    @Test fun aBareNoFlowChoiceIsAlsoALoggedDay() = runTest(dispatcher) {
        val vm = vm(); advanceUntilIdle()
        vm.setFlow(FlowIntensity.NONE); vm.save(); advanceUntilIdle()
        assertEquals(FlowIntensity.NONE, repo.observeDay(d("2026-03-15")).first()?.flow)
    }

    @Test fun tagsToggleOnAndOff() = runTest(dispatcher) {
        val vm = vm(); advanceUntilIdle()
        vm.toggleSymptom(Symptom.ACNE); vm.toggleSymptom(Symptom.FATIGUE); vm.toggleSymptom(Symptom.ACNE)
        assertEquals(setOf(Symptom.FATIGUE), vm.uiState.value.symptoms)
        vm.toggleMood(Mood.CALM); vm.toggleMood(Mood.CALM)
        assertTrue(vm.uiState.value.moods.isEmpty())
    }

    @Test fun anExistingDayIsLoadedIntoTheForm() = runTest(dispatcher) {
        repo.upsert(CycleDay(d("2026-03-10"), FlowIntensity.LIGHT, setOf(Symptom.BLOATING), setOf(Mood.CALM), "hi"))
        val vm = vm(d("2026-03-10")); advanceUntilIdle()
        val s = vm.uiState.value
        assertEquals(FlowIntensity.LIGHT, s.flow); assertEquals(setOf(Symptom.BLOATING), s.symptoms); assertEquals(setOf(Mood.CALM), s.moods); assertEquals("hi", s.note)
        assertTrue(s.existing); assertTrue(s.canClear); assertFalse("unchanged, nothing to save", s.canSave)
        vm.setNote("hi!"); assertTrue(vm.uiState.value.canSave)
    }

    @Test fun clearingReturnsTheDayToNotLoggedAndResetsTheForm() = runTest(dispatcher) {
        repo.upsert(CycleDay(d("2026-03-10"), FlowIntensity.LIGHT, note = "x"))
        val vm = vm(d("2026-03-10")); advanceUntilIdle()
        vm.clear(); advanceUntilIdle()
        assertNull(repo.observeDay(d("2026-03-10")).first())
        val s = vm.uiState.value
        assertEquals(LoggingMessage.Cleared, s.message); assertFalse(s.existing); assertNull(s.flow); assertEquals("", s.note); assertFalse(s.canClear)
    }

    @Test fun anOverlongNoteBlocksSavingAndSavesNothing() = runTest(dispatcher) {
        val vm = vm(); advanceUntilIdle()
        vm.setFlow(FlowIntensity.NONE); vm.setNote("x".repeat(CycleDay.MAX_NOTE_LENGTH + 1))
        assertTrue(vm.uiState.value.noteTooLong); assertFalse(vm.uiState.value.canSave)
        vm.save(); advanceUntilIdle()
        assertTrue(repo.upserts.isEmpty())
        vm.setNote("x".repeat(CycleDay.MAX_NOTE_LENGTH)); assertTrue(vm.uiState.value.canSave)
    }

    @Test fun stepsBetweenDaysButNeverPastToday() = runTest(dispatcher) {
        val vm = vm(); advanceUntilIdle()
        vm.nextDay(); advanceUntilIdle()
        assertEquals(d("2026-03-15"), vm.uiState.value.date)
        vm.previousDay(); advanceUntilIdle()
        assertEquals(d("2026-03-14"), vm.uiState.value.date); assertTrue(vm.uiState.value.canGoNext)
        vm.nextDay(); advanceUntilIdle()
        assertEquals(d("2026-03-15"), vm.uiState.value.date)
    }

    @Test fun changingTheDayLoadsThatDaysRecordAndDropsUnsavedEdits() = runTest(dispatcher) {
        repo.upsert(CycleDay(d("2026-03-14"), FlowIntensity.SPOTTING))
        val vm = vm(); advanceUntilIdle()
        vm.setFlow(FlowIntensity.HEAVY); vm.setNote("unsaved")
        vm.previousDay(); advanceUntilIdle()
        val s = vm.uiState.value
        assertEquals(FlowIntensity.SPOTTING, s.flow); assertEquals("", s.note); assertFalse(s.dirty)
        assertEquals("only the seeded record was ever written; the edit was not", 1, repo.upserts.size)
    }

    @Test fun showDateLoadsADateAskedForByTheCalendar() = runTest(dispatcher) {
        repo.upsert(CycleDay(d("2026-03-02"), FlowIntensity.MEDIUM))
        val vm = vm(); advanceUntilIdle()
        vm.showDate(d("2026-03-02")); advanceUntilIdle()
        assertEquals(FlowIntensity.MEDIUM, vm.uiState.value.flow)
    }

    @Test fun aFailedLoadBlocksSavingSoNothingIsOverwrittenBlindly() = runTest(dispatcher) {
        val broken = object : CycleRepository by repo {
            override fun observeDay(date: LocalDate) = flow<CycleDay?> { throw IllegalStateException("database closed") }
        }
        val vm = vm(repository = broken); advanceUntilIdle()
        val s = vm.uiState.value
        assertTrue(s.loadFailed); assertFalse(s.loading)
        vm.setFlow(FlowIntensity.HEAVY) // ignored
        assertNull(vm.uiState.value.flow); assertFalse(vm.uiState.value.canSave)
    }

    @Test fun aFailedSaveIsReportedAndTheFormKeepsItsContent() = runTest(dispatcher) {
        val failing = object : CycleRepository by repo {
            override suspend fun upsert(day: CycleDay) = throw IllegalStateException("locked")
        }
        val vm = vm(repository = failing); advanceUntilIdle()
        vm.setFlow(FlowIntensity.LIGHT); vm.setNote("keep me"); vm.save(); advanceUntilIdle()
        val s = vm.uiState.value
        assertEquals(LoggingMessage.SaveFailed, s.message); assertEquals("keep me", s.note); assertFalse(s.busy); assertTrue(s.canSave)
    }

    @Test fun editingClearsTheLastMessage() = runTest(dispatcher) {
        val vm = vm(); advanceUntilIdle()
        vm.setFlow(FlowIntensity.NONE); vm.save(); advanceUntilIdle()
        assertEquals(LoggingMessage.Saved, vm.uiState.value.message)
        vm.setNote("more"); assertNull(vm.uiState.value.message)
    }
}

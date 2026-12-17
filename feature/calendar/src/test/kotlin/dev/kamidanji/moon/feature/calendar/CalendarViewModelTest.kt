package dev.kamidanji.moon.feature.calendar

import dev.kamidanji.moon.domain.cycle.CycleDay
import dev.kamidanji.moon.domain.cycle.CycleUseCases
import dev.kamidanji.moon.domain.cycle.FlowIntensity
import dev.kamidanji.moon.domain.cycle.InMemoryCycleRepository
import dev.kamidanji.moon.domain.cycle.Period
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneOffset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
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
class CalendarViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val clock = Clock.fixed(Instant.parse("2026-03-15T12:00:00Z"), ZoneOffset.UTC)
    private fun d(s: String) = LocalDate.parse(s)
    private fun flow(date: String, f: FlowIntensity = FlowIntensity.MEDIUM) = CycleDay(d(date), f)

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.vm(vararg days: CycleDay): CalendarViewModel =
        CalendarViewModel(CycleUseCases(InMemoryCycleRepository(days.toList()), clock)).also { it.uiState.onEach { }.launchIn(backgroundScope) }

    @Test fun startsOnTheCurrentMonthWithNothingSelected() = runTest(dispatcher) {
        val vm = vm(); advanceUntilIdle()
        val s = vm.uiState.value
        assertEquals(YearMonth.of(2026, 3), s.month); assertEquals(d("2026-03-15"), s.today)
        assertNull(s.selected); assertFalse(s.loading)
    }

    @Test fun showsTheLoggedDaysOfTheMonthAndMarksFlowDays() = runTest(dispatcher) {
        val vm = vm(flow("2026-03-02"), flow("2026-03-03"), CycleDay(d("2026-03-10"), FlowIntensity.NONE), flow("2026-02-20"))
        advanceUntilIdle()
        val data = vm.uiState.value.data!!
        assertEquals(setOf(d("2026-03-02"), d("2026-03-03"), d("2026-03-10")), data.days.keys)
        assertTrue(data.isFlowDay(d("2026-03-03")))
        assertFalse("a logged no-flow day is not a flow day", data.isFlowDay(d("2026-03-10")))
        assertFalse(data.isFlowDay(d("2026-03-04")))
    }

    @Test fun navigatingMonthsLoadsEachMonthAndAPeriodKeepsItsTrueBoundsAcrossTheBoundary() = runTest(dispatcher) {
        val vm = vm(flow("2026-02-27"), flow("2026-02-28"), flow("2026-03-01"), flow("2026-03-02"))
        advanceUntilIdle()
        assertEquals(listOf(Period(d("2026-02-27"), d("2026-03-02"))), vm.uiState.value.data!!.periods)
        vm.previousMonth(); advanceUntilIdle()
        assertEquals(YearMonth.of(2026, 2), vm.uiState.value.month)
        assertEquals(listOf(Period(d("2026-02-27"), d("2026-03-02"))), vm.uiState.value.data!!.periods)
        assertEquals(setOf(d("2026-02-27"), d("2026-02-28")), vm.uiState.value.data!!.days.keys)
        vm.nextMonth(); vm.nextMonth(); advanceUntilIdle()
        assertEquals(YearMonth.of(2026, 4), vm.uiState.value.month)
        assertTrue(vm.uiState.value.data!!.days.isEmpty())
    }

    @Test fun yearBoundaryNavigationWorks() = runTest(dispatcher) {
        val vm = vm(); advanceUntilIdle()
        repeat(3) { vm.previousMonth() }; advanceUntilIdle()
        assertEquals(YearMonth.of(2025, 12), vm.uiState.value.month)
    }

    @Test fun selectingADateShowsItsRecordOrNullIfNeverLogged() = runTest(dispatcher) {
        val vm = vm(CycleDay(d("2026-03-10"), FlowIntensity.NONE, note = "checked")); advanceUntilIdle()
        vm.selectDate(d("2026-03-10")); advanceUntilIdle()
        assertEquals("checked", vm.uiState.value.selectedDay?.note)
        vm.selectDate(d("2026-03-11")); advanceUntilIdle()
        assertNull(vm.uiState.value.selectedDay)
        assertEquals(d("2026-03-11"), vm.uiState.value.selected)
    }

    @Test fun aSelectionInAnotherMonthIsDroppedWhenTheMonthChanges() = runTest(dispatcher) {
        val vm = vm(); advanceUntilIdle()
        vm.selectDate(d("2026-03-10")); vm.nextMonth(); advanceUntilIdle()
        assertNull(vm.uiState.value.selected)
    }

    @Test fun goToTodayReturnsToTheCurrentMonthAndSelectsToday() = runTest(dispatcher) {
        val vm = vm(); advanceUntilIdle()
        repeat(5) { vm.nextMonth() }; advanceUntilIdle()
        vm.goToToday(); advanceUntilIdle()
        assertEquals(YearMonth.of(2026, 3), vm.uiState.value.month)
        assertEquals(d("2026-03-15"), vm.uiState.value.selected)
    }

    @Test fun neverShowsAnotherMonthsDataUnderTheNewMonth() = runTest(dispatcher) {
        // April's data is held back until released, so the window where only March's data exists can be observed.
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val base = InMemoryCycleRepository(listOf(flow("2026-03-02")))
        val gated = object : dev.kamidanji.moon.domain.cycle.CycleRepository by base {
            override fun observeDays(range: ClosedRange<LocalDate>) = kotlinx.coroutines.flow.flow {
                if (range.start.monthValue == 4) gate.await()
                emitAll(base.observeDays(range))
            }
        }
        val vm = CalendarViewModel(CycleUseCases(gated, clock)).also { it.uiState.onEach { }.launchIn(backgroundScope) }
        advanceUntilIdle()
        assertEquals(YearMonth.of(2026, 3), vm.uiState.value.data?.month)
        vm.nextMonth(); advanceUntilIdle()
        val during = vm.uiState.value
        assertEquals(YearMonth.of(2026, 4), during.month)
        assertNull("March's data must not be shown as April's while April loads", during.data)
        assertTrue(during.loading)
        gate.complete(Unit); advanceUntilIdle()
        assertEquals(YearMonth.of(2026, 4), vm.uiState.value.data!!.month)
    }
}

package dev.kamidanji.moon.feature.home

import dev.kamidanji.moon.domain.cycle.CycleDay
import dev.kamidanji.moon.domain.cycle.CycleUseCases
import dev.kamidanji.moon.domain.cycle.FlowIntensity
import dev.kamidanji.moon.domain.cycle.InMemoryCycleRepository
import dev.kamidanji.moon.domain.cycle.Period
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HomeViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private fun d(s: String) = LocalDate.parse(s)
    private val clock = Clock.fixed(Instant.parse("2026-03-15T12:00:00Z"), ZoneOffset.UTC)

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    private fun TestScopeHelper.ready(): HomeUiState.Ready = vm.uiState.value as HomeUiState.Ready

    private class TestScopeHelper(val vm: HomeViewModel)

    private fun setup(vararg days: CycleDay): TestScopeHelper {
        val repo = InMemoryCycleRepository(days.toList())
        return TestScopeHelper(HomeViewModel(CycleUseCases(repo, clock)))
    }

    private fun kotlinx.coroutines.test.TestScope.collect(vm: HomeViewModel) = vm.uiState.onEach { }.launchIn(backgroundScope)
    private fun flow(date: String, f: FlowIntensity = FlowIntensity.MEDIUM) = CycleDay(d(date), f)

    @Test fun startsLoadingThenShowsTheEmptyHistory() = runTest(dispatcher) {
        val h = setup(); collect(h.vm)
        assertEquals(HomeUiState.Loading, h.vm.uiState.value)
        advanceUntilIdle()
        val s = h.ready()
        assertEquals(d("2026-03-15"), s.today)
        assertNull(s.todayLog); assertNull(s.lastPeriod); assertNull(s.periodDayToday); assertNull(s.daysSincePeriodStarted)
    }

    @Test fun todayNotLoggedIsNullButALoggedNoBleedingDayIsNot() = runTest(dispatcher) {
        val notLogged = setup(flow("2026-03-14")); collect(notLogged.vm); advanceUntilIdle()
        assertNull(notLogged.ready().todayLog)
        val none = setup(flow("2026-03-15", FlowIntensity.NONE)); collect(none.vm); advanceUntilIdle()
        assertEquals(FlowIntensity.NONE, none.ready().todayLog?.flow)
        assertNull("a no-bleeding day is not a period", none.ready().lastPeriod)
    }

    @Test fun mostRecentPeriodComesFromTheWholeHistoryEvenMonthsAgo() = runTest(dispatcher) {
        val h = setup(flow("2025-10-02"), flow("2025-10-03"), flow("2025-12-01"), flow("2025-12-02"), flow("2025-12-03"))
        collect(h.vm); advanceUntilIdle()
        val s = h.ready()
        assertEquals(Period(d("2025-12-01"), d("2025-12-03")), s.lastPeriod)
        assertEquals(104, s.daysSincePeriodStarted) // Dec 1 -> Mar 15
        assertNull(s.periodDayToday)
    }

    @Test fun duringAPeriodTheDayNumberIsShownAndNotDaysSince() = runTest(dispatcher) {
        val h = setup(flow("2026-03-13"), flow("2026-03-14"), flow("2026-03-15"))
        collect(h.vm); advanceUntilIdle()
        val s = h.ready()
        assertEquals(3, s.periodDayToday)
        assertNull(s.daysSincePeriodStarted)
    }

    @Test fun aPeriodCrossingIntoTheCurrentMonthIsOnePeriod() = runTest(dispatcher) {
        val h = setup(flow("2026-02-27"), flow("2026-02-28"), flow("2026-03-01"))
        collect(h.vm); advanceUntilIdle()
        assertEquals(Period(d("2026-02-27"), d("2026-03-01")), h.ready().lastPeriod)
    }

    @Test fun updatesWhenADayIsLogged() = runTest(dispatcher) {
        val repo = InMemoryCycleRepository()
        val vm = HomeViewModel(CycleUseCases(repo, clock)); collect(vm); advanceUntilIdle()
        assertNull((vm.uiState.value as HomeUiState.Ready).todayLog)
        repo.upsert(flow("2026-03-15", FlowIntensity.LIGHT)); advanceUntilIdle()
        assertNotNull((vm.uiState.value as HomeUiState.Ready).todayLog)
        assertTrue((vm.uiState.value as HomeUiState.Ready).periodDayToday == 1)
    }

    @Test fun refreshTodayMovesToTheNewDayAfterMidnight() = runTest(dispatcher) {
        var now = Instant.parse("2026-03-15T23:30:00Z")
        val moving = object : Clock() {
            override fun getZone() = ZoneOffset.UTC
            override fun withZone(zone: java.time.ZoneId?) = this
            override fun instant(): Instant = now
        }
        val repo = InMemoryCycleRepository(listOf(flow("2026-03-15")))
        val vm = HomeViewModel(CycleUseCases(repo, moving)); collect(vm); advanceUntilIdle()
        assertNotNull((vm.uiState.value as HomeUiState.Ready).todayLog)
        now = Instant.parse("2026-03-16T00:30:00Z")
        vm.refreshToday(); advanceUntilIdle()
        val s = vm.uiState.value as HomeUiState.Ready
        assertEquals(d("2026-03-16"), s.today)
        assertNull("the new day starts unlogged", s.todayLog)
    }

    @Test fun anEstimateAppearsOnlyAfterTwoCompleteCycles() = runTest(dispatcher) {
        val few = setup(flow("2026-01-01"), flow("2026-01-29")); collect(few.vm); advanceUntilIdle()
        assertNull(few.ready().estimate)
        val enough = setup(flow("2026-01-01"), flow("2026-01-29"), flow("2026-02-26")); collect(enough.vm); advanceUntilIdle()
        val estimate = enough.ready().estimate
        assertNotNull(estimate)
        assertEquals(d("2026-03-26"), estimate!!.nextStart)
        assertEquals(28, estimate.averageCycleDays)
    }
}

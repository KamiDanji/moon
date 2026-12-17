package dev.kamidanji.moon.feature.insights

import dev.kamidanji.moon.domain.cycle.CycleDay
import dev.kamidanji.moon.domain.cycle.CycleRepository
import dev.kamidanji.moon.domain.cycle.CycleUseCases
import dev.kamidanji.moon.domain.cycle.FlowIntensity
import dev.kamidanji.moon.domain.cycle.InMemoryCycleRepository
import dev.kamidanji.moon.domain.cycle.Symptom
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class InsightsViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private fun d(s: String) = LocalDate.parse(s)
    private val clock = Clock.fixed(Instant.parse("2026-03-15T12:00:00Z"), ZoneOffset.UTC)

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.collect(vm: InsightsViewModel) = vm.uiState.onEach { }.launchIn(backgroundScope)

    @Test fun startsLoadingThenIsEmptyWhenNothingWasLogged() = runTest(dispatcher) {
        val vm = InsightsViewModel(CycleUseCases(InMemoryCycleRepository(), clock)); collect(vm)
        assertEquals(InsightsUiState.Loading, vm.uiState.value)
        advanceUntilIdle()
        assertEquals(InsightsUiState.Empty, vm.uiState.value)
    }

    @Test fun showsASummaryOnceSomethingIsLogged() = runTest(dispatcher) {
        val repo = InMemoryCycleRepository(listOf(CycleDay(d("2026-03-14"), FlowIntensity.NONE, symptoms = setOf(Symptom.CRAMPS))))
        val vm = InsightsViewModel(CycleUseCases(repo, clock)); collect(vm); advanceUntilIdle()
        val ready = vm.uiState.value as InsightsUiState.Ready
        assertEquals(1, ready.summary.topSymptoms.single().days)
        assertEquals(1, ready.summary.coverage.loggedDays)
    }

    @Test fun updatesWhenADayIsLogged() = runTest(dispatcher) {
        val repo = InMemoryCycleRepository()
        val vm = InsightsViewModel(CycleUseCases(repo, clock)); collect(vm); advanceUntilIdle()
        assertEquals(InsightsUiState.Empty, vm.uiState.value)
        repo.upsert(CycleDay(d("2026-03-15"), FlowIntensity.LIGHT)); advanceUntilIdle()
        assertTrue(vm.uiState.value is InsightsUiState.Ready)
    }

    @Test fun aFailingSourceShowsFailedInsteadOfCrashing() = runTest(dispatcher) {
        val broken = object : CycleRepository by InMemoryCycleRepository() {
            override fun observeDays(range: ClosedRange<LocalDate>): Flow<List<CycleDay>> = flow { throw IllegalStateException("closed") }
        }
        val vm = InsightsViewModel(CycleUseCases(broken, clock)); collect(vm); advanceUntilIdle()
        assertEquals(InsightsUiState.Failed, vm.uiState.value)
    }

    @Test fun refreshingAfterMidnightMovesTheWindows() = runTest(dispatcher) {
        val now = AtomicReference(Instant.parse("2026-03-15T12:00:00Z"))
        val moving = object : Clock() {
            override fun getZone(): ZoneId = ZoneOffset.UTC
            override fun withZone(zone: ZoneId?): Clock = this
            override fun instant(): Instant = now.get()
        }
        val repo = InMemoryCycleRepository(listOf(CycleDay(d("2026-03-15"), FlowIntensity.NONE)))
        val vm = InsightsViewModel(CycleUseCases(repo, moving)); collect(vm); advanceUntilIdle()
        assertEquals(1, (vm.uiState.value as InsightsUiState.Ready).summary.coverage.loggedDays)
        now.set(Instant.parse("2026-05-20T12:00:00Z")) // 66 days later: outside the 30-day coverage window
        vm.refreshToday(); advanceUntilIdle()
        assertEquals(InsightsUiState.Empty, vm.uiState.value)
    }
}

package dev.kamidanji.moon

import dev.kamidanji.moon.domain.cycle.CycleDay
import dev.kamidanji.moon.domain.cycle.FlowIntensity
import dev.kamidanji.moon.domain.cycle.InMemoryCycleRepository
import java.time.LocalDate
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LiveCycleRepositoryTest {
    private fun d(s: String) = LocalDate.parse(s)
    private val day = CycleDay(d("2026-03-05"), FlowIntensity.LIGHT)

    /** Stand-in for the database: just a handle that owns an in-memory repository. */
    private class Handle(val repo: InMemoryCycleRepository = InMemoryCycleRepository())

    @Test fun emitsNothingWhileTheDatabaseIsClosedSoTheUiNeverSeesAFalseEmptyState() = runTest {
        val db = MutableStateFlow<Handle?>(null)
        val live = LiveCycleRepository(db) { it.repo }
        val seen = mutableListOf<CycleDay?>()
        live.observeDay(day.date).onEach { seen += it }.launchIn(backgroundScope)
        runCurrent()
        assertTrue("nothing may be emitted while locked", seen.isEmpty())
    }

    @Test fun startsWhenTheDatabaseOpensAndStopsWhenItCloses() = runTest {
        val first = Handle().apply { repo.upsert(day) }
        val db = MutableStateFlow<Handle?>(null)
        val live = LiveCycleRepository(db) { it.repo }
        val seen = mutableListOf<CycleDay?>()
        live.observeDay(day.date).onEach { seen += it }.launchIn(backgroundScope)

        db.value = first; runCurrent()
        assertEquals(listOf<CycleDay?>(day), seen)

        db.value = null; runCurrent()
        first.repo.upsert(day.copy(flow = FlowIntensity.HEAVY)); runCurrent()
        assertEquals("a closed database must not be observed any more", listOf<CycleDay?>(day), seen)

        db.value = Handle().apply { repo.upsert(day.copy(note = "new session")) }; runCurrent()
        assertEquals("new session", seen.last()?.note)
    }

    @Test fun aWriteWaitsForTheDatabaseAndThenLandsInIt() = runTest {
        val handle = Handle()
        val db = MutableStateFlow<Handle?>(null)
        val live = LiveCycleRepository(db) { it.repo }
        val write = backgroundScope.launch { live.upsert(day) }
        runCurrent()
        assertTrue(handle.repo.upserts.isEmpty())
        db.value = handle; runCurrent()
        assertTrue(write.isCompleted)
        assertEquals(listOf(day), handle.repo.upserts)
    }

    @Test fun aWriteFailsInsteadOfBeingDroppedWhenTheDatabaseNeverOpens() = runTest {
        val live = LiveCycleRepository(MutableStateFlow<Handle?>(null), writeWaitMs = 1_000) { it.repo }
        var failure: Throwable? = null
        val job = backgroundScope.launch { try { live.delete(day.date) } catch (e: Throwable) { failure = e } }
        advanceTimeBy(1_001); runCurrent()
        assertTrue(job.isCompleted)
        assertTrue("expected a timeout, got $failure", failure is TimeoutCancellationException)
    }

    @Test fun periodsAreDerivedFromTheOpenDatabase() = runTest {
        val handle = Handle().apply { listOf("2026-03-01", "2026-03-02").forEach { repo.upsert(CycleDay(d(it), FlowIntensity.MEDIUM)) } }
        val live = LiveCycleRepository(MutableStateFlow<Handle?>(handle)) { it.repo }
        val seen = mutableListOf<Any?>()
        live.observeMostRecentPeriod().onEach { seen += it }.launchIn(backgroundScope)
        runCurrent()
        assertEquals(d("2026-03-01"), (seen.single() as dev.kamidanji.moon.domain.cycle.Period).start)
    }
}

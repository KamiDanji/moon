package dev.kamidanji.moon.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.kamidanji.moon.core.common.DatabaseKeyProvider
import dev.kamidanji.moon.core.database.MoonDatabaseFactory
import dev.kamidanji.moon.domain.cycle.CycleDay
import dev.kamidanji.moon.domain.cycle.FlowIntensity
import dev.kamidanji.moon.domain.cycle.Mood
import dev.kamidanji.moon.domain.cycle.Period
import dev.kamidanji.moon.domain.cycle.Symptom
import java.security.SecureRandom
import java.time.LocalDate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/** The repository against the real encrypted Room database (the SQL queries, not a fake). */
class RoomCycleRepositoryInstrumentedTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val name = "repo-test-${System.nanoTime()}.db"
    private val key = ByteArray(32).also { SecureRandom().nextBytes(it) }
    private val provider = DatabaseKeyProvider { key.copyOf() }
    private fun d(s: String) = LocalDate.parse(s)

    @Before fun setUp() { context.deleteDatabase(name) }
    @After fun tearDown() { context.deleteDatabase(name) }

    @Test
    fun daysAndDerivedPeriodsWorkAndSurviveAnEncryptedReopen() = runBlocking<Unit> {
        val note = "private \u00e9 note"
        MoonDatabaseFactory.create(context, provider, name).let { db ->
            val repo = RoomCycleRepository(db.cycleDayDao())
            listOf("2026-01-30", "2026-01-31", "2026-02-01", "2026-02-02").forEach { repo.upsert(CycleDay(d(it), FlowIntensity.HEAVY, setOf(Symptom.CRAMPS))) }
            repo.upsert(CycleDay(d("2026-02-03"), FlowIntensity.NONE, setOf(Symptom.HEADACHE), setOf(Mood.CALM), note))
            db.close()
        }
        val db = MoonDatabaseFactory.create(context, provider, name)
        try {
            val repo = RoomCycleRepository(db.cycleDayDao())
            val expected = Period(d("2026-01-30"), d("2026-02-02"))
            assertEquals(expected, repo.observeMostRecentPeriod().first())
            assertEquals(listOf(expected), repo.observePeriods(d("2026-02-01")..d("2026-02-28")).first())
            val none = repo.observeDay(d("2026-02-03")).first()
            assertEquals(CycleDay(d("2026-02-03"), FlowIntensity.NONE, setOf(Symptom.HEADACHE), setOf(Mood.CALM), note), none)
            assertNull(repo.observeDay(d("2026-02-04")).first())
            assertEquals(4, repo.observeDays(d("2026-01-30")..d("2026-02-02")).first().size)
        } finally {
            db.close()
        }
    }
    // ---------------------------------------------------------------- export / import support, on the real database

    private fun day(date: LocalDate, note: String = "") = CycleDay(date, FlowIntensity.MEDIUM, setOf(Symptom.CRAMPS), setOf(Mood.CALM), note)

    @Test
    fun replaceAllSwapsTheHistoryAndItSurvivesAnEncryptedReopen() = runBlocking<Unit> {
        val old = listOf(day(d("2026-01-01"), "old-1"), day(d("2026-01-02"), "old-2"))
        val new = listOf(day(d("2026-05-05"), "new"), CycleDay(d("2026-05-06"), FlowIntensity.NONE))
        MoonDatabaseFactory.create(context, provider, name).let { db ->
            val repo = RoomCycleRepository(db.cycleDayDao())
            old.forEach { repo.upsert(it) }
            repo.replaceAll(new)
            db.close()
        }
        val db = MoonDatabaseFactory.create(context, provider, name)
        try {
            val repo = RoomCycleRepository(db.cycleDayDao())
            assertEquals(new, repo.allDays())
            assertNull(repo.observeDay(d("2026-01-01")).first())
        } finally { db.close() }
    }

    @Test
    fun aFailureInTheMiddleOfReplacingRollsEverythingBackIncludingTheDelete() = runBlocking<Unit> {
        val old = listOf(day(d("2026-01-01"), "keep-1"), day(d("2026-01-02"), "keep-2"), day(d("2026-01-03"), "keep-3"))
        val db = MoonDatabaseFactory.create(context, provider, name)
        try {
            val repo = RoomCycleRepository(db.cycleDayDao())
            old.forEach { repo.upsert(it) }
            // A row with this note makes SQLite abort the insert, after the old rows were already deleted in the same transaction.
            db.openHelper.writableDatabase.execSQL(
                "CREATE TRIGGER boom BEFORE INSERT ON cycle_day WHEN NEW.note = 'BOOM' BEGIN SELECT RAISE(ABORT, 'boom'); END",
            )
            val replacement = listOf(day(d("2026-06-01"), "a"), day(d("2026-06-02"), "b"), day(d("2026-06-03"), "BOOM"), day(d("2026-06-04"), "c"))
            try {
                repo.replaceAll(replacement)
                org.junit.Assert.fail("the replacement must fail")
            } catch (_: Exception) { }
            assertEquals("the old history must be exactly as it was", old, repo.allDays())
        } finally { db.close() }
    }

    @Test
    fun aFiftyThousandDayHistoryCanBeReplacedAndReadBackInReasonableTime() = runBlocking<Unit> {
        val start = d("1950-01-01")
        val big = (0 until 50_000).map { CycleDay(start.plusDays(it.toLong()), if (it % 5 == 0) FlowIntensity.LIGHT else FlowIntensity.NONE, note = "n$it") }
        val db = MoonDatabaseFactory.create(context, provider, name)
        try {
            val repo = RoomCycleRepository(db.cycleDayDao())
            repo.upsert(day(d("2026-01-01")))
            val t0 = System.nanoTime()
            repo.replaceAll(big)
            val replaceMs = (System.nanoTime() - t0) / 1_000_000
            val back = repo.allDays()
            android.util.Log.i("MOON_TIMING", "replaceAll(50000) took ${replaceMs} ms")
            assertEquals(big, back)
            org.junit.Assert.assertTrue("took ${replaceMs} ms", replaceMs < 60_000)
        } finally { db.close() }
    }
}

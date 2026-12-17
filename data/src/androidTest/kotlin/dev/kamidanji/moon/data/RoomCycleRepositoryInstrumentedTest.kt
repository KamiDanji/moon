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
}

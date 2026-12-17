package dev.kamidanji.moon.data

import dev.kamidanji.moon.core.database.CycleDayEntity
import dev.kamidanji.moon.domain.cycle.CycleDay
import dev.kamidanji.moon.domain.cycle.FlowIntensity
import dev.kamidanji.moon.domain.cycle.Mood
import dev.kamidanji.moon.domain.cycle.Symptom
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CycleDayMappingTest {
    private val date = LocalDate.parse("2026-03-05")

    @Test fun storesStableIdsAndIsoDateNeverDisplayText() {
        val e = CycleDay(date, FlowIntensity.HEAVY, setOf(Symptom.CRAMPS, Symptom.BACK_PAIN), setOf(Mood.LOW), "n").toEntity()
        assertEquals(CycleDayEntity("2026-03-05", "heavy", "back_pain,cramps", "low", "n"), e)
    }

    @Test fun everyValueRoundTrips() {
        FlowIntensity.entries.forEach { f ->
            val day = CycleDay(date, f, Symptom.entries.toSet(), Mood.entries.toSet(), "  note with, commas\nand é ✓ ")
            assertEquals(day, day.toEntity().toDomainOrNull())
        }
    }

    @Test fun aNoneDayWithNothingElseRoundTripsAndStaysLogged() {
        val day = CycleDay(date, FlowIntensity.NONE)
        val entity = day.toEntity()
        assertEquals("", entity.symptoms)
        assertEquals("", entity.moods)
        assertEquals(day, entity.toDomainOrNull())
    }

    @Test fun storedTagOrderIsDeterministic() {
        val a = CycleDay(date, FlowIntensity.NONE, setOf(Symptom.ACNE, Symptom.CRAMPS)).toEntity()
        val b = CycleDay(date, FlowIntensity.NONE, setOf(Symptom.CRAMPS, Symptom.ACNE)).toEntity()
        assertEquals(a, b)
    }

    @Test fun rowsFromANewerVersionAreSkippedNotGuessed() {
        assertNull(CycleDayEntity("2026-03-05", "torrential", "", "", "").toDomainOrNull())
        assertNull(CycleDayEntity("not-a-date", "light", "", "", "").toDomainOrNull())
    }

    @Test fun unknownTagIdsAreIgnoredWhenReading() {
        val day = CycleDayEntity("2026-03-05", "light", "cramps,from_the_future", "happy,", "").toDomainOrNull()
        assertEquals(setOf(Symptom.CRAMPS), day?.symptoms)
        assertEquals(setOf(Mood.HAPPY), day?.moods)
    }
}

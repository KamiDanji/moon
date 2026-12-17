package dev.kamidanji.moon.domain.cycle

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TagsAndModelTest {
    // These ids are stored in the database. Changing one silently orphans existing data, so they are pinned here.
    @Test fun symptomIdsAreStable() = assertEquals(
        listOf("cramps", "headache", "back_pain", "bloating", "breast_tenderness", "fatigue", "nausea", "acne", "cravings", "insomnia"),
        Symptom.entries.map { it.id },
    )

    @Test fun moodIdsAreStable() = assertEquals(
        listOf("happy", "calm", "energetic", "anxious", "irritable", "sad", "low", "emotional"),
        Mood.entries.map { it.id },
    )

    @Test fun flowIdsAreStable() = assertEquals(listOf("none", "spotting", "light", "medium", "heavy"), FlowIntensity.entries.map { it.id })

    @Test fun idsRoundTripAndUnknownIdsAreNull() {
        Symptom.entries.forEach { assertEquals(it, Symptom.fromId(it.id)) }
        Mood.entries.forEach { assertEquals(it, Mood.fromId(it.id)) }
        FlowIntensity.entries.forEach { assertEquals(it, FlowIntensity.fromId(it.id)) }
        assertNull(Symptom.fromId("from_a_newer_version"))
        assertNull(Mood.fromId(""))
        assertNull(FlowIntensity.fromId("HEAVY")) // ids are the stored form, not the enum name
    }

    @Test fun symptomsAndMoodsAreSeparateCategoriesWithNoSharedIds() {
        val symptomIds = Symptom.entries.map { it.id }.toSet()
        val moodIds = Mood.entries.map { it.id }.toSet()
        assertTrue(symptomIds.intersect(moodIds).isEmpty())
        assertNull(Symptom.fromId("happy"))
        assertNull(Mood.fromId("cramps"))
        assertEquals(symptomIds.size, Symptom.entries.size) // ids unique
    }

    @Test fun onlyNoneIsNotFlow() = assertEquals(listOf(FlowIntensity.NONE), FlowIntensity.entries.filter { !it.isFlow })

    @Test fun aLoggedNoneDayIsDifferentFromNoRecord() {
        val logged: CycleDay? = CycleDay(LocalDate.parse("2026-03-10"), FlowIntensity.NONE)
        val notLogged: CycleDay? = null
        assertNotEquals(logged, notLogged)
        assertEquals(FlowIntensity.NONE, logged?.flow)
    }

    @Test fun aNoneDayCanCarryTagsAndANote() {
        val day = CycleDay(LocalDate.parse("2026-03-10"), FlowIntensity.NONE, setOf(Symptom.HEADACHE), setOf(Mood.LOW), "rough day")
        assertEquals(setOf(Symptom.HEADACHE), day.symptoms)
        assertEquals(setOf(Mood.LOW), day.moods)
        assertEquals("rough day", day.note)
    }
}

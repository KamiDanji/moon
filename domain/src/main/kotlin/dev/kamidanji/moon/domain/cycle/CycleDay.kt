package dev.kamidanji.moon.domain.cycle

import java.time.LocalDate

/**
 * What was recorded for one calendar day.
 *
 * A [CycleDay] existing means the day was *logged*, even if [flow] is [FlowIntensity.NONE]. A day with no
 * [CycleDay] at all was never logged. Code must keep these two cases apart: "logged, no bleeding" is information,
 * "not logged" is the absence of it. Repositories therefore return `CycleDay?`, never a default value.
 *
 * Periods are never stored; they are derived from these records (see [PeriodGrouping]).
 */
data class CycleDay(
    val date: LocalDate,
    val flow: FlowIntensity,
    val symptoms: Set<Symptom> = emptySet(),
    val moods: Set<Mood> = emptySet(),
    val note: String = "",
) {
    companion object {
        const val MAX_NOTE_LENGTH = 2_000
    }
}

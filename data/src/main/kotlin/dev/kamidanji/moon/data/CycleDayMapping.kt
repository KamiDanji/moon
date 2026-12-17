package dev.kamidanji.moon.data

import dev.kamidanji.moon.core.database.CycleDayEntity
import dev.kamidanji.moon.domain.cycle.CycleDay
import dev.kamidanji.moon.domain.cycle.FlowIntensity
import dev.kamidanji.moon.domain.cycle.Mood
import dev.kamidanji.moon.domain.cycle.Symptom
import java.time.LocalDate
import java.time.format.DateTimeParseException

private const val SEPARATOR = ","

/** Stable ids, sorted so the stored text is deterministic. */
internal fun CycleDay.toEntity() = CycleDayEntity(
    date = date.toString(), // ISO-8601, e.g. 2026-03-15
    flow = flow.id,
    symptoms = symptoms.map { it.id }.sorted().joinToString(SEPARATOR),
    moods = moods.map { it.id }.sorted().joinToString(SEPARATOR),
    note = note,
)

/**
 * Returns null for a row this version of the app cannot understand (a date or flow id it does not know, which can
 * only come from a newer app version). Such a row is skipped, not guessed at and not deleted.
 *
 * Unknown symptom or mood ids inside an otherwise valid row are ignored when reading. Re-saving that day from this
 * version would drop them; that is the cost of not carrying around values the app cannot show.
 */
internal fun CycleDayEntity.toDomainOrNull(): CycleDay? {
    val parsedDate = try {
        LocalDate.parse(date)
    } catch (_: DateTimeParseException) {
        return null
    }
    val parsedFlow = FlowIntensity.fromId(flow) ?: return null
    return CycleDay(
        date = parsedDate,
        flow = parsedFlow,
        symptoms = ids(symptoms).mapNotNull(Symptom::fromId).toSet(),
        moods = ids(moods).mapNotNull(Mood::fromId).toSet(),
        note = note,
    )
}

private fun ids(stored: String): List<String> = if (stored.isEmpty()) emptyList() else stored.split(SEPARATOR)

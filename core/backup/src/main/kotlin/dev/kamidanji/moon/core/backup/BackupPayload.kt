package dev.kamidanji.moon.core.backup

import dev.kamidanji.moon.domain.cycle.CycleDay
import dev.kamidanji.moon.domain.cycle.FlowIntensity
import dev.kamidanji.moon.domain.cycle.Mood
import dev.kamidanji.moon.domain.cycle.Symptom
import java.time.DateTimeException
import java.time.LocalDate
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The JSON inside the encrypted envelope. */
@Serializable
internal data class BackupPayload(val schema: Int, val days: List<Day>) {
    @Serializable
    data class Day(
        val date: String,
        val flow: String,
        val symptoms: List<String> = emptyList(),
        val moods: List<String> = emptyList(),
        val note: String = "",
    )

    companion object {
        const val SCHEMA = 1

        /** Most days an export or import handles: about 136 years. */
        const val MAX_DAYS = 50_000

        private val EARLIEST = LocalDate.of(1900, 1, 1)
        private val LATEST = LocalDate.of(2200, 12, 31)

        // Strict on purpose: an unexpected field means the file was not made by this format.
        private val json = Json { ignoreUnknownKeys = false; encodeDefaults = true }

        fun encode(days: List<CycleDay>): ByteArray {
            require(days.size <= MAX_DAYS) { "too many days" }
            val payload = BackupPayload(
                SCHEMA,
                days.sortedBy { it.date }.map { d ->
                    Day(
                        date = d.date.toString(),
                        flow = d.flow.id,
                        symptoms = d.symptoms.map { it.id }.sorted(),
                        moods = d.moods.map { it.id }.sorted(),
                        note = d.note,
                    )
                },
            )
            return json.encodeToString(serializer(), payload).toByteArray(Charsets.UTF_8)
        }

        /** Parses and fully validates [bytes]. Nothing is returned unless every day is acceptable. */
        fun decode(bytes: ByteArray): DecodeResult {
            val payload = try {
                val text = String(bytes, Charsets.UTF_8)
                // Numbers must be numbers: a quoted "1" would otherwise be silently accepted as an Int.
                val root = json.parseToJsonElement(text) as? JsonObject ?: return DecodeResult.Invalid(InvalidReason.Malformed)
                val schema = root["schema"] as? JsonPrimitive
                if (schema != null && schema.isString) return DecodeResult.Invalid(InvalidReason.Malformed)
                json.decodeFromString(serializer(), text)
            } catch (_: SerializationException) {
                return DecodeResult.Invalid(InvalidReason.Malformed)
            } catch (_: IllegalArgumentException) {
                return DecodeResult.Invalid(InvalidReason.Malformed)
            }
            if (payload.schema != SCHEMA) return DecodeResult.Invalid(InvalidReason.UnsupportedSchema)
            if (payload.days.size > MAX_DAYS) return DecodeResult.Invalid(InvalidReason.TooManyDays)

            val seen = HashSet<LocalDate>(payload.days.size * 2)
            val out = ArrayList<CycleDay>(payload.days.size)
            for (d in payload.days) {
                val date = try {
                    LocalDate.parse(d.date)
                } catch (_: DateTimeException) {
                    return DecodeResult.Invalid(InvalidReason.BadDate)
                }
                if (date < EARLIEST || date > LATEST) return DecodeResult.Invalid(InvalidReason.BadDate)
                // The canonical form only: "2026-1-5" or "+2026-01-05" would parse elsewhere but is not what we write.
                if (date.toString() != d.date) return DecodeResult.Invalid(InvalidReason.BadDate)
                if (!seen.add(date)) return DecodeResult.Invalid(InvalidReason.DuplicateDate)
                val flow = FlowIntensity.fromId(d.flow) ?: return DecodeResult.Invalid(InvalidReason.UnknownValue)
                val symptoms = d.symptoms.map { Symptom.fromId(it) ?: return DecodeResult.Invalid(InvalidReason.UnknownValue) }
                val moods = d.moods.map { Mood.fromId(it) ?: return DecodeResult.Invalid(InvalidReason.UnknownValue) }
                if (symptoms.toSet().size != symptoms.size || moods.toSet().size != moods.size) {
                    return DecodeResult.Invalid(InvalidReason.UnknownValue)
                }
                if (d.note.length > CycleDay.MAX_NOTE_LENGTH) return DecodeResult.Invalid(InvalidReason.NoteTooLong)
                out += CycleDay(date, flow, symptoms.toSet(), moods.toSet(), d.note)
            }
            return DecodeResult.Valid(out)
        }
    }

    sealed interface DecodeResult {
        class Valid(val days: List<CycleDay>) : DecodeResult
        class Invalid(val reason: InvalidReason) : DecodeResult
    }
}

/** Why a correctly decrypted backup was still refused. */
enum class InvalidReason { Malformed, UnsupportedSchema, TooManyDays, BadDate, DuplicateDate, UnknownValue, NoteTooLong }

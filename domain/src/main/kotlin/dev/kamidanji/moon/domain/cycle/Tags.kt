package dev.kamidanji.moon.domain.cycle

/**
 * Symptoms that can be recorded for a day. A fixed set in V1 (no custom tags).
 *
 * [id] is the stable storage identifier, never the display text. Ids must never change once released.
 * Symptoms and [Mood]s are deliberately separate types: they are separate categories everywhere.
 */
enum class Symptom(val id: String) {
    CRAMPS("cramps"),
    HEADACHE("headache"),
    BACK_PAIN("back_pain"),
    BLOATING("bloating"),
    BREAST_TENDERNESS("breast_tenderness"),
    FATIGUE("fatigue"),
    NAUSEA("nausea"),
    ACNE("acne"),
    CRAVINGS("cravings"),
    INSOMNIA("insomnia"),
    ;

    companion object {
        fun fromId(id: String): Symptom? = entries.firstOrNull { it.id == id }
    }
}

/** Moods that can be recorded for a day. See [Symptom] for the identifier rules. */
enum class Mood(val id: String) {
    HAPPY("happy"),
    CALM("calm"),
    ENERGETIC("energetic"),
    ANXIOUS("anxious"),
    IRRITABLE("irritable"),
    SAD("sad"),
    LOW("low"),
    EMOTIONAL("emotional"),
    ;

    companion object {
        fun fromId(id: String): Mood? = entries.firstOrNull { it.id == id }
    }
}

package dev.kamidanji.moon.domain.cycle

/**
 * How heavy the bleeding was on a day.
 *
 * [NONE] is a real, recordable value: "I checked, no bleeding". It is different from a day with no record at all
 * (see [CycleDay]). Anything other than [NONE] counts as a flow day.
 *
 * [id] is the stable identifier used for storage. Never change an id once released; add new values instead.
 */
enum class FlowIntensity(val id: String) {
    NONE("none"),
    SPOTTING("spotting"),
    LIGHT("light"),
    MEDIUM("medium"),
    HEAVY("heavy"),
    ;

    val isFlow: Boolean get() = this != NONE

    companion object {
        /** The value for a stored [id], or null if the id is not known to this version of the app. */
        fun fromId(id: String): FlowIntensity? = entries.firstOrNull { it.id == id }
    }
}

package dev.kamidanji.moon.core.backup

import dev.kamidanji.moon.domain.cycle.CycleDay
import dev.kamidanji.moon.domain.cycle.FlowIntensity
import dev.kamidanji.moon.domain.cycle.Mood
import dev.kamidanji.moon.domain.cycle.Symptom
import java.time.LocalDate

/**
 * A format-version-1 backup written once with the JVM implementation (fixed salt and nonce, the default 600,000
 * iterations). It must open to [days] with [PASSWORD] forever: if this ever stops opening, the file format changed
 * and every backup people already have just became unreadable. The Android instrumented test opens the same bytes
 * on a device, which proves the two platforms agree.
 */
object BackupFixtureV1 {
    const val PASSWORD = "fixture password 1"

    val days = listOf(
        CycleDay(LocalDate.of(2026, 3, 1), FlowIntensity.HEAVY, setOf(Symptom.CRAMPS, Symptom.BACK_PAIN), setOf(Mood.LOW), "Rested; tea. \u00e9\u00fc \uD83D\uDE00"),
        CycleDay(LocalDate.of(2026, 3, 2), FlowIntensity.NONE),
        CycleDay(LocalDate.of(2026, 2, 3), FlowIntensity.SPOTTING, moods = setOf(Mood.CALM)),
    ).sortedBy { it.date }

    const val BASE64: String =
        "TU9PTkJLVVAAAQEACSfAoKGio6SlpqeoqaqrrK2ur7CxsrO0tba3uLm6u2K+Sf1xasL9Sd1aAp7ce0/T712DyOv3+I60N4ViMxuJ" +
        "g4KYqUoec3qFYkwewbHGggaHrsTsAzYXFgnWa0M9u7RK4DW31E3naxL1cif3yVyyhicBD1Uitwi8460mdg34r3ecrruskS2K3OKb" +
        "NYHk+7wavYJWLI8ABmUw0rn+U0rkPXnqwEi+/goOixRYTY7D8vDAO3WygT59CKUnlER9MLy8Qp2WmbUweHoMKG1HzHW+B281ZG+t" +
        "i88ei7eHI8PT/1o54g6LGPbQdZY2vux09+PYe3Ji1nKJeVZ0lvCqsACzHuxW1XqPSiFTVRwSTF9qRKUyqM+ypeSIKHejWFYvJ9Fr" +
        "6SghVlPCINXBYDo0ct38lCHP+SV67MM4JomzckpQF3J9mKFwp/bwl0FdNgUhpO2Vwe/C"
}

package dev.kamidanji.moon.domain.cycle

import java.time.Clock
import java.time.LocalDate
import kotlinx.coroutines.flow.Flow

/**
 * Everything the cycle screens need, in one object the app builds once. Feature modules receive this and never see
 * how or where the data is stored.
 *
 * [clock] decides what "today" is. Tests pass a fixed clock.
 */
class CycleUseCases(
    private val repository: CycleRepository,
    private val clock: Clock = Clock.systemDefaultZone(),
) {
    val logDay = LogDay(repository, clock)
    val clearDay = ClearDay(repository)
    val observeCalendarMonth = ObserveCalendarMonth(repository)
    val observeHomeSummary = ObserveHomeSummary(repository)
    val observeInsights = ObserveInsights(repository)

    fun today(): LocalDate = LocalDate.now(clock)

    fun observeDay(date: LocalDate): Flow<CycleDay?> = repository.observeDay(date)
}

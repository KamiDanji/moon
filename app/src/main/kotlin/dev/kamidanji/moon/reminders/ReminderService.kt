package dev.kamidanji.moon.reminders

import dev.kamidanji.moon.core.common.ReminderPrediction
import dev.kamidanji.moon.core.common.ReminderSettings
import dev.kamidanji.moon.core.common.ReminderPrefs
import dev.kamidanji.moon.core.common.ReminderRecord
import dev.kamidanji.moon.core.notifications.ReminderAlarms
import dev.kamidanji.moon.core.notifications.ReminderKind
import dev.kamidanji.moon.core.notifications.ReminderNotifier
import dev.kamidanji.moon.core.notifications.ReminderPlan
import dev.kamidanji.moon.core.notifications.ReminderPlanner
import dev.kamidanji.moon.domain.cycle.ConsecutiveFlowDays
import dev.kamidanji.moon.domain.cycle.CycleDay
import dev.kamidanji.moon.domain.cycle.CyclePredictor
import dev.kamidanji.moon.domain.cycle.CycleRepository
import java.io.IOException
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Reads and writes the reminder record. [dev.kamidanji.moon.core.security.keystore.ReminderStore] in production. */
interface ReminderRecordStore {
    fun read(): ReminderRecord?

    /** @throws IOException if it cannot be saved. */
    fun write(record: ReminderRecord)
}

/** What the data says right now: whether [date] has a logged day, and the current estimate. */
data class ReminderInputs(val date: LocalDate, val loggedOnDate: Boolean, val prediction: ReminderPrediction?)

/**
 * Keeps the alarms in step with the settings and the data, and answers alarms and re-arm broadcasts.
 *
 * Alarms can fire while Moon is locked, so everything an alarm needs is in the encrypted record; this class never
 * opens the database on that path. One operation runs at a time.
 */
class ReminderService(
    private val store: ReminderRecordStore,
    private val alarms: ReminderAlarms,
    private val notifier: ReminderNotifier,
    private val clock: Clock = Clock.systemDefaultZone(),
    private val zone: () -> ZoneId = { ZoneId.systemDefault() },
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : ReminderSettings {
    private val mutex = Mutex()
    @Volatile private var lastInputs: ReminderInputs? = null

    private fun planner() = ReminderPlanner(zone())

    /** The saved settings, or everything off. */
    suspend fun prefs(): ReminderPrefs = withContext(io) { store.read()?.prefs ?: ReminderPrefs() }

    override suspend fun load(): ReminderPrefs = prefs()

    override suspend fun update(change: (ReminderPrefs) -> ReminderPrefs): ReminderPrefs = updatePrefs(change)

    /** The data changed (or the app was unlocked): re-plan and re-arm. Only called while the data can be read. */
    suspend fun refresh(inputs: ReminderInputs) = mutex.withLock {
        withContext(io) {
            lastInputs = inputs
            replan(store.read(), inputs)
        }
    }

    /**
     * The user changed a setting. Needs the data to have been seen once since the app opened (it is, because settings
     * are only reachable while unlocked), otherwise the heads-up is planned at the next refresh.
     */
    suspend fun updatePrefs(change: (ReminderPrefs) -> ReminderPrefs): ReminderPrefs = mutex.withLock {
        withContext(io) {
            val current = store.read() ?: ReminderRecord()
            val updated = current.copy(prefs = change(current.prefs))
            val inputs = lastInputs
            if (inputs != null) replan(updated, inputs, forceWrite = true) else rewrite(updated)
            updated.prefs
        }
    }

    /** An alarm went off. */
    suspend fun onAlarm(kind: ReminderKind) = mutex.withLock {
        withContext(io) {
            val record = store.read() ?: return@withContext
            val now = clock.instant()
            val planner = planner()
            when (kind) {
                ReminderKind.Daily -> {
                    if (planner.shouldPostDaily(record, now) && notifier.canPost()) notifier.post(ReminderKind.Daily)
                    alarms.arm(ReminderKind.Daily, planner.rearm(record, now).daily)
                }
                ReminderKind.HeadsUp -> {
                    if (planner.shouldPostHeadsUp(record, now) && notifier.canPost()) {
                        notifier.post(ReminderKind.HeadsUp)
                        save(planner.afterHeadsUpSent(record))
                    }
                    alarms.arm(ReminderKind.HeadsUp, null) // one shot: a new one is planned when the data is next read
                }
            }
        }
    }

    /** After a reboot, an app update or a clock or time zone change: arm again from what was stored. */
    suspend fun rearm() = mutex.withLock {
        withContext(io) {
            val record = store.read() ?: return@withContext
            arm(planner().rearm(record, clock.instant()))
        }
    }

    /** Keeps [refresh] fed from [repository] for as long as the caller collects it (that is, while unlocked). */
    suspend fun watch(repository: CycleRepository) {
        repository.observeDays(WINDOW_START..WINDOW_END)
            .map { days -> inputsFor(days) }
            .distinctUntilChanged()
            .collect { refresh(it) }
    }

    internal fun inputsFor(days: List<CycleDay>): ReminderInputs {
        val today = LocalDate.now(clock.withZone(zone()))
        val prediction = CyclePredictor.predict(ConsecutiveFlowDays.derive(days))?.let { ReminderPrediction(it.lastStart, it.nextStart) }
        return ReminderInputs(today, days.any { it.date == today }, prediction)
    }

    private fun replan(existing: ReminderRecord?, inputs: ReminderInputs, forceWrite: Boolean = false) {
        if (existing == null && !forceWrite) return // nothing was ever configured: nothing to plan or write
        val record = existing ?: ReminderRecord()
        val now = clock.instant()
        val loggedToday = inputs.loggedOnDate && inputs.date == now.atZone(zone()).toLocalDate()
        val result = planner().reschedule(record, loggedToday, inputs.prediction, now)
        if (forceWrite || result.record != existing) save(result.record)
        arm(result.plan)
    }

    private fun rewrite(record: ReminderRecord) {
        save(record)
        arm(planner().rearm(record, clock.instant()))
    }

    private fun save(record: ReminderRecord) {
        try {
            store.write(record)
        } catch (_: IOException) {
            // The alarms below still work for this run; the next change or unlock saves again.
        }
    }

    private fun arm(plan: ReminderPlan) {
        alarms.arm(ReminderKind.Daily, plan.daily)
        alarms.arm(ReminderKind.HeadsUp, plan.headsUp)
    }

    private companion object {
        val WINDOW_START: LocalDate = LocalDate.of(1900, 1, 1)
        val WINDOW_END: LocalDate = LocalDate.of(2200, 12, 31)
    }
}

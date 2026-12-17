package dev.kamidanji.moon.feature.settings

import dev.kamidanji.moon.core.common.ReminderPrefs
import dev.kamidanji.moon.core.common.ReminderSettings
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RemindersViewModelTest {
    private val dispatcher = StandardTestDispatcher()

    private class FakeReminders(var saved: ReminderPrefs = ReminderPrefs()) : ReminderSettings {
        var failLoad = false
        var failUpdate = false
        var updates = 0
        override suspend fun load(): ReminderPrefs = if (failLoad) throw IOException("unreadable") else saved
        override suspend fun update(change: (ReminderPrefs) -> ReminderPrefs): ReminderPrefs {
            if (failUpdate) throw IOException("cannot save")
            updates++
            saved = change(saved)
            return saved
        }
    }

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    @Test fun startsNotLoadedThenShowsTheSavedChoices() = runTest(dispatcher) {
        val fake = FakeReminders(ReminderPrefs(dailyEnabled = true, dailyMinuteOfDay = 7 * 60 + 30, headsUpLeadDays = 3))
        val vm = RemindersViewModel(fake)
        assertFalse(vm.uiState.value.loaded)
        advanceUntilIdle()
        assertTrue(vm.uiState.value.loaded)
        assertEquals(fake.saved, vm.uiState.value.prefs)
    }

    @Test fun everythingIsOffWhenTheSavedChoicesCannotBeRead() = runTest(dispatcher) {
        val vm = RemindersViewModel(FakeReminders().apply { failLoad = true })
        advanceUntilIdle()
        assertTrue(vm.uiState.value.loaded)
        assertEquals(ReminderPrefs(), vm.uiState.value.prefs)
    }

    @Test fun eachSetterSavesOnlyItsOwnChoice() = runTest(dispatcher) {
        val fake = FakeReminders(); val vm = RemindersViewModel(fake); advanceUntilIdle()
        vm.setDailyEnabled(true); advanceUntilIdle()
        assertEquals(ReminderPrefs(dailyEnabled = true), fake.saved)
        vm.setDailyTime(6 * 60 + 5); advanceUntilIdle()
        vm.setHeadsUpEnabled(true); advanceUntilIdle()
        vm.setLeadDays(3); advanceUntilIdle()
        assertEquals(ReminderPrefs(dailyEnabled = true, dailyMinuteOfDay = 365, headsUpEnabled = true, headsUpLeadDays = 3), fake.saved)
        assertEquals(fake.saved, vm.uiState.value.prefs)
        vm.setDailyEnabled(false); vm.setHeadsUpEnabled(false); advanceUntilIdle()
        assertFalse(vm.uiState.value.prefs.anyEnabled)
    }

    @Test fun outOfRangeValuesAreClampedInsteadOfCrashing() = runTest(dispatcher) {
        val fake = FakeReminders(); val vm = RemindersViewModel(fake); advanceUntilIdle()
        vm.setDailyTime(99_999); advanceUntilIdle()
        assertEquals(ReminderPrefs.MAX_MINUTE_OF_DAY, fake.saved.dailyMinuteOfDay)
        vm.setDailyTime(-5); advanceUntilIdle()
        assertEquals(0, fake.saved.dailyMinuteOfDay)
        vm.setLeadDays(9); advanceUntilIdle()
        assertEquals(ReminderPrefs.MAX_LEAD_DAYS, fake.saved.headsUpLeadDays)
        vm.setLeadDays(0); advanceUntilIdle()
        assertEquals(ReminderPrefs.MIN_LEAD_DAYS, fake.saved.headsUpLeadDays)
    }

    @Test fun aFailedSaveLeavesTheSwitchOffAndSaysSo() = runTest(dispatcher) {
        val fake = FakeReminders(); val vm = RemindersViewModel(fake); advanceUntilIdle()
        fake.failUpdate = true
        vm.setDailyEnabled(true); advanceUntilIdle()
        assertFalse(vm.uiState.value.prefs.dailyEnabled)
        assertTrue(vm.uiState.value.saveFailed)
        fake.failUpdate = false
        vm.setDailyEnabled(true); advanceUntilIdle()
        assertTrue(vm.uiState.value.prefs.dailyEnabled)
        assertFalse(vm.uiState.value.saveFailed)
    }
}

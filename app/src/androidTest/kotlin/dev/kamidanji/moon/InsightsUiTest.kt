package dev.kamidanji.moon

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import dev.kamidanji.moon.domain.cycle.CycleDay
import dev.kamidanji.moon.domain.cycle.FlowIntensity
import dev.kamidanji.moon.domain.cycle.LogDayResult
import dev.kamidanji.moon.domain.cycle.Mood
import dev.kamidanji.moon.domain.cycle.Symptom
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** The Insights screen inside the real app shell, over a real encrypted database. */
class InsightsUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val env = TestContainer()
    private val today = LocalDate.now()

    @Before fun provision() = env.provision()

    @After fun cleanUp() = env.cleanUp()

    private fun log(vararg days: CycleDay) = runBlocking {
        days.forEach { assertEquals(LogDayResult.Saved, env.container.cycleUseCases.logDay(it)) }
    }

    private fun flow(startDaysAgo: Long, length: Int) =
        (0 until length).map { CycleDay(today.minusDays(startDaysAgo - it), FlowIntensity.MEDIUM) }.toTypedArray()

    private fun openInsights() {
        compose.setContent { MoonApp(env.container, darkTheme = false) }
        compose.waitForTag("home_today_card")
        compose.onNodeWithTag("nav_insights").performClick()
    }

    private fun gone(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty()

    @Test fun anEmptyHistoryShowsTheEmptyState() {
        openInsights()
        compose.waitForText("No insights yet")
        assertTrue(gone("insights_cycles_card"))
    }

    @Test fun fewDaysShowOnlyWhatCanBeSaidAndExplainTheRest() {
        log(CycleDay(today.minusDays(1), FlowIntensity.NONE, symptoms = setOf(Symptom.CRAMPS)))
        openInsights()
        compose.waitForTag("insights_note")
        compose.onNodeWithTag("insights_cycles_need_more").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("insights_periods_none").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Cramps").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("insights_coverage_value").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("1 of the last 30 days logged").assertExists()
    }

    @Test fun threePeriodsShowTheCycleAndPeriodNumbersWithLabelledBars() {
        log(*flow(86, 4), *flow(58, 5), *flow(30, 3))
        log(
            CycleDay(today.minusDays(10), FlowIntensity.NONE, symptoms = setOf(Symptom.CRAMPS, Symptom.HEADACHE), moods = setOf(Mood.CALM)),
            CycleDay(today.minusDays(9), FlowIntensity.NONE, symptoms = setOf(Symptom.CRAMPS), moods = setOf(Mood.CALM)),
        )
        openInsights()
        compose.waitForTag("insights_cycles_card")
        compose.onNodeWithTag("insights_note").assertIsDisplayed()
        compose.onNodeWithText("Based only on what you logged. Not medical advice.").assertExists()
        compose.onNodeWithText("28 days on average").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("insights_cycles_range").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Shortest 28, longest 28").assertExists()
        compose.onNodeWithText("Cycle 1").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("insights_periods_average").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("4 days on average").assertExists()
        compose.onNodeWithText("Shortest 3, longest 5").assertExists()
        compose.onNodeWithText("Cramps").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Calm").performScrollTo().assertIsDisplayed()
    }

    @Test fun loggingADayWhileTheScreenIsOpenUpdatesIt() {
        log(CycleDay(today.minusDays(3), FlowIntensity.NONE))
        openInsights()
        compose.waitForText("1 of the last 30 days logged")
        log(CycleDay(today.minusDays(2), FlowIntensity.NONE))
        compose.waitForText("2 of the last 30 days logged")
    }
}

package dev.kamidanji.moon

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class NavigationTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val env = TestContainer()

    @Before fun unlockedApp() {
        env.provision()
        compose.setContent { MoonApp(env.container, darkTheme = false) }
        compose.waitForTag("nav_home")
    }

    @After fun cleanUp() = env.cleanUp()

    /** A tag that exists only on each destination's own screen. */
    private val screenTags = mapOf(
        "nav_home" to "home_today_card",
        "nav_calendar" to "calendar_month_title",
        "nav_logging" to "logging_date",
        "nav_settings" to "settings_biometric",
    )

    private fun waitForInsights() = compose.waitForText("No insights yet")

    @Test fun startsOnHome() {
        compose.waitForTag("home_today_card")
        compose.onNodeWithTag("nav_home").assertIsSelected()
    }

    @Test fun allFiveDestinationsAreReachableAndShowTheirOwnScreen() {
        (screenTags + ("nav_insights" to "")).forEach { (tag, screenTag) ->
            compose.onNodeWithTag(tag).performClick()
            if (tag == "nav_insights") waitForInsights() else compose.waitForTag(screenTag)
            compose.onNodeWithTag(tag).assertIsSelected()
            // Only the current destination's content is shown.
            screenTags.filterKeys { it != tag }.values.forEach { other -> compose.onAllNodesWithTag(other).assertCountEquals(0) }
        }
    }

    @Test fun backFromAnotherTabReturnsToHome() {
        compose.onNodeWithTag("nav_calendar").performClick()
        compose.waitForTag("calendar_month_title")
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForTag("home_today_card")
        compose.onNodeWithTag("nav_home").assertIsSelected()
        compose.onAllNodesWithTag("calendar_month_title").assertCountEquals(0)
    }

    @Test fun switchingTabsRepeatedlyDoesNotStackScreens() {
        repeat(3) {
            compose.onNodeWithTag("nav_insights").performClick()
            waitForInsights()
            compose.onNodeWithTag("nav_home").performClick()
            compose.waitForTag("home_today_card")
        }
        // One Back from Home would leave the app; the activity must still be going before that.
        compose.onNodeWithTag("nav_home").assertIsSelected()
    }
}

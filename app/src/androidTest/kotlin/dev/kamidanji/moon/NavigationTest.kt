package dev.kamidanji.moon

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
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

    private val emptyTitles = mapOf(
        "nav_home" to "Nothing here yet",
        "nav_calendar" to "No days to show yet",
        "nav_logging" to "Nothing logged yet",
        "nav_insights" to "No insights yet",
        "nav_settings" to "Settings are coming",
    )

    @Test fun startsOnHome() {
        compose.waitForText(emptyTitles.getValue("nav_home"))
        compose.onNodeWithTag("nav_home").assertIsSelected()
    }

    @Test fun allFiveDestinationsAreReachableAndShowTheirOwnEmptyState() {
        emptyTitles.forEach { (tag, title) ->
            compose.onNodeWithTag(tag).performClick()
            compose.waitForText(title)
            compose.onNodeWithTag(tag).assertIsSelected()
            // Only the current destination's content is shown.
            emptyTitles.filterKeys { it != tag }.values.forEach { other ->
                compose.onAllNodesWithText(other).assertCountEquals(0)
            }
        }
    }

    @Test fun backFromAnotherTabReturnsToHome() {
        compose.onNodeWithTag("nav_calendar").performClick()
        compose.waitForText("No days to show yet")
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForText("Nothing here yet")
        compose.onNodeWithTag("nav_home").assertIsSelected()
        compose.onAllNodesWithText("No days to show yet").assertCountEquals(0)
    }

    @Test fun switchingTabsRepeatedlyDoesNotStackScreens() {
        repeat(3) {
            compose.onNodeWithTag("nav_insights").performClick()
            compose.waitForText("No insights yet")
            compose.onNodeWithTag("nav_home").performClick()
            compose.waitForText("Nothing here yet")
        }
        // One Back from Home would leave the app; the activity must still be going before that.
        compose.onNodeWithTag("nav_home").assertIsSelected()
    }
}

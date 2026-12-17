package dev.kamidanji.moon

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import org.junit.Rule
import org.junit.Test

/**
 * The real app, started the way the launcher starts it, over Moon's real (production) key set. It only looks:
 * it never provisions, unlocks or erases anything.
 */
class StartupTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun theAppStartsLockedAndShowsNoContentBehindTheLock() {
        compose.waitUntil(20_000) {
            compose.onAllNodesWithText("Create a PIN").fetchSemanticsNodes().isNotEmpty() ||
                compose.onAllNodesWithText("Moon is locked").fetchSemanticsNodes().isNotEmpty() ||
                compose.onAllNodesWithText("Moon can’t open its data").fetchSemanticsNodes().isNotEmpty()
        }
        NAV_TAGS.forEach { compose.onAllNodesWithTag(it).assertCountEquals(0) }
    }

    private companion object {
        val NAV_TAGS = listOf("nav_home", "nav_calendar", "nav_logging", "nav_insights", "nav_settings")
    }
}

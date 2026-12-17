package dev.kamidanji.moon

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/**
 * Developer aid, not a regression test: renders the main screens in light and dark and saves PNGs so the design
 * can be looked at. Needs `-e screenshots true`; otherwise it is skipped. (MainActivity itself sets FLAG_SECURE,
 * so the real window cannot be screenshotted by design; this renders the same composables in a test host.)
 */
class ScreenshotTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val env = TestContainer()
    private val out = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "screenshots")

    @After fun cleanUp() = env.cleanUp()

    private fun shot(name: String) {
        out.mkdirs()
        File(out, "$name.png").outputStream().use { compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun light() = capture(dark = false, mode = "light")

    @Test fun dark() = capture(dark = true, mode = "dark")

    private fun capture(dark: Boolean, mode: String) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("screenshots") == "true")
        val tag = InstrumentationRegistry.getArguments().getString("tag") ?: "phone"
        compose.setContent { MoonApp(env.container, darkTheme = dark) }

        compose.waitForText("Create a PIN")
        compose.enterPin("4815")
        compose.waitForIdle()
        shot("$tag-$mode-1-setup")

        env.provision() // the app notices and shows the unlocked shell
        compose.waitForTag("nav_home")
        listOf("home", "calendar", "logging", "insights", "settings").forEachIndexed { i, dest ->
            compose.onNodeWithTag("nav_$dest").performClick()
            compose.waitForIdle()
            Thread.sleep(600)
            shot("$tag-$mode-${i + 2}-$dest")
        }
        env.container.keyManager.lock()
        compose.waitForText("Moon is locked")
        compose.enterPin("48")
        compose.waitForIdle()
        Thread.sleep(600)
        shot("$tag-$mode-7-unlock")
        compose.onNodeWithText("Forgot PIN?").performClick()
        compose.waitForText("Forgot your PIN?")
        compose.waitForIdle()
        shot("$tag-$mode-8-forgot")
    }
}
